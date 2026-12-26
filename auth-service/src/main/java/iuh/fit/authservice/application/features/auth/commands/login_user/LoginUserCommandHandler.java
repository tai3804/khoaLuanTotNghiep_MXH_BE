package iuh.fit.authservice.application.features.auth.commands.login_user;

import iuh.fit.authservice.application.features.auth.MfaSessionKeys;
import iuh.fit.authservice.domain.entities.Device;
import iuh.fit.authservice.application.features.auth.commands.mfa_email.MfaEmailCodeService;
import iuh.fit.authservice.domain.entities.User;
import iuh.fit.authservice.domain.enums.MfaType;
import iuh.fit.authservice.domain.enums.UserStatus;
import iuh.fit.authservice.domain.repository.DeviceRepository;
import iuh.fit.authservice.domain.repository.UserRepository;
import iuh.fit.authservice.infrastructure.security.TokenProvider;
import iuh.fit.authservice.application.mapper.LoginUserMapper;
import iuh.fit.authservice.application.exception.AuthErrorCode;
import iuh.fit.commonframework.application.exception.BusinessException;
import iuh.fit.commonframework.infrastructure.cache.RedisCacheService;
import iuh.fit.commonframework.infrastructure.security.JwtUtil;
import iuh.fit.commonframework.infrastructure.security.OtpUtil;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.experimental.NonFinal;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class LoginUserCommandHandler {

    UserRepository userRepository;
    DeviceRepository deviceRepository;
    PasswordEncoder passwordEncoder;
    TokenProvider tokenProvider;
    JwtUtil jwtUtil;
    LoginUserMapper loginUserMapper;
    OtpUtil otpUtil;
    MfaEmailCodeService mfaEmailCodeService;
    RedisCacheService redisCacheService;

    static final Duration LOGIN_COOLDOWN = Duration.ofSeconds(30);

    @NonFinal
    @Value("${AUTH_MAX_FAILED_LOGIN_ATTEMPTS:5}")
    int maxFailedLoginAttempts;

    @NonFinal
    @Value("${AUTH_FAILED_LOGIN_LOCKOUT_MINUTES:15}")
    int failedLoginLockoutMinutes;

    @Transactional
    public LoginUserResult handle(LoginUserCommand command) {
        String rawIdentifier = command.getEmail() != null ? command.getEmail().trim() : "";
        String normalizedEmail = rawIdentifier.toLowerCase();
        String failedKey = "auth:login_failed:" + normalizedEmail;
        String cooldownKey = "auth:login_cooldown:" + normalizedEmail;

        int maxAttempts = maxFailedLoginAttempts > 0 ? maxFailedLoginAttempts : 5;
        Duration lockoutDuration = Duration.ofMinutes(failedLoginLockoutMinutes > 0 ? failedLoginLockoutMinutes : 15);

        // 1. Đã sai đủ số lần thì mỗi 30 giây chỉ được thử một lần
        // shortcut: check-then-set không nguyên tử, request song song có thể lọt (gateway vẫn chặn theo IP); cần chặt hơn thì dùng SETNX
        try {
            if (redisCacheService.hasKey(cooldownKey)) {
                log.warn("[BruteForceGuard] Chặn đăng nhập trong thời gian chờ: email={}", normalizedEmail);
                throw new BusinessException(AuthErrorCode.TOO_MANY_LOGIN_ATTEMPTS);
            }
        } catch (BusinessException be) {
            throw be;
        } catch (Exception e) {
            log.warn("Redis error checking failed login attempts: {}", e.getMessage());
        }

        User user = userRepository.findByEmail(rawIdentifier)
                .or(() -> userRepository.findByEmail(normalizedEmail))
                .orElseThrow(() -> {
                    log.warn("[LOGIN-AUDIT] result=FAIL reason=UNKNOWN_ACCOUNT identifier={} ip={} country={} ua={}",
                            normalizedEmail, command.getIpAddress(), command.getCountry(), command.getUserAgent());
                    return new BusinessException(AuthErrorCode.INVALID_CREDENTIALS);
                });

        if (UserStatus.BANNED.equals(user.getStatus())) {
            throw new BusinessException(AuthErrorCode.ACCOUNT_BANNED);
        }

        if (UserStatus.LOCKED.equals(user.getStatus())) {
            throw new BusinessException(AuthErrorCode.ACCOUNT_LOCKED);
        }

        // 2. Xác thực mật khẩu
        if (!passwordEncoder.matches(command.getPassword(), user.getPassword())) {
            log.warn("[LOGIN-AUDIT] result=FAIL reason=BAD_PASSWORD userId={} ip={} country={} model={} os={} {} ua={}",
                    user.getId(), command.getIpAddress(), command.getCountry(), command.getDeviceModel(),
                    command.getOsName(), command.getOsVersion(), command.getUserAgent());
            try {
                Long attempts = redisCacheService.increment(failedKey, 1);
                if (attempts != null && attempts == 1) {
                    redisCacheService.set(failedKey, 1, lockoutDuration);
                }
                if (attempts != null && attempts >= maxAttempts) {
                    log.warn("[BruteForceGuard] Sai mật khẩu {} lần, tài khoản {} phải chờ {} giây",
                            attempts, normalizedEmail, LOGIN_COOLDOWN.toSeconds());
                    redisCacheService.set(cooldownKey, 1, LOGIN_COOLDOWN);
                    throw new BusinessException(AuthErrorCode.TOO_MANY_LOGIN_ATTEMPTS);
                }
            } catch (BusinessException be) {
                throw be;
            } catch (Exception e) {
                log.warn("Redis error tracking failed login: {}", e.getMessage());
            }
            throw new BusinessException(AuthErrorCode.INVALID_CREDENTIALS);
        }

        // 3. Đăng nhập thành công -> Xóa bộ đếm nhập sai
        try {
            redisCacheService.delete(failedKey);
            redisCacheService.delete(cooldownKey);
        } catch (Exception ignored) {}

        if (user.isMfaEnabled()) {
            return processMfaLogin(user);
        }

        String fingerprint = (command.getDeviceFingerprint() != null && !command.getDeviceFingerprint().isBlank())
                ? command.getDeviceFingerprint().trim()
                : "default-web-device";
        command.setDeviceFingerprint(fingerprint);

        Device device = deviceRepository.findByUserIdAndDeviceFingerprint(user.getId(), fingerprint)
                .orElseGet(() -> {
                    Device newDevice = new Device();
                    newDevice.setUser(user);
                    newDevice.setDeviceFingerprint(fingerprint);
                    return newDevice;
                });

        // Lưu thiết bị trước để có mã, rồi mới phát token mang claim deviceId (thu hồi theo thiết bị)
        loginUserMapper.updateDevice(command, null, device);
        device = deviceRepository.save(device);
        log.info("[LOGIN-AUDIT] result=OK userId={} deviceId={} ip={} country={} model={} os={} {} screen={} ua={}",
                user.getId(), device.getId(), command.getIpAddress(), command.getCountry(), command.getDeviceModel(),
                command.getOsName(), command.getOsVersion(), command.getScreenResolution(), command.getUserAgent());

        String accessToken = tokenProvider.generateAccessToken(user, device.getId());
        String refreshToken = tokenProvider.generateRefreshToken(user, device.getId());

        device.setRefreshTokenHash(jwtUtil.hashToken(refreshToken));
        deviceRepository.save(device);
        redisCacheService.clearRevokedDevice(device.getId()); // đăng nhập lại trên thiết bị từng bị thu hồi

        return loginUserMapper.toLoginUserResult(accessToken, refreshToken, loginUserMapper.toDto(user));
    }

    private LoginUserResult processMfaLogin(User user) {
        String mfaToken = UUID.randomUUID().toString();
        MfaType mfaType = user.getMfaType() != null ? user.getMfaType() : MfaType.TOTP;

        String code = null;
        if (MfaType.EMAIL.equals(mfaType)) {
            code = otpUtil.generateOtp();
        }

        // Các khoá này do MfaVerifyCommandHandler đọc (dùng chung MfaSessionKeys). Từng ghi vào một khoá "mfa:token:" mà
        // không ai đọc, nên mọi lần xác minh 2FA đều báo mã không hợp lệ.
        try {
            redisCacheService.set(MfaSessionKeys.session(mfaToken), user.getId().toString(), otpUtil.getDefaultTtl());
            redisCacheService.set(MfaSessionKeys.sessionType(mfaToken), mfaType.name(), otpUtil.getDefaultTtl());
            if (code != null) {
                redisCacheService.set(MfaSessionKeys.emailOtp(mfaToken), code, otpUtil.getDefaultTtl());
            }
        } catch (Exception e) {
            log.error("Redis Connection Error when processing MFA login: {}", e.getMessage());
            throw new BusinessException(AuthErrorCode.SERVICE_UNAVAILABLE);
        }

        if (MfaType.EMAIL.equals(mfaType)) {
            mfaEmailCodeService.publishLoginCode(user, code);
        }

        return LoginUserResult.builder()
                .mfaRequired(true)
                .mfaToken(mfaToken)
                .mfaType(mfaType)
                .build();
    }
}
