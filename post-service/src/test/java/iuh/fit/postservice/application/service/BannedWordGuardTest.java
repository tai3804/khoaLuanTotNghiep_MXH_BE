package iuh.fit.postservice.application.service;

import iuh.fit.commonframework.application.dto.ApiResponse;
import iuh.fit.commonframework.application.exception.BusinessException;
import iuh.fit.postservice.infrastructure.client.ai.ModerationTextClient;
import iuh.fit.postservice.infrastructure.client.ai.ModerationTextClient.CheckTextRequest;
import iuh.fit.postservice.infrastructure.client.ai.ModerationTextClient.CheckTextResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BannedWordGuardTest {

    private final AtomicInteger calls = new AtomicInteger();

    private BannedWordGuard guardWith(Function<CheckTextRequest, ApiResponse<CheckTextResult>> behaviour) {
        ModerationTextClient client = request -> {
            calls.incrementAndGet();
            return behaviour.apply(request);
        };
        return new BannedWordGuard(client);
    }

    private static ApiResponse<CheckTextResult> response(boolean blocked, String... words) {
        return ApiResponse.success(new CheckTextResult(blocked, List.of(words)), "OK");
    }

    @Test
    void blockedContentIsRejectedWith400AndNamesTheWords() {
        BannedWordGuard guard = guardWith(request -> response(true, "scam", "123"));

        assertThatThrownBy(() -> guard.assertClean("trang này scam 123"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode().getStatusCode()).isEqualTo(400);
                    assertThat(e.getErrorCode().getCode()).isEqualTo(BannedWordGuard.BANNED_WORD_CODE);
                    assertThat(e.getMessage()).contains("scam").contains("123");
                });
    }

    @Test
    void cleanContentPasses() {
        BannedWordGuard guard = guardWith(request -> response(false));
        assertThatCode(() -> guard.assertClean("Hôm nay trời đẹp")).doesNotThrowAnyException();
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void blankOrMissingContentIsNotSentToAiService() {
        BannedWordGuard guard = guardWith(request -> response(true, "scam"));
        assertThatCode(() -> guard.assertClean(null)).doesNotThrowAnyException();
        assertThatCode(() -> guard.assertClean("   ")).doesNotThrowAnyException();
        // Bình luận chỉ có ảnh (nội dung rỗng) không cần hỏi ai-service
        assertThat(calls.get()).isZero();
    }

    @Test
    void failsOpenWhenAiServiceIsDownOrAnswersNothing() {
        assertThatCode(() -> guardWith(request -> { throw new RuntimeException("ai-service down"); }).assertClean("scam"))
                .doesNotThrowAnyException();
        assertThatCode(() -> guardWith(request -> null).assertClean("scam")).doesNotThrowAnyException();
        assertThatCode(() -> guardWith(request -> ApiResponse.success(null, "OK")).assertClean("scam")).doesNotThrowAnyException();
    }

    @Test
    void blockedWithoutWordListStillRejects() {
        BannedWordGuard guard = guardWith(request -> ApiResponse.success(new CheckTextResult(true, null), "OK"));
        assertThatThrownBy(() -> guard.assertClean("x"))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getErrorCode().getStatusCode()).isEqualTo(400));
    }
}
