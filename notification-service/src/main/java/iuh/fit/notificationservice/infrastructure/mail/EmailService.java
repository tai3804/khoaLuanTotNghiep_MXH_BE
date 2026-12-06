package iuh.fit.notificationservice.infrastructure.mail;

import lombok.AccessLevel;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.HtmlUtils;

import java.util.List;
import java.util.Map;

@Slf4j
@Service
@FieldDefaults(level = AccessLevel.PRIVATE)
public class EmailService {

    @Value("${brevo.api.url}")
    String apiUrl;

    @Value("${brevo.api.key}")
    String apiKey;

    @Value("${brevo.sender.email}")
    String senderEmail;

    @Value("${brevo.sender.name}")
    String senderName;

    final RestTemplate restTemplate;

    public EmailService() {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(5000);
        requestFactory.setReadTimeout(10000);
        this.restTemplate = new RestTemplate(requestFactory);
    }

    public void sendPasswordResetEmail(String toEmail, String resetToken) {
        log.info("Sending password reset email to {} via Brevo", toEmail);

        try {
            String safeToken = HtmlUtils.htmlEscape(resetToken != null ? resetToken : "");
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("api-key", apiKey != null ? apiKey.trim() : "");
            headers.setAccept(List.of(MediaType.APPLICATION_JSON));

            Map<String, Object> body = Map.of(
                    "sender", Map.of("name", senderName, "email", senderEmail),
                    "to", List.of(Map.of("email", toEmail)),
                    "subject", "Password Reset Request",
                    "htmlContent",
                    "<p>To reset your password, please use the following OTP token: <strong>" + safeToken
                            + "</strong></p><p>If you did not request this, please ignore this email.</p>");

            HttpEntity<Map<String, Object>> request = new HttpEntity<>(body, headers);
            ResponseEntity<String> response = restTemplate.postForEntity(apiUrl, request, String.class);

            if (response.getStatusCode().is2xxSuccessful()) {
                log.info("Password reset email successfully sent to {}", toEmail);
            } else {
                log.error("Failed to send email to {}. Response: {}", toEmail, response.getBody());
            }
        } catch (HttpStatusCodeException e) {
            log.error("Failed to send email to {} via Brevo [HTTP {}]: {}", toEmail, e.getStatusCode(),
                    e.getResponseBodyAsString());
            throw new RuntimeException("Brevo API error: " + e.getResponseBodyAsString(), e);
        } catch (Exception e) {
            log.error("Unexpected error sending email to {} via Brevo", toEmail, e);
            throw new RuntimeException("Failed to send email", e);
        }
    }

    public void sendRegistrationOtpEmail(String toEmail, String otpCode) {
        log.info("Sending registration OTP email to {} via Brevo", toEmail);

        try {
            String safeOtp = HtmlUtils.htmlEscape(otpCode != null ? otpCode : "");
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("api-key", apiKey != null ? apiKey.trim() : "");
            headers.setAccept(List.of(MediaType.APPLICATION_JSON));

            Map<String, Object> body = Map.of(
                    "sender", Map.of("name", senderName, "email", senderEmail),
                    "to", List.of(Map.of("email", toEmail)),
                    "subject", "Mã xác thực đăng ký tài khoản",
                    "htmlContent",
                    "<div style=\"font-family: Arial, sans-serif; padding: 20px;\">" +
                    "<h2>Xác thực đăng ký tài khoản</h2>" +
                    "<p>Mã OTP của bạn để đăng ký tài khoản là: <strong style=\"font-size: 24px; color: #4F46E5;\">" + safeOtp + "</strong></p>" +
                    "<p>Mã OTP này có hiệu lực trong <strong>15 phút</strong>.</p>" +
                    "<p>Nếu bạn không thực hiện yêu cầu này, vui lòng bỏ qua email này.</p>" +
                    "</div>");

            HttpEntity<Map<String, Object>> request = new HttpEntity<>(body, headers);
            ResponseEntity<String> response = restTemplate.postForEntity(apiUrl, request, String.class);

            if (response.getStatusCode().is2xxSuccessful()) {
                log.info("Registration OTP email successfully sent to {}", toEmail);
            } else {
                log.error("Failed to send registration OTP email to {}. Response: {}", toEmail, response.getBody());
            }
        } catch (HttpStatusCodeException e) {
            log.error("Failed to send email to {} via Brevo [HTTP {}]: {}", toEmail, e.getStatusCode(),
                    e.getResponseBodyAsString());
            throw new RuntimeException("Brevo API error: " + e.getResponseBodyAsString(), e);
        } catch (Exception e) {
            log.error("Unexpected error sending email to {} via Brevo", toEmail, e);
            throw new RuntimeException("Failed to send email", e);
        }
    }

