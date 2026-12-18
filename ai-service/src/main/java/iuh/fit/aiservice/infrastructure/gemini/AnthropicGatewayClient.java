package iuh.fit.aiservice.infrastructure.gemini;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Gọi mô hình sinh văn bản qua một "cổng LLM" nói giao thức Anthropic Messages ({@code POST /v1/messages}).
 *
 * <p>Dùng khi mua key của bên cung cấp trung gian: cùng một key và cùng giao thức nhưng model ID quyết định AI nào trả lời
 * (ví dụ {@code gemini-4-carbon}). Cổng này KHÔNG có embedding, nên embedding vẫn đi thẳng Google qua {@link GeminiApiClient}.
 *
 * <p>Chỉ bật khi có {@code LLM_GATEWAY_API_KEY}. Mọi lỗi (mạng, 4xx/5xx, hết credit, phản hồi rỗng) đều trả về
 * {@link Optional#empty()} để {@link GeminiApiClient} chuyển sang đường dự phòng (Google gốc rồi bộ lọc từ khoá);
 * key không bao giờ được ghi log.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AnthropicGatewayClient {

    /** Một lượt hội thoại; {@code role} là {@code "user"} hoặc {@code "assistant"}. */
    public record Turn(String role, String text) {
        public static Turn user(String text) {
            return new Turn("user", text);
        }
    }

    /** Ảnh đính kèm dạng base64, gắn vào lượt user cuối cùng. */
    public record Image(String mediaType, String base64) {
    }

    /** {@code truncated} = mô hình dừng vì hết {@code max_tokens}, văn bản có thể bị cụt. */
    public record Reply(String text, boolean truncated) {
    }

    private static final int MAX_LOGGED_BODY = 300;

    /**
     * "Cầu dao": cổng sập (5xx, 429, quá hạn, mất mạng) {@value #FAILURES_TO_OPEN} lần liên tiếp thì bỏ qua cổng
     * {@value #OPEN_FOR_MILLIS} ms để mỗi lượt gọi AI không phải chờ một cổng đang hỏng trước khi sang Google.
     * Lỗi 4xx khác (sai key, sai tên model) không tính vì đó là lỗi cấu hình, không phải cổng sập.
     */
    private static final int FAILURES_TO_OPEN = 3;
    private static final long OPEN_FOR_MILLIS = 60_000L;

    @Value("${ai.llm.gateway.base-url:https://1gw.gwai.cloud}")
    private String baseUrl;

    @Value("${ai.llm.gateway.api-key:}")
    private String apiKey;

    /** Model cho việc cần chất lượng: trò chuyện, viết lại, dịch, tóm tắt. */
    @Value("${ai.llm.gateway.model:gemini-4-hydrogen}")
    private String model;

    /** Model rẻ cho việc chạy nhiều lần: kiểm duyệt bài viết/bình luận/ảnh. */
    @Value("${ai.llm.gateway.fast-model:gemini-4-hydrogen}")
    private String fastModel;

    @Value("${ai.llm.gateway.timeout-seconds:20}")
    private int timeoutSeconds;

    /**
     * Cổng nằm sau Cloudflare: gọi từ IP máy chủ đám mây (đã gặp trên AWS EC2, 18/12/2026) với User-Agent mặc định của
     * thư viện/CLI như "Java-http-client/21" hay "curl/8" bị trả HTTP 403 "Just a moment..." (cf-mitigated=challenge) trước
     * cả khi kiểm tra key; User-Agent kiểu trình duyệt thì qua (HTTP 200). Đổi bằng LLM_GATEWAY_USER_AGENT nếu luật đổi.
     */
    static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36";

    @Value("${ai.llm.gateway.user-agent:}")
    private String userAgent = "";

    private final ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private final AtomicInteger consecutiveFailures = new AtomicInteger();
    private volatile long skipUntilMillis;

    @PostConstruct
    void logConfiguration() {
        if (isEnabled()) {
            log.info("LLM gateway ENABLED: {} (model={}, fast-model={}). Embeddings still use Google directly.",
                    endpoint(), model(), fastModel());
        } else {
            log.info("LLM gateway disabled (LLM_GATEWAY_API_KEY is empty). Text generation uses Google Gemini directly.");
        }
    }

    public boolean isEnabled() {
        return apiKey != null && !apiKey.isBlank();
    }

    public String model() {
        return model.trim();
    }

    public String fastModel() {
        return fastModel.trim();
    }

    String userAgentHeader() {
        return userAgent == null || userAgent.isBlank() ? DEFAULT_USER_AGENT : userAgent.trim();
    }

    /** Chấp nhận cả {@code https://host}, {@code https://host/} lẫn {@code https://host/v1/} (shop đưa cả hai dạng). */
    String endpoint() {
        String base = baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (base.endsWith("/v1")) {
            base = base.substring(0, base.length() - 3);
        }
        return base + "/v1/messages";
    }

    /**
     * Gửi một yêu cầu và trả về văn bản của mô hình.
     *
     * @param system   chỉ dẫn hệ thống, có thể null
     * @param turns    lịch sử + câu hiện tại (lượt cuối phải là user)
     * @param images   ảnh gắn vào lượt user cuối, có thể null
     */
    public Optional<Reply> complete(String modelId, String system, List<Turn> turns, List<Image> images,
                                    double temperature, int maxTokens) {
        if (!isEnabled() || System.currentTimeMillis() < skipUntilMillis) {
            return Optional.empty();
        }
        List<Turn> normalized = normalize(turns);
        if (normalized.isEmpty()) {
            return Optional.empty();
        }

        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("model", modelId);
            body.put("max_tokens", maxTokens);
            body.put("temperature", temperature);
            if (system != null && !system.isBlank()) {
                body.put("system", system);
            }
            ArrayNode messages = body.putArray("messages");
            for (int i = 0; i < normalized.size(); i++) {
                Turn turn = normalized.get(i);
                ObjectNode message = messages.addObject();
                message.put("role", turn.role());
                boolean lastUserTurn = i == normalized.size() - 1;
                if (lastUserTurn && images != null && !images.isEmpty()) {
                    ArrayNode content = message.putArray("content");
                    for (Image image : images) {
                        ObjectNode block = content.addObject();
                        block.put("type", "image");
                        ObjectNode source = block.putObject("source");
                        source.put("type", "base64");
                        source.put("media_type", image.mediaType());
                        source.put("data", image.base64());
                    }
                    ObjectNode textBlock = content.addObject();
                    textBlock.put("type", "text");
                    textBlock.put("text", turn.text());
                } else {
                    message.put("content", turn.text());
                }
            }

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint()))
                    .header("x-api-key", apiKey.trim())
                    .header("anthropic-version", "2023-06-01")
                    .header("User-Agent", userAgentHeader())
                    .header("content-type", "application/json")
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("LLM gateway model {} returned HTTP {}: {}", modelId, response.statusCode(), abbreviate(response.body()));
                if (response.statusCode() >= 500 || response.statusCode() == 429) {
                    recordOutage();
                }
                return Optional.empty();
            }
            consecutiveFailures.set(0);

            JsonNode root = objectMapper.readTree(response.body());
            StringBuilder text = new StringBuilder();
            for (JsonNode block : root.path("content")) {
                // Bỏ qua block "thinking"/"tool_use"; chỉ lấy phần trả lời.
                if ("text".equals(block.path("type").asText(""))) {
                    text.append(block.path("text").asText(""));
                }
            }
            String result = text.toString().trim();
            if (result.isEmpty()) {
                log.warn("LLM gateway model {} returned no text (stop_reason={})", modelId, root.path("stop_reason").asText(""));
                return Optional.empty();
            }
            return Optional.of(new Reply(result, "max_tokens".equals(root.path("stop_reason").asText(""))));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("LLM gateway call interrupted (model {})", modelId);
            return Optional.empty();
        } catch (Exception e) {
            log.warn("LLM gateway call failed (model {}): {}", modelId, e.getMessage());
            recordOutage();
            return Optional.empty();
        }
    }

    private void recordOutage() {
        if (consecutiveFailures.incrementAndGet() >= FAILURES_TO_OPEN) {
            consecutiveFailures.set(0);
            skipUntilMillis = System.currentTimeMillis() + OPEN_FOR_MILLIS;
            log.warn("LLM gateway failed {} times in a row; skipping it for {} s (using Google directly).",
                    FAILURES_TO_OPEN, OPEN_FOR_MILLIS / 1000);
        }
    }

    /**
     * Giao thức Anthropic bắt buộc lượt đầu là user và các lượt xen kẽ user/assistant. Lịch sử chat thật có thể bắt đầu bằng
     * câu của AI hoặc có nhiều tin liên tiếp của cùng một bên, nên gộp các lượt liền nhau cùng vai, bỏ lượt rỗng,
     * bỏ lượt assistant ở đầu và ở cuối.
     */
    static List<Turn> normalize(List<Turn> turns) {
        List<Turn> merged = new ArrayList<>();
        if (turns == null) {
            return merged;
        }
        for (Turn turn : turns) {
            if (turn == null || turn.text() == null || turn.text().isBlank()) {
                continue;
            }
            if (!merged.isEmpty() && merged.get(merged.size() - 1).role().equals(turn.role())) {
                Turn previous = merged.remove(merged.size() - 1);
                merged.add(new Turn(previous.role(), previous.text() + "\n\n" + turn.text()));
            } else {
                merged.add(turn);
            }
        }
        while (!merged.isEmpty() && !"user".equals(merged.get(0).role())) {
            merged.remove(0);
        }
        while (!merged.isEmpty() && !"user".equals(merged.get(merged.size() - 1).role())) {
            merged.remove(merged.size() - 1);
        }
        return merged;
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        String oneLine = text.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= MAX_LOGGED_BODY ? oneLine : oneLine.substring(0, MAX_LOGGED_BODY) + "…";
    }
}
