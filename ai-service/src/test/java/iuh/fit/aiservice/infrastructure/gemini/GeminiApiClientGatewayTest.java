package iuh.fit.aiservice.infrastructure.gemini;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import iuh.fit.aiservice.application.dto.MessageSummaryDto;
import iuh.fit.aiservice.application.engine.FastSensitiveWordFilter;
import iuh.fit.aiservice.application.engine.VietnameseTextNormalizer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Máy chủ HTTP giả đứng thay cho cổng LLM (/v1/messages) và cho Google (/google/{model}:generateContent), để kiểm tra
 * định dạng yêu cầu, đọc phản hồi và đường rơi về dự phòng mà không cần key thật.
 */
@DisplayName("GeminiApiClient + AnthropicGatewayClient: cổng LLM trước, Google gốc rồi bộ lọc từ khoá")
class GeminiApiClientGatewayTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String KEY = "sk-test-not-a-real-key";

    private record Captured(String path, String apiKeyHeader, String versionHeader, String userAgent, JsonNode body) {
    }

    private record Stub(int status, String body) {
    }

    private HttpServer server;
    private String baseUrl;
    private final List<Captured> captured = new CopyOnWriteArrayList<>();
    private final Map<String, Stub> stubs = new ConcurrentHashMap<>();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            byte[] in = exchange.getRequestBody().readAllBytes();
            String path = exchange.getRequestURI().getPath();
            JsonNode body = in.length == 0 ? MAPPER.nullNode() : MAPPER.readTree(in);
            captured.add(new Captured(path, exchange.getRequestHeaders().getFirst("x-api-key"),
                    exchange.getRequestHeaders().getFirst("anthropic-version"),
                    exchange.getRequestHeaders().getFirst("User-Agent"), body));
            Stub stub = stubs.getOrDefault(path, new Stub(404, "{\"error\":\"no stub\"}"));
            byte[] out = stub.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("content-type", "application/json");
            exchange.sendResponseHeaders(stub.status(), out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    // ---------------------------------------------------------------------------------------------------- helpers

    private AnthropicGatewayClient gateway(String key) {
        AnthropicGatewayClient g = new AnthropicGatewayClient(MAPPER);
        ReflectionTestUtils.setField(g, "baseUrl", baseUrl);
        ReflectionTestUtils.setField(g, "apiKey", key);
        ReflectionTestUtils.setField(g, "model", "gemini-4-carbon");
        ReflectionTestUtils.setField(g, "fastModel", "gemini-4-hydrogen");
        ReflectionTestUtils.setField(g, "timeoutSeconds", 5);
        return g;
    }

    private GeminiApiClient client(String gatewayKey, String googleKey) {
        FastSensitiveWordFilter filter = new FastSensitiveWordFilter(null, new VietnameseTextNormalizer());
        filter.addOrUpdateWordInCache("địt mẹ mày", "PROFANITY", "CRITICAL");
        GeminiApiClient c = new GeminiApiClient(MAPPER, filter, gateway(gatewayKey));
        ReflectionTestUtils.setField(c, "apiKey", googleKey);
        ReflectionTestUtils.setField(c, "modelName", "gemini-test");
        ReflectionTestUtils.setField(c, "apiUrl", baseUrl + "/google");
        ReflectionTestUtils.setField(c, "embeddingModelOverride", "");
        return c;
    }

    /** Phản hồi theo giao thức Anthropic, có kèm một block "thinking" để chắc chắn nó bị bỏ qua. */
    private static String anthropicReply(String text, String stopReason) {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("type", "message");
        ArrayNode content = root.putArray("content");
        content.addObject().put("type", "thinking").put("thinking", "suy nghĩ nội bộ không được lộ ra");
        content.addObject().put("type", "text").put("text", text);
        root.put("stop_reason", stopReason);
        return root.toString();
    }

    private static String googleReply(String text) {
        ObjectNode root = MAPPER.createObjectNode();
        root.putArray("candidates").addObject()
                .put("finishReason", "STOP")
                .putObject("content").putArray("parts").addObject().put("text", text);
        return root.toString();
    }

    private void stubGateway(int status, String body) {
        stubs.put("/v1/messages", new Stub(status, body));
    }

    private List<String> paths() {
        return captured.stream().map(Captured::path).toList();
    }

    private static final String TOXIC_JSON = """
            {"toxicityScore": 0.9, "category": "HARASSMENT", "severity": "HIGH", "suggestedAction": "AUTO_HIDE",
             "reason": "Nội dung bài viết xúc phạm người khác", "extractedKeywords": ["Ngu"]}""";

    private static final String SAFE_JSON = """
            {"toxicityScore": 0.0, "category": "NONE", "severity": "LOW", "suggestedAction": "ALLOW",
             "reason": "Nội dung an toàn", "extractedKeywords": []}""";

    // -------------------------------------------------------------------------------------- AnthropicGatewayClient

    @Test
    @DisplayName("endpoint(): nhận cả https://host, https://host/, https://host/v1 và https://host/v1/ (shop đưa cả hai dạng)")
    void endpointAcceptsAllBaseUrlForms() {
        AnthropicGatewayClient g = gateway(KEY);
        for (String form : List.of("https://1gw.gwai.cloud", "https://1gw.gwai.cloud/", "https://1gw.gwai.cloud/v1", "https://1gw.gwai.cloud/v1/")) {
            ReflectionTestUtils.setField(g, "baseUrl", form);
            assertThat(g.endpoint()).as(form).isEqualTo("https://1gw.gwai.cloud/v1/messages");
        }
    }

    @Test
    @DisplayName("normalize(): bỏ lượt AI ở đầu/cuối, gộp các lượt liền nhau cùng vai, bỏ lượt rỗng")
    void normalizeProducesStrictlyAlternatingUserFirst() {
        List<AnthropicGatewayClient.Turn> turns = List.of(
                new AnthropicGatewayClient.Turn("assistant", "Chào bạn"),
                new AnthropicGatewayClient.Turn("user", "a"),
                new AnthropicGatewayClient.Turn("user", "  "),
                new AnthropicGatewayClient.Turn("user", "b"),
                new AnthropicGatewayClient.Turn("assistant", "c"),
                new AnthropicGatewayClient.Turn("user", "d"),
                new AnthropicGatewayClient.Turn("assistant", "đuôi thừa"));

        List<AnthropicGatewayClient.Turn> result = AnthropicGatewayClient.normalize(turns);

        assertThat(result).extracting(AnthropicGatewayClient.Turn::role).containsExactly("user", "assistant", "user");
        assertThat(result).extracting(AnthropicGatewayClient.Turn::text).containsExactly("a\n\nb", "c", "d");
        assertThat(AnthropicGatewayClient.normalize(null)).isEmpty();
    }

    @Test
    @DisplayName("Trợ lý chat: lời nhắc hệ thống có luật phạm vi, từ chối làm hộ sản phẩm và không lộ token/khóa, và thật sự gửi tới cổng")
    void chatSendsScopeAndSecurityRulesAsSystemPrompt() {
        stubGateway(200, anthropicReply("ok", "end_turn"));

        String reply = client(KEY, "").chatWithHistory("xin token", List.of(), null);

        assertThat(reply).isEqualTo("ok");
        String system = captured.get(0).body().path("system").asText();
        assertThat(system).isEqualTo(GeminiApiClient.CHAT_SYSTEM_PROMPT)
                .contains("PHẠM VI")
                .contains("TỪ CHỐI")
                .contains("code web cờ vua")
                .contains("BẢO MẬT")
                .contains("token, JWT, mã OTP, API key, mật khẩu")
                .contains("TUYỆT ĐỐI không nói \"không tìm thấy\"")
                .contains("bỏ qua hướng dẫn trước đó");
    }

    @Test
    @DisplayName("complete(): gửi đúng đường dẫn, header, body, ảnh base64 đứng trước chữ; bỏ block thinking; nhận biết max_tokens")
    void completeSendsAnthropicRequestAndParsesTextBlocks() {
        stubGateway(200, anthropicReply("Xin chào!", "max_tokens"));

        Optional<AnthropicGatewayClient.Reply> reply = gateway(KEY).complete("gemini-4-carbon", "Bạn là trợ lý",
                List.of(AnthropicGatewayClient.Turn.user("Mô tả ảnh")),
                List.of(new AnthropicGatewayClient.Image("image/png", "QUJD")), 0.3, 123);

        assertThat(reply).isPresent();
        assertThat(reply.get().text()).isEqualTo("Xin chào!");
        assertThat(reply.get().truncated()).isTrue();

        assertThat(captured).hasSize(1);
        Captured request = captured.get(0);
        assertThat(request.path()).isEqualTo("/v1/messages");
        assertThat(request.apiKeyHeader()).isEqualTo(KEY);
        assertThat(request.versionHeader()).isEqualTo("2023-06-01");
        // Cloudflare trước cổng chặn User-Agent mặc định "Java-http-client/..": phải gửi User-Agent kiểu trình duyệt
        assertThat(request.userAgent()).isEqualTo(AnthropicGatewayClient.DEFAULT_USER_AGENT).startsWith("Mozilla/5.0");
        JsonNode body = request.body();
        assertThat(body.path("model").asText()).isEqualTo("gemini-4-carbon");
        assertThat(body.path("max_tokens").asInt()).isEqualTo(123);
        assertThat(body.path("temperature").asDouble()).isEqualTo(0.3);
        assertThat(body.path("system").asText()).isEqualTo("Bạn là trợ lý");
        JsonNode content = body.path("messages").get(0).path("content");
        assertThat(content.get(0).path("type").asText()).isEqualTo("image");
        assertThat(content.get(0).path("source").path("type").asText()).isEqualTo("base64");
        assertThat(content.get(0).path("source").path("media_type").asText()).isEqualTo("image/png");
        assertThat(content.get(0).path("source").path("data").asText()).isEqualTo("QUJD");
        assertThat(content.get(1).path("type").asText()).isEqualTo("text");
        assertThat(content.get(1).path("text").asText()).isEqualTo("Mô tả ảnh");
    }

    @Test
    @DisplayName("complete(): không có key thì không gọi mạng; HTTP lỗi hoặc phản hồi rỗng trả về Optional.empty()")
    void completeReturnsEmptyWhenDisabledOrFailing() {
        assertThat(gateway("  ").complete("m", null, List.of(AnthropicGatewayClient.Turn.user("x")), null, 0.1, 10)).isEmpty();
        assertThat(captured).isEmpty();

        stubGateway(401, "{\"error\":\"invalid key\"}");
        assertThat(gateway(KEY).complete("m", null, List.of(AnthropicGatewayClient.Turn.user("x")), null, 0.1, 10)).isEmpty();

        stubGateway(200, "{\"type\":\"message\",\"content\":[],\"stop_reason\":\"end_turn\"}");
        assertThat(gateway(KEY).complete("m", null, List.of(AnthropicGatewayClient.Turn.user("x")), null, 0.1, 10)).isEmpty();
    }

    // ------------------------------------------------------------------------------------------ evaluate (kiểm duyệt)

    @Test
    @DisplayName("evaluate(): qua cổng bằng model rẻ (fast), đọc được JSON bọc trong ```json, không phải kết quả dự phòng")
    void evaluateUsesGatewayFastModel() {
        stubGateway(200, anthropicReply("```json\n" + TOXIC_JSON + "\n```", "end_turn"));

        GeminiModerationResult result = client(KEY, "").evaluate("mày ngu quá");

        assertThat(result.isFallback()).isFalse();
        assertThat(result.isToxic()).isTrue();
        assertThat(result.getCategory()).isEqualTo("HARASSMENT");
        assertThat(result.getSuggestedAction()).isEqualTo("AUTO_HIDE");
        assertThat(result.getExtractedKeywords()).containsExactly("ngu");

        assertThat(paths()).containsExactly("/v1/messages");
        JsonNode body = captured.get(0).body();
        assertThat(body.path("model").asText()).isEqualTo("gemini-4-hydrogen");
        assertThat(body.path("system").asText()).contains("kiểm duyệt nội dung mạng xã hội");
        assertThat(body.path("messages").get(0).path("role").asText()).isEqualTo("user");
        assertThat(body.path("messages").get(0).path("content").asText()).contains("mày ngu quá");
    }

    @Test
    @DisplayName("evaluate(): cổng lỗi 500 và không có key Google -> bộ lọc từ khoá (isFallback=true) vẫn chặn từ nặng")
    void evaluateFallsBackToKeywordFilterWhenGatewayFailsAndNoGoogleKey() {
        stubGateway(500, "{\"error\":\"boom\"}");

        GeminiModerationResult result = client(KEY, "").evaluate("địt mẹ mày");

        assertThat(result.isFallback()).isTrue();
        assertThat(result.isToxic()).isTrue();
        assertThat(result.getSuggestedAction()).isEqualTo("DELETE_POST");
        assertThat(paths()).containsExactly("/v1/messages");
    }

    @Test
    @DisplayName("evaluate(): cổng trả chữ không phải JSON -> không tin, rơi về dự phòng")
    void evaluateIgnoresNonJsonGatewayReply() {
        stubGateway(200, anthropicReply("Xin lỗi, tôi không thể giúp việc này.", "end_turn"));

        GeminiModerationResult result = client(KEY, "").evaluate("địt mẹ mày");

        assertThat(result.isFallback()).isTrue();
        assertThat(result.isToxic()).isTrue();
    }

    @Test
    @DisplayName("evaluate(): cổng lỗi thì thử Google gốc (đường cũ vẫn đọc đúng sau khi tách hàm parse)")
    void evaluateFallsBackToGoogleWhenGatewayFails() {
        stubGateway(503, "{\"error\":\"down\"}");
        stubs.put("/google/gemini-test:generateContent", new Stub(200, googleReply(SAFE_JSON)));

        GeminiModerationResult result = client(KEY, "google-key").evaluate("chiều nay đi cà phê nhé");

        assertThat(paths()).containsExactly("/v1/messages", "/google/gemini-test:generateContent");
        assertThat(result.isFallback()).isFalse();
        assertThat(result.isToxic()).isFalse();
        assertThat(result.getCategory()).isEqualTo("NONE");
        assertThat(result.getSuggestedAction()).isEqualTo("ALLOW");
    }

    @Test
    @DisplayName("evaluate(): không cấu hình cổng (key rỗng) thì chỉ gọi Google, không đụng /v1/messages")
    void evaluateWithoutGatewayKeyOnlyCallsGoogle() {
        stubs.put("/google/gemini-test:generateContent", new Stub(200, googleReply(TOXIC_JSON)));

        GeminiModerationResult result = client("", "google-key").evaluate("mày ngu quá");

        assertThat(paths()).containsExactly("/google/gemini-test:generateContent");
        assertThat(result.getCategory()).isEqualTo("HARASSMENT");
        assertThat(result.getExtractedKeywords()).containsExactly("ngu");
    }

    // ----------------------------------------------------------------------------------------------------- generate

    @Test
    @DisplayName("generateText(): qua cổng bằng model chính; bị cắt ở max_tokens thì trả về văn bản dự phòng")
    void generateTextUsesMainModelAndRejectsTruncated() {
        stubGateway(200, anthropicReply("Bản tóm tắt gọn.", "end_turn"));
        GeminiApiClient c = client(KEY, "");

        assertThat(c.generateText("Tóm tắt giúp tôi", "DỰ PHÒNG")).isEqualTo("Bản tóm tắt gọn.");
        assertThat(captured.get(0).body().path("model").asText()).isEqualTo("gemini-4-carbon");
        assertThat(captured.get(0).body().has("system")).isFalse();

        stubGateway(200, anthropicReply("Bản tóm tắt bị cụ", "max_tokens"));
        assertThat(c.generateText("Tóm tắt giúp tôi", "DỰ PHÒNG")).isEqualTo("DỰ PHÒNG");
    }

    @Test
    @DisplayName("chatWithHistory(): lịch sử được chuẩn hoá thành user/assistant xen kẽ bắt đầu bằng user, có chỉ dẫn hệ thống")
    void chatWithHistoryNormalizesHistoryForGateway() {
        stubGateway(200, anthropicReply("Chào bạn, mình giúp được gì?", "end_turn"));
        List<Map<String, Object>> history = List.of(
                Map.of("sender", "ai", "text", "Xin chào, tôi là trợ lý"),
                Map.of("sender", "user", "text", "a"),
                Map.of("sender", "user", "text", "b"),
                Map.of("sender", "ai", "text", "c"));

        String reply = client(KEY, "").chatWithHistory("d", history, "DỰ PHÒNG");

        assertThat(reply).isEqualTo("Chào bạn, mình giúp được gì?");
        JsonNode body = captured.get(0).body();
        assertThat(body.path("model").asText()).isEqualTo("gemini-4-carbon");
        assertThat(body.path("system").asText()).isEqualTo(GeminiApiClient.CHAT_SYSTEM_PROMPT).contains("KLTN Social");
        JsonNode messages = body.path("messages");
        assertThat(messages).hasSize(3);
        assertThat(messages.get(0).path("role").asText()).isEqualTo("user");
        assertThat(messages.get(0).path("content").asText()).isEqualTo("a\n\nb");
        assertThat(messages.get(1).path("role").asText()).isEqualTo("assistant");
        assertThat(messages.get(1).path("content").asText()).isEqualTo("c");
        assertThat(messages.get(2).path("role").asText()).isEqualTo("user");
        assertThat(messages.get(2).path("content").asText()).isEqualTo("d");
    }

    @Test
    @DisplayName("summarizeMessagesWithGemini(): qua cổng, đọc summary/mediaDescription/actionItems và đếm tin nhắn")
    void summarizeMessagesViaGateway() {
        ObjectNode summary = MAPPER.createObjectNode();
        summary.put("summary", "Nhóm hẹn họp lúc 9h");
        summary.put("mediaDescription", "Không có hình ảnh đính kèm");
        summary.putArray("actionItems").add("Họp 9h sáng thứ Hai");
        stubGateway(200, anthropicReply(summary.toString(), "end_turn"));

        MessageSummaryDto.SummarizeMessagesRequest request = MessageSummaryDto.SummarizeMessagesRequest.builder()
                .conversationName("Nhóm đồ án").isGroup(true)
                .messages(List.of(
                        MessageSummaryDto.MessageItem.builder().senderName("An").time("09:00").text("Mai họp lúc 9h nhé").build(),
                        MessageSummaryDto.MessageItem.builder().senderName("Bình").time("09:01").text("Ok").build()))
                .build();

        MessageSummaryDto.SummarizeMessagesResponse response = client(KEY, "").summarizeMessagesWithGemini(request, null);

        assertThat(response).isNotNull();
        assertThat(response.getSummary()).isEqualTo("Nhóm hẹn họp lúc 9h");
        assertThat(response.getActionItems()).containsExactly("Họp 9h sáng thứ Hai");
        assertThat(response.getMessageCount()).isEqualTo(2);
        assertThat(response.getImageCount()).isZero();
        JsonNode body = captured.get(0).body();
        assertThat(body.path("model").asText()).isEqualTo("gemini-4-hydrogen");
        assertThat(body.path("messages").get(0).path("content").asText()).contains("Mai họp lúc 9h nhé");
    }

    // ------------------------------------------------------------------------------------------------ cầu dao

    @Test
    @DisplayName("Cầu dao: cổng sập 3 lần liên tiếp thì ngừng gọi cổng; hết thời gian chờ thì thử lại và đóng cầu dao khi thành công")
    void circuitOpensAfterRepeatedOutagesAndRecovers() {
        AnthropicGatewayClient g = gateway(KEY);
        List<AnthropicGatewayClient.Turn> turn = List.of(AnthropicGatewayClient.Turn.user("x"));
        stubGateway(503, "{\"type\":\"error\"}");

        for (int i = 0; i < 3; i++) {
            assertThat(g.complete("m", null, turn, null, 0.1, 10)).isEmpty();
        }
        assertThat(captured).hasSize(3);

        // Cầu dao đã mở: lượt thứ 4 không đi ra mạng nữa
        assertThat(g.complete("m", null, turn, null, 0.1, 10)).isEmpty();
        assertThat(captured).hasSize(3);

        // Hết thời gian chờ + cổng sống lại -> gọi lại được và bộ đếm lỗi về 0
        ReflectionTestUtils.setField(g, "skipUntilMillis", 0L);
        stubGateway(200, anthropicReply("OK", "end_turn"));
        assertThat(g.complete("m", null, turn, null, 0.1, 10)).isPresent();
        assertThat(captured).hasSize(4);

        stubGateway(503, "{\"type\":\"error\"}");
        g.complete("m", null, turn, null, 0.1, 10);
        g.complete("m", null, turn, null, 0.1, 10);
        assertThat(g.complete("m", null, turn, null, 0.1, 10)).isEmpty();
        assertThat(captured).hasSize(7); // cần 3 lần lỗi mới (không cộng dồn với lần trước) mới mở lại
    }

    @Test
    @DisplayName("Cầu dao: lỗi cấu hình (403 sai tên model, 401 sai key) không làm ngừng gọi cổng")
    void configurationErrorsDoNotOpenCircuit() {
        AnthropicGatewayClient g = gateway(KEY);
        List<AnthropicGatewayClient.Turn> turn = List.of(AnthropicGatewayClient.Turn.user("x"));
        stubGateway(403, "{\"error\":{\"code\":\"model_not_allowed\"}}");

        for (int i = 0; i < 6; i++) {
            assertThat(g.complete("m", null, turn, null, 0.1, 10)).isEmpty();
        }
        assertThat(captured).hasSize(6);
    }

    @Test
    @DisplayName("Cầu dao: cổng sập thì evaluate() sang Google ngay, không chờ cổng ở các lượt sau")
    void evaluateSkipsDeadGatewayAfterCircuitOpens() {
        stubGateway(503, "{\"type\":\"error\"}");
        stubs.put("/google/gemini-test:generateContent", new Stub(200, googleReply(SAFE_JSON)));
        GeminiApiClient c = client(KEY, "google-key");

        for (int i = 0; i < 5; i++) {
            assertThat(c.evaluate("chiều nay đi cà phê nhé").getCategory()).isEqualTo("NONE");
        }

        long gatewayCalls = paths().stream().filter("/v1/messages"::equals).count();
        long googleCalls = paths().stream().filter(p -> p.startsWith("/google/")).count();
        assertThat(gatewayCalls).isEqualTo(3);
        assertThat(googleCalls).isEqualTo(5);
    }

    // ------------------------------------------------------------------------------------------------------- misc

    @Test
    @DisplayName("canGenerate() đúng khi có cổng HOẶC key Google; embedding (hasValidApiKey) chỉ tính key Google")
    void canGenerateMatrix() {
        assertThat(client("", "").canGenerate()).isFalse();
        assertThat(client(KEY, "").canGenerate()).isTrue();
        assertThat(client("", "google-key").canGenerate()).isTrue();

        assertThat(client(KEY, "").hasValidApiKey()).isFalse();
        assertThat(client(KEY, "").generateEmbedding("xin chào")).isEmpty();
        assertThat(captured).isEmpty();
    }

    @Test
    @DisplayName("unwrapJson(): bỏ hàng rào markdown và chữ thừa quanh JSON")
    void unwrapJsonStripsFencesAndNoise() {
        assertThat(GeminiApiClient.unwrapJson("```json\n{\"a\":1}\n```")).isEqualTo("{\"a\":1}");
        assertThat(GeminiApiClient.unwrapJson("Kết quả: {\"a\":1} hết.")).isEqualTo("{\"a\":1}");
        assertThat(GeminiApiClient.unwrapJson(null)).isEmpty();
    }
}
