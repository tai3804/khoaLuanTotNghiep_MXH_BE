package iuh.fit.authservice.application.features.auth.commands.login_user;

import iuh.fit.authservice.application.exception.AuthErrorCode;
import iuh.fit.authservice.domain.entities.User;
import iuh.fit.authservice.domain.enums.UserStatus;
import iuh.fit.authservice.domain.repository.UserRepository;
import iuh.fit.commonframework.application.exception.BusinessException;
import iuh.fit.commonframework.infrastructure.cache.RedisCacheService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LoginCooldownTest {

    @Test
    @DisplayName("Sai dưới 5 lần không bị chờ; từ lần thứ 5 phải chờ 30 giây giữa mỗi lần thử")
    void cooldownStartsAtFifthFailure() {
        UserRepository users = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        RedisCacheService redis = mock(RedisCacheService.class);
        User user = new User();
        user.setStatus(UserStatus.ACTIVE);
        user.setPassword("hash");
        when(users.findByEmail(anyString())).thenReturn(Optional.of(user));
        AtomicLong failures = new AtomicLong();
        when(redis.increment(anyString(), anyLong())).thenAnswer(inv -> failures.incrementAndGet());
        LoginUserCommandHandler login = new LoginUserCommandHandler(
                users, null, encoder, null, null, null, null, null, redis);
        LoginUserCommand command = new LoginUserCommand();
        command.setEmail("a@example.com");
        command.setPassword("wrong");
        String cooldownKey = "auth:login_cooldown:a@example.com";

        for (int i = 1; i <= 4; i++) {
            assertEquals(AuthErrorCode.INVALID_CREDENTIALS, errorOf(login, command), "lần sai thứ " + i);
        }
        verify(redis, never()).set(eq(cooldownKey), any(), any(Duration.class));

        assertEquals(AuthErrorCode.TOO_MANY_LOGIN_ATTEMPTS, errorOf(login, command));
        verify(redis).set(cooldownKey, 1, Duration.ofSeconds(30));

        // Đang trong thời gian chờ: bị chặn trước cả khi kiểm tra mật khẩu
        when(redis.hasKey(cooldownKey)).thenReturn(true);
        assertEquals(AuthErrorCode.TOO_MANY_LOGIN_ATTEMPTS, errorOf(login, command));
        verify(encoder, times(5)).matches(any(), any());
    }

    private static Object errorOf(LoginUserCommandHandler login, LoginUserCommand command) {
        try {
            login.handle(command);
            return null;
        } catch (BusinessException e) {
            return e.getErrorCode();
        }
    }
}
