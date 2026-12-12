package iuh.fit.postservice.infrastructure.client;

import feign.RequestInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/**
 * Cấu hình riêng cho các Feign client gọi API nội bộ (/api/v1/internal/**): gửi khoá dịch vụ X-Internal-Key. Cố ý KHÔNG đánh dấu @Configuration để
 * khoá này không bị áp sang các Feign client khác (media-service, user-service công khai...).
 */
public class InternalApiKeyClientConfig {

    @Bean
    RequestInterceptor internalApiKeyInterceptor(@Value("${app.security.internal-api-key:kltn-internal-dev-key}") String key) {
        return template -> template.header("X-Internal-Key", key);
    }
}
