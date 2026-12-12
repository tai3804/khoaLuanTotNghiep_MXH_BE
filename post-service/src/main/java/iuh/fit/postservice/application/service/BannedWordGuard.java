package iuh.fit.postservice.application.service;

import iuh.fit.commonframework.application.dto.ApiResponse;
import iuh.fit.commonframework.application.exception.BaseError;
import iuh.fit.commonframework.application.exception.BusinessException;
import iuh.fit.postservice.infrastructure.client.ai.ModerationTextClient;
import iuh.fit.postservice.infrastructure.client.ai.ModerationTextClient.CheckTextRequest;
import iuh.fit.postservice.infrastructure.client.ai.ModerationTextClient.CheckTextResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Chặn ngay (HTTP 400) nội dung chứa từ nằm trong danh sách từ cấm của quản trị viên, trước khi lưu hay phát cho người khác.
 * Việc đối chiếu do ai-service làm (luật cứng, không gọi Gemini). Không hỏi được ai-service (lỗi, quá thời gian) thì cho qua
 * (fail-open), giống {@link ReputationGuard}: một service phụ trợ gặp sự cố không được làm hỏng chức năng bình luận.
 * Phần kiểm duyệt theo ngữ cảnh bằng AI không nằm ở đây.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BannedWordGuard {

    /** Mã lỗi (trường code của phản hồi) khi bình luận chứa từ cấm. */
    public static final int BANNED_WORD_CODE = 40012;

    private final ModerationTextClient moderationTextClient;

    /** Ném BusinessException (400) nếu {@code content} chứa từ cấm; không làm gì nếu sạch, rỗng hoặc không kiểm tra được. */
    public void assertClean(String content) {
        if (content == null || content.isBlank()) {
            return;
        }
        List<String> words;
        try {
            ApiResponse<CheckTextResult> response = moderationTextClient.checkText(new CheckTextRequest(content));
            CheckTextResult result = response != null ? response.getData() : null;
            if (result == null || !result.blocked()) {
                return;
            }
            words = result.bannedWords() != null ? result.bannedWords() : List.of();
        } catch (Exception e) {
            log.warn("Could not check banned words with ai-service, allowing the content: {}", e.getMessage());
            return;
        }
        throw bannedWords(words);
    }

    private static BusinessException bannedWords(List<String> words) {
        String listed = words.isEmpty() ? "" : " (từ khóa: " + String.join(", ", words) + ")";
        String message = "Bình luận chứa từ ngữ không được phép trên hệ thống" + listed + ". Hãy chỉnh sửa lại nội dung rồi gửi lại.";
        return new BusinessException(new BaseError() {
            @Override
            public int getCode() {
                return BANNED_WORD_CODE;
            }

            @Override
            public String getMessage() {
                return message;
            }

            @Override
            public int getStatusCode() {
                return 400;
            }
        });
    }
}
