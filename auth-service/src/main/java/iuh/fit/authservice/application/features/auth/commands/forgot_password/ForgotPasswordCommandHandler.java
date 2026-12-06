package iuh.fit.authservice.application.features.auth.commands.forgot_password;

import iuh.fit.authservice.application.exception.AuthErrorCode;
import iuh.fit.authservice.application.service.OtpSendThrottle;
import iuh.fit.authservice.domain.entities.User;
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

import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class ForgotPasswordCommandHandler {

    UserRepository userRepository;
    RedisCacheService redisCacheService;
    OtpUtil otpUtil;
    KafkaTemplate<String, Object> kafkaTemplate;
    OtpSendThrottle otpSendThrottle;

    public void handle(ForgotPasswordCommand command) {
        String emailInput = command.getEmail() != null ? command.getEmail().trim().toLowerCase() : "";
        User user = userRepository.findByEmail(emailInput)
                .orElseThrow(() -> new BusinessException(AuthErrorCode.EMAIL_NOT_FOUND));

        String normalizedEmail = user.getEmail().trim().toLowerCase();

        otpSendThrottle.check("password_reset", normalizedEmail);

        String otp = otpUtil.generateOtp();
        String redisKey = "password_reset:" + normalizedEmail;
        String attemptsKey = "password_reset_attempts:" + normalizedEmail;

        try {
            redisCacheService.set(redisKey, otp, otpUtil.getResetPasswordTtl());
            redisCacheService.delete(attemptsKey);
            otpSendThrottle.record("password_reset", normalizedEmail);
        } catch (Exception e) {
            log.error("Failed to store password reset OTP in Redis: {}", e.getMessage());
            throw new BusinessException(AuthErrorCode.SERVICE_UNAVAILABLE);
        }
        log.info("Generated password reset OTP for userId {}", user.getId());

        try {
            kafkaTemplate.send("notification.email.password-reset", Map.of(
                    "email", user.getEmail(),
                    "otp", otp,
                    "firstName", user.getFirstName() != null ? user.getFirstName() : ""
            ));
        } catch (Exception e) {
            log.warn("Failed to publish password reset notification event to Kafka: {}", e.getMessage());
        }
    }
}
