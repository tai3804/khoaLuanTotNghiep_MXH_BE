package iuh.fit.aiservice.presentation.controller;

import iuh.fit.aiservice.application.service.AiModerationService;
import iuh.fit.commonframework.application.dto.ApiResponse;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * API nội bộ cho các service khác (cần header X-Internal-Key, xem InternalApiKeyFilter; gateway không route đường dẫn này).
 */
@RestController
@RequestMapping("/api/v1/internal/moderation")
@RequiredArgsConstructor
public class InternalModerationController {

    private final AiModerationService aiModerationService;

    /** Kiểm tra nhanh luật cứng (từ cấm của quản trị viên) cho văn bản cần trả lời tức thì, ví dụ bình luận. Không gọi Gemini. */
    @PostMapping("/check-text")
    public ResponseEntity<ApiResponse<CheckTextResult>> checkText(@RequestBody CheckTextRequest request) {
        List<String> words = aiModerationService.findBannedWords(request.getContent());
        return ResponseEntity.ok(ApiResponse.success(new CheckTextResult(!words.isEmpty(), words), "OK"));
    }

    @Data
    public static class CheckTextRequest {
        private String content;
    }

    public record CheckTextResult(boolean blocked, List<String> bannedWords) {
    }
}