    public void sendMfaOtpEmail(String toEmail, String otpCode, String firstName, String purpose, long ttlMinutes) {
        log.info("Sending MFA OTP email ({}) to {} via Brevo", purpose, toEmail);

        try {
            String safeOtp = HtmlUtils.htmlEscape(otpCode != null ? otpCode : "");
            String safeName = HtmlUtils.htmlEscape(firstName != null ? firstName : "");
            String subject;
            String intro;
            switch (purpose == null ? "LOGIN" : purpose) {
                case "ENABLE" -> {
                    subject = "Mã xác nhận bật xác thực 2 bước";
                    intro = "Dùng mã dưới đây để bật xác thực 2 bước qua email cho tài khoản của bạn.";
                }
                case "DISABLE" -> {
                    subject = "Mã xác nhận tắt xác thực 2 bước";
                    intro = "Dùng mã dưới đây để tắt xác thực 2 bước cho tài khoản của bạn.";
                }
                default -> {
                    subject = "Mã đăng nhập của bạn";
                    intro = "Dùng mã dưới đây để hoàn tất đăng nhập vào tài khoản của bạn.";
                }
            }

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("api-key", apiKey != null ? apiKey.trim() : "");
            headers.setAccept(List.of(MediaType.APPLICATION_JSON));

            Map<String, Object> body = Map.of(
                    "sender", Map.of("name", senderName, "email", senderEmail),
                    "to", List.of(Map.of("email", toEmail)),
                    "subject", subject,
                    "htmlContent",
                    "<div style=\"font-family: Arial, sans-serif; padding: 20px; max-width: 480px;\">" +
                    "<h2 style=\"color: #1877f2;\">" + subject + "</h2>" +
                    "<p>" + (safeName.isEmpty() ? "Xin chào," : "Xin chào " + safeName + ",") + "</p>" +
                    "<p>" + intro + "</p>" +
                    "<p style=\"font-size: 32px; letter-spacing: 8px; font-weight: bold; color: #1877f2;\">" + safeOtp + "</p>" +
                    "<p>Mã có hiệu lực trong <strong>" + ttlMinutes + " phút</strong>. Không chia sẻ mã này với bất kỳ ai.</p>" +
                    "<p style=\"color: #65676b;\">Nếu bạn không thực hiện yêu cầu này, hãy đổi mật khẩu ngay.</p>" +
                    "</div>");

            ResponseEntity<String> response = restTemplate.postForEntity(apiUrl, new HttpEntity<>(body, headers), String.class);
            if (response.getStatusCode().is2xxSuccessful()) {
                log.info("MFA OTP email successfully sent to {}", toEmail);
            } else {
                log.error("Failed to send MFA OTP email to {}. Response: {}", toEmail, response.getBody());
            }
        } catch (HttpStatusCodeException e) {
            log.error("Failed to send MFA email to {} via Brevo [HTTP {}]: {}", toEmail, e.getStatusCode(), e.getResponseBodyAsString());
            throw new RuntimeException("Brevo API error: " + e.getResponseBodyAsString(), e);
        } catch (Exception e) {
            log.error("Unexpected error sending MFA email to {} via Brevo", toEmail, e);
            throw new RuntimeException("Failed to send email", e);
        }
    }
}
