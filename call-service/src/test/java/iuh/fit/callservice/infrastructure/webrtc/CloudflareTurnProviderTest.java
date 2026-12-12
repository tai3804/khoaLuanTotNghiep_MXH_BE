package iuh.fit.callservice.infrastructure.webrtc;

import com.sun.net.httpserver.HttpServer;
import iuh.fit.callservice.application.service.IceServerService.IceServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Lấy credential TURN từ Cloudflare Realtime TURN (máy chủ giả trên localhost)")
class CloudflareTurnProviderTest {

    /** Phản hồi mẫu của endpoint generate-ice-servers: một mục STUN và một mục TURN. */
    private static final String ICE_SERVERS_RESPONSE = """
            {"iceServers":[
              {"urls":["stun:stun.cloudflare.com:3478","stun:stun.cloudflare.com:443"]},
              {"urls":["turn:turn.cloudflare.com:3478?transport=udp","turn:turn.cloudflare.com:3478?transport=tcp",
                       "turns:turn.cloudflare.com:5349?transport=tcp","turn:turn.cloudflare.com:443?transport=udp",
                       "turn:turn.cloudflare.com:80?transport=tcp","turns:turn.cloudflare.com:443?transport=tcp"],
               "username":"u-abc","credential":"p-xyz"}]}
            """;

    private HttpServer server;
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<String> auth = new AtomicReference<>();
    private final AtomicReference<String> body = new AtomicReference<>();
    private volatile int status = 201;
    private volatile String responseBody = ICE_SERVERS_RESPONSE;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            path.set(exchange.getRequestURI().getPath() + " " + exchange.getRequestMethod());
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private CloudflareTurnProvider provider(String keyId, String token) {
        return new CloudflareTurnProvider(keyId, token, "http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    @Test
    @DisplayName("Gọi đúng URL, Bearer token và ttl; đọc được cả mục STUN lẫn TURN")
    void callsCloudflareAndParsesIceServers() {
        List<IceServer> servers = provider("KEY123", "SECRET456").fetch(86400);

        assertEquals("/v1/turn/keys/KEY123/credentials/generate-ice-servers POST", path.get());
        assertEquals("Bearer SECRET456", auth.get());
        assertEquals("{\"ttl\":86400}", body.get());

        assertEquals(2, servers.size());
        assertNull(servers.get(0).username());
        assertEquals("stun:stun.cloudflare.com:3478", servers.get(0).urls().get(0));
        IceServer turn = servers.get(1);
        assertEquals("u-abc", turn.username());
        assertEquals("p-xyz", turn.credential());
        assertEquals(6, turn.urls().size());
        assertTrue(turn.urls().contains("turns:turn.cloudflare.com:443?transport=tcp"));
    }

    @Test
    @DisplayName("Chấp nhận cả dạng cũ: iceServers là một object đơn")
    void parsesLegacySingleObject() {
        List<IceServer> servers = CloudflareTurnProvider.parse(
                "{\"iceServers\":{\"urls\":[\"turn:turn.cloudflare.com:3478\"],\"username\":\"a\",\"credential\":\"b\"}}");

        assertEquals(1, servers.size());
        assertEquals("a", servers.get(0).username());
    }

    @Test
    @DisplayName("Sai key/token (HTTP 401): ném lỗi, thông báo chỉ có mã HTTP, không lộ token")
    void rejectsHttpError() {
        status = 401;
        responseBody = "{\"error\":\"unauthorized\"}";

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> provider("KEY123", "SECRET456").fetch(3600));

        assertTrue(e.getMessage().contains("401"));
        assertFalse(e.getMessage().contains("SECRET456"));
    }

    @Test
    @DisplayName("Phản hồi không có máy chủ nào: coi là lỗi để chuyển sang nguồn dự phòng")
    void rejectsEmptyResponse() {
        responseBody = "{\"iceServers\":[]}";

        assertThrows(IllegalStateException.class, () -> provider("KEY123", "SECRET456").fetch(3600));
    }

    @Test
    @DisplayName("Thiếu key-id hoặc api-token: chưa cấu hình, không gọi mạng")
    void unconfiguredWithoutKeyOrToken() {
        assertFalse(provider("", "SECRET456").isConfigured());
        assertFalse(provider("KEY123", "  ").isConfigured());
        assertTrue(provider("KEY123", "SECRET456").isConfigured());
        assertNull(path.get());
    }
}
