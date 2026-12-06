package iuh.fit.postservice.infrastructure.config;

import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Cho phép post-service có cỡ pool kết nối riêng ({@code POST_HIKARI_MAX_POOL_SIZE}).
 *
 * <p>Không đặt được trong {@code application.yaml}: file {@code application-common.yaml} dùng chung được nạp qua
 * {@code spring.config.import}, và giá trị của file được import luôn thắng file nạp nó, nên
 * {@code HIKARI_MAX_POOL_SIZE} dùng chung (thường là 1 khi dùng CSDL đám mây giới hạn kết nối) ghi đè mọi cấu hình riêng.
 * Hikari chỉ khởi tạo pool ở lần lấy kết nối đầu tiên nên chỉnh cỡ tại đây vẫn có hiệu lực.
 */
@Slf4j
@Component
class PostDataSourcePoolConfig implements BeanPostProcessor {

    private final Environment environment;

    PostDataSourcePoolConfig(Environment environment) {
        this.environment = environment;
    }

    @Override
    public Object postProcessBeforeInitialization(Object bean, String beanName) {
        if (bean instanceof HikariDataSource ds) {
            String configured = environment.getProperty("POST_HIKARI_MAX_POOL_SIZE");
            if (configured != null && !configured.isBlank()) {
                try {
                    int size = Integer.parseInt(configured.trim());
                    if (size > 0) {
                        ds.setMaximumPoolSize(size);
                        log.info("post-service Hikari maximumPoolSize = {} (POST_HIKARI_MAX_POOL_SIZE)", size);
                    }
                } catch (NumberFormatException e) {
                    log.warn("POST_HIKARI_MAX_POOL_SIZE is not a number: '{}'", configured);
                }
            }
        }
        return bean;
    }
}
