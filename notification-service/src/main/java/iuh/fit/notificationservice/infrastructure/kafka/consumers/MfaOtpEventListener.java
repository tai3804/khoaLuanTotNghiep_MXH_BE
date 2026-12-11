package iuh.fit.notificationservice.infrastructure.kafka.consumers;

import iuh.fit.notificationservice.infrastructure.mail.EmailService;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.Map;

/** Gửi mã xác thực 2 bước qua email (đăng nhập, bật, tắt). */
@Slf4j
@Component
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class MfaOtpEventListener {

    EmailService emailService;

    @KafkaListener(topics = "notification.email.mfa-otp", groupId = "notification-service-group")
    public void handleMfaOtpEvent(Map<String, Object> event) {
        String email = (String) event.get("email");
        String otp = (String) event.get("otp");
        String firstName = event.get("firstName") != null ? String.valueOf(event.get("firstName")) : "";
        String purpose = event.get("purpose") != null ? String.valueOf(event.get("purpose")) : "LOGIN";
        long ttlMinutes = event.get("ttlMinutes") instanceof Number n ? n.longValue() : 5L;

        if (email == null || otp == null) {
            log.warn("Invalid payload received for MFA OTP event: {}", event);
            return;
        }
        // Lỗi gửi mail được ném ra: Kafka thử lại có backoff rồi đưa vào notification.email.mfa-otp.DLT
        emailService.sendMfaOtpEmail(email, otp, firstName, purpose, ttlMinutes);
    }
}
