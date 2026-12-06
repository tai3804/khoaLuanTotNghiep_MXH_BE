package iuh.fit.authservice.application.features.auth.commands.mfa_email;

import iuh.fit.authservice.application.exception.AuthErrorCode;
import iuh.fit.authservice.domain.entities.User;
import iuh.fit.authservice.domain.enums.MfaType;
import iuh.fit.authservice.domain.repository.UserRepository;
import iuh.fit.commonframework.application.exception.BusinessException;
import iuh.fit.commonframework.infrastructure.cache.RedisCacheService;
import iuh.fit.commonframework.infrastructure.security.OtpUtil;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/**
 * Tạo và gửi mã xác thực 2 bước qua email (đăng nhập, bật, tắt). Mã nằm trong Redis, việc gửi mail do
 * notification-service xử lý qua Kafka (topic notification.email.mfa-otp).
 */
@Slf4j
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class MfaEmailCodeService {

    public static final String TOPIC = "notification.email.mfa-otp";
    public static final String ENABLE_KEY = "mfa_email_enable_otp:";
    public static final String DISABLE_KEY = "mfa_disable_otp:";
    private static final String COOLDOWN_KEY = "mfa_email_cooldown:";
    private static final Duration COOLDOWN = Duration.ofSeconds(60);

    UserRepository userRepository;
    RedisCacheService redisCacheService;
    OtpUtil otpUtil;
    KafkaTemplate<String, Object> kafkaTemplate;

    /** Gửi mã để xác nhận bật 2FA bằng email. */
    public String sendEnableCode(UUID userId) {
        User user = loadUser(userId);
        publish(user, ENABLE_KEY + userId, "ENABLE");
        return maskEmail(user.getEmail());
    }

    /** Gửi mã để xác nhận tắt 2FA (khi đang dùng email). */
    public String sendDisableCode(UUID userId) {
        User user = loadUser(userId);
        publish(user, DISABLE_KEY + userId, "DISABLE");
        return maskEmail(user.getEmail());
    }

    /** Gửi lại mã đăng nhập cho phiên MFA đang chờ. */
    public String resendLoginCode(String mfaToken) {
        if (mfaToken == null || mfaToken.isBlank()) {
            throw new BusinessException(AuthErrorCode.INVALID_TOKEN);
        }
        String token = mfaToken.trim();
        String userId;
        String type;
        try {
            userId = redisCacheService.get("mfa_session:" + token, String.class);
            type = redisCacheService.get("mfa_session_type:" + token, String.class);
        } catch (Exception e) {
            throw new BusinessException(AuthErrorCode.SERVICE_UNAVAILABLE);
        }
        if (userId == null || userId.isBlank() || !MfaType.EMAIL.name().equals(type)) {
            throw new BusinessException(AuthErrorCode.INVALID_OTP);
        }
        User user = loadUser(UUID.fromString(userId));
        publish(user, "mfa_email_otp:" + token, "LOGIN");
        try {
            redisCacheService.delete("mfa_attempts:" + token); // mã mới được thử lại từ đầu
        } catch (Exception ignored) {
        }
        return maskEmail(user.getEmail());
    }

    /** Trạng thái 2FA của tài khoản (nguồn sự thật cho trang cài đặt). */
    public Map<String, Object> getStatus(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(AuthErrorCode.USER_NOT_FOUND));
        MfaType type = user.isMfaEnabled() && user.getMfaType() != null ? user.getMfaType() : MfaType.NONE;
        return Map.of(
                "enabled", user.isMfaEnabled() && type != MfaType.NONE,
                "type", type.name(),
                "email", maskEmail(user.getEmail())
        );
    }

    /** Gửi mã đăng nhập lần đầu (khóa phiên do LoginUserCommandHandler tạo). */
    public void publishLoginCode(User user, String code) {
        send(user, code, "LOGIN");
    }

    private void publish(User user, String codeKey, String purpose) {
        String cooldownKey = COOLDOWN_KEY + purpose + ":" + user.getId() + ":" + codeKey.hashCode();
        try {
            if (redisCacheService.hasKey(cooldownKey)) {
                throw new BusinessException(AuthErrorCode.OTP_REQUEST_COOLDOWN);
            }
            String code = otpUtil.generateOtp();
            redisCacheService.set(codeKey, code, otpUtil.getDefaultTtl());
            redisCacheService.set(cooldownKey, "1", COOLDOWN);
            send(user, code, purpose);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("Could not issue MFA email code: {}", e.getMessage());
            throw new BusinessException(AuthErrorCode.SERVICE_UNAVAILABLE);
        }
    }

    private void send(User user, String code, String purpose) {
        try {
            kafkaTemplate.send(TOPIC, Map.of(
                    "email", user.getEmail(),
                    "otp", code,
                    "firstName", user.getFirstName() != null ? user.getFirstName() : "",
                    "purpose", purpose,
                    "ttlMinutes", otpUtil.getDefaultTtl().toMinutes()
            ));
        } catch (Exception e) {
            log.warn("Failed to publish MFA OTP event to Kafka: {}", e.getMessage());
        }
    }

    private User loadUser(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(AuthErrorCode.USER_NOT_FOUND));
        if (user.getEmail() == null || user.getEmail().isBlank()) {
            throw new BusinessException(AuthErrorCode.EMAIL_NOT_FOUND);
        }
        return user;
    }

    public static String maskEmail(String email) {
        if (email == null) return "";
        int at = email.indexOf('@');
        if (at <= 1) return email;
        return email.charAt(0) + "***" + email.substring(at - 1);
    }
}
