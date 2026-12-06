package iuh.fit.authservice.application.service;

import iuh.fit.authservice.application.exception.AuthErrorCode;
import iuh.fit.commonframework.application.exception.BusinessException;
import iuh.fit.commonframework.infrastructure.cache.RedisCacheService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Giới hạn tần suất gửi OTP theo từng email: được gửi tự do {@code MAX_FREE_SENDS} lần (người dùng hay nhập nhầm email),
 * sau lần thứ 3 mới phải chờ {@code cooldown} giây rồi lại được gửi tiếp 3 lần.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OtpSendThrottle {

    static final int MAX_FREE_SENDS = 3;
    private static final Duration COUNTER_TTL = Duration.ofMinutes(15);

    private final RedisCacheService redisCacheService;

    @Value("${AUTH_OTP_COOLDOWN_SECONDS:30}")
    private int cooldownSeconds;

    /** Ném lỗi nếu email đang trong thời gian chờ. Redis lỗi thì bỏ qua để không chặn người dùng. */
    public void check(String prefix, String email) {
        try {
            if (redisCacheService.hasKey(prefix + "_cooldown:" + email)) {
                throw new BusinessException(AuthErrorCode.OTP_REQUEST_COOLDOWN);
            }
        } catch (BusinessException be) {
            throw be;
        } catch (Exception e) {
            log.warn("Redis check {} cooldown error: {}", prefix, e.getMessage());
        }
    }

    /** Ghi nhận một lần gửi; đủ số lần miễn phí thì bật thời gian chờ và đặt lại bộ đếm. */
    public void record(String prefix, String email) {
        String countKey = prefix + "_sends:" + email;
        Object stored = redisCacheService.get(countKey);
        int count = 1;
        if (stored != null) {
            try {
                count = Integer.parseInt(String.valueOf(stored)) + 1;
            } catch (NumberFormatException ignored) {
                // giá trị lạ thì tính lại từ 1
            }
        }
        if (count >= MAX_FREE_SENDS) {
            redisCacheService.set(prefix + "_cooldown:" + email, "1", Duration.ofSeconds(cooldownSeconds > 0 ? cooldownSeconds : 30));
            redisCacheService.delete(countKey);
        } else {
            redisCacheService.set(countKey, count, COUNTER_TTL);
        }
    }
}
