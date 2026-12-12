package iuh.fit.callservice.application.service;

import com.sun.net.httpserver.HttpServer;
import iuh.fit.callservice.infrastructure.webrtc.CloudflareTurnProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Dựng hai bean thật bằng Spring với đúng tên property của application.yaml (webrtc.turn.cloudflare.*) để chắc rằng
 * @Value và ObjectProvider nối đúng; test đơn vị gọi thẳng constructor nên không bắt được lỗi đặt sai tên property.
 */
@DisplayName("Nối cấu hình Cloudflare TURN vào IceServerService qua Spring")
class IceServerServiceWiringTest {

    private static final String RESPONSE = """
            {"iceServers":[{"urls":["stun:stun.cloudflare.com:3478"]},
             {"urls":["turn:turn.cloudflare.com:3478?transport=udp"],"username":"u","credential":"p"}]}""";

    private AnnotationConfigApplicationContext context(Map<String, Object> props) {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", props));
        ctx.register(IceServerService.class, CloudflareTurnProvider.class);
        ctx.refresh();
        return ctx;
    }

    @Test
    @DisplayName("Có CLOUDFLARE_TURN_KEY_ID/API_TOKEN: gọi API Cloudflare và trả credential của họ")
    void usesCloudflareWhenConfigured() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            hits.incrementAndGet();
            byte[] bytes = RESPONSE.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(201, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try (AnnotationConfigApplicationContext ctx = context(Map.of(
                "webrtc.turn.cloudflare.key-id", "K",
                "webrtc.turn.cloudflare.api-token", "T",
                "webrtc.turn.cloudflare.api-base", "http://127.0.0.1:" + server.getAddress().getPort()))) {
            IceServerService service = ctx.getBean(IceServerService.class);

            IceServerService.IceConfig config = service.issue(UUID.randomUUID());

            assertTrue(service.isTurnEnabled());
            assertEquals("u", config.iceServers().get(config.iceServers().size() - 1).username());
            assertTrue(config.ttlSeconds() > 86390 && config.ttlSeconds() <= 86400, "ttl còn lại ~ 86400, thực tế " + config.ttlSeconds());
            service.issue(UUID.randomUUID());
            assertEquals(1, hits.get(), "lần thứ hai phải lấy từ bộ đệm");
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("Không cấu hình gì: chỉ STUN, không gọi mạng")
    void stunOnlyWhenNothingConfigured() {
        try (AnnotationConfigApplicationContext ctx = context(Map.of())) {
            IceServerService service = ctx.getBean(IceServerService.class);

            assertFalse(service.isTurnEnabled());
            assertEquals(1, service.issue(UUID.randomUUID()).iceServers().size());
        }
    }
}
