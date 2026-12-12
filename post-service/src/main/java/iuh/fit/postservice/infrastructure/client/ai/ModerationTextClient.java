package iuh.fit.postservice.infrastructure.client.ai;

import iuh.fit.commonframework.application.dto.ApiResponse;
import iuh.fit.postservice.infrastructure.client.InternalApiKeyClientConfig;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;

/**
 * Luật cứng của ai-service (từ cấm do quản trị viên thêm) cho nội dung phải trả lời tức thì. API nội bộ, cần X-Internal-Key.
 * Timeout ngắn được đặt riêng theo contextId trong application.yaml: bình luận không được treo vì ai-service chậm.
 */
@FeignClient(
        name = "ai-service",
        contextId = "moderationTextClient",
        url = "${AI_SERVICE_URL:}",
        configuration = InternalApiKeyClientConfig.class)
public interface ModerationTextClient {

    @PostMapping("/api/v1/internal/moderation/check-text")
    ApiResponse<CheckTextResult> checkText(@RequestBody CheckTextRequest request);

    record CheckTextRequest(String content) { }

    record CheckTextResult(boolean blocked, List<String> bannedWords) { }
}
