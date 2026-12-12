package iuh.fit.callservice.infrastructure.webrtc;

import iuh.fit.callservice.application.service.IceServerService.IceServer;
import iuh.fit.callservice.application.service.ManagedTurnProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Cloudflare Realtime TURN: {@code POST {api-base}/v1/turn/keys/{keyId}/credentials/generate-ice-servers}
 * với {@code Authorization: Bearer <TURN key secret>} và body {@code {"ttl": <giây>}}.
 * Phản hồi có {@code iceServers}: mảng gồm một mục STUN (không có tài khoản) và một mục TURN (kèm username + credential).
 * Endpoint cũ {@code credentials/generate} trả {@code iceServers} là một object đơn; hàm đọc chấp nhận cả hai dạng.
 *
 * Token chỉ nằm ở máy chủ (biến môi trường), không bao giờ gửi xuống trình duyệt và không được ghi log.
 */
@Component
public class CloudflareTurnProvider implements ManagedTurnProvider {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private final String keyId;
    private final String apiToken;
    private final String apiBase;
    private final HttpClient http;
    private final Duration requestTimeout;

    public CloudflareTurnProvider(
            @Value("${webrtc.turn.cloudflare.key-id:}") String keyId,
            @Value("${webrtc.turn.cloudflare.api-token:}") String apiToken,
            @Value("${webrtc.turn.cloudflare.api-base:https://rtc.live.cloudflare.com}") String apiBase) {
        this.keyId = keyId == null ? "" : keyId.trim();
        this.apiToken = apiToken == null ? "" : apiToken.trim();
        String base = apiBase == null || apiBase.isBlank() ? "https://rtc.live.cloudflare.com" : apiBase.trim();
        this.apiBase = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        this.requestTimeout = Duration.ofSeconds(5);
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    @Override
    public boolean isConfigured() {
        return !keyId.isEmpty() && !apiToken.isEmpty();
    }

    @Override
    public List<IceServer> fetch(long ttlSeconds) {
        if (!isConfigured()) {
            throw new IllegalStateException("Chưa cấu hình Cloudflare TURN (thiếu key-id hoặc api-token)");
        }
        URI uri = URI.create(apiBase + "/v1/turn/keys/" + URLEncoder.encode(keyId, StandardCharsets.UTF_8)
                + "/credentials/generate-ice-servers");
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(requestTimeout)
                .header("Authorization", "Bearer " + apiToken)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"ttl\":" + ttlSeconds + "}"))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("Không gọi được Cloudflare TURN: " + e.getClass().getSimpleName(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Bị ngắt khi gọi Cloudflare TURN", e);
        }
        // Không đưa nội dung phản hồi vào thông báo lỗi: chỉ lấy mã HTTP (401/403 = sai key hoặc token).
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("Cloudflare TURN trả HTTP " + response.statusCode());
        }
        List<IceServer> servers = parse(response.body());
        if (servers.isEmpty()) {
            throw new IllegalStateException("Cloudflare TURN trả về danh sách máy chủ rỗng");
        }
        return servers;
    }

    /** Đọc {@code iceServers} (mảng hoặc object đơn) thành danh sách máy chủ ICE; bỏ qua mục không có url. */
    static List<IceServer> parse(String body) {
        Object root = MAPPER.readValue(body, Object.class);
        if (!(root instanceof Map<?, ?> map)) return List.of();
        Object ice = map.get("iceServers");
        List<?> entries = ice instanceof List<?> list ? list : ice == null ? List.of() : List.of(ice);
        List<IceServer> result = new ArrayList<>();
        for (Object entry : entries) {
            if (!(entry instanceof Map<?, ?> m)) continue;
            List<String> urls = toStringList(m.get("urls"));
            if (urls.isEmpty()) continue;
            result.add(new IceServer(urls, asText(m.get("username")), asText(m.get("credential"))));
        }
        return result;
    }

    private static List<String> toStringList(Object value) {
        if (value instanceof String s) return s.isBlank() ? List.of() : List.of(s.trim());
        if (value instanceof List<?> list) {
            return list.stream().filter(String.class::isInstance).map(o -> ((String) o).trim())
                    .filter(s -> !s.isEmpty()).toList();
        }
        return List.of();
    }

    private static String asText(Object value) {
        return value instanceof String s && !s.isBlank() ? s : null;
    }
}
