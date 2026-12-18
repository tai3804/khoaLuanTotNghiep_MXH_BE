package iuh.fit.aiservice.application.service;

import iuh.fit.aiservice.application.dto.PostResponse;
import iuh.fit.aiservice.application.service.knowledge.KnowledgeSearchService;
import iuh.fit.aiservice.application.service.rag.RagContextBuilder.Augmented;
import iuh.fit.aiservice.infrastructure.feign.PostFeignClient;
import iuh.fit.commonframework.application.dto.ApiResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Trợ lý AI: hỏi bài hot thì lấy bảng tin Nổi bật, không tìm theo nghĩa của chữ \"hot\"")
class RagAssistantServiceTrendingTest {

    private static final Set<String> AUDIENCES = Set.of("USER");

    private PostFeignClient posts;
    private KnowledgeSearchService knowledge;
    private RagAssistantService service;

    @BeforeEach
    void setUp() {
        posts = mock(PostFeignClient.class);
        knowledge = mock(KnowledgeSearchService.class);
        service = new RagAssistantService(posts, knowledge);
    }

    private static PostResponse post(String content, long likes, long comments) {
        PostResponse p = new PostResponse();
        p.setId(UUID.randomUUID());
        p.setContent(content);
        p.setLikeCount(likes);
        p.setCommentCount(comments);
        return p;
    }

    private static ApiResponse<List<PostResponse>> ok(List<PostResponse> data) {
        ApiResponse<List<PostResponse>> r = new ApiResponse<>();
        r.setData(data);
        return r;
    }

    @Test
    @DisplayName("Hỏi bài hot: lấy bảng tin Nổi bật kèm số liệu, không gọi tìm kiếm theo nghĩa")
    void trendingQuestionUsesTheRankedFeed() {
        when(posts.rankedPosts(eq("trending"), anyInt())).thenReturn(ok(List.of(
                post("Mẹo ôn thi TOEIC", 40, 5), post("Review quán cà phê", 12, 0))));

        Augmented a = service.prepare("Có bài viết nào đang hot ko", List.of(), AUDIENCES);

        verify(posts, never()).searchPosts(anyString(), anyInt());
        assertEquals(2, a.sources().size());
        assertTrue(a.prompt().contains("=== BÀI VIẾT NỔI BẬT ==="));
        assertTrue(a.prompt().contains("[1] (40 lượt thích, 5 bình luận) Mẹo ôn thi TOEIC"));
        assertTrue(a.prompt().contains("[2] (12 lượt thích) Review quán cà phê"));
    }

    @Test
    @DisplayName("Câu nối tiếp ngắn 'hot ý' (dưới ngưỡng độ dài) vẫn lấy bảng tin Nổi bật")
    void veryShortFollowUpStillRetrievesTrending() {
        when(posts.rankedPosts(eq("trending"), anyInt())).thenReturn(ok(List.of(post("Bài A", 3, 1))));

        Augmented a = service.prepare("hot ý", List.of("có bài viết nào không"), AUDIENCES);

        assertEquals(1, a.sources().size());
        verify(posts, never()).searchPosts(anyString(), anyInt());
    }

    @Test
    @DisplayName("Câu hỏi thường vẫn tìm bài theo nghĩa và không đụng đến bảng tin Nổi bật")
    void ordinaryQuestionKeepsUsingSearch() {
        when(posts.searchPosts(anyString(), anyInt())).thenReturn(ok(List.of(post("Bài về TOEIC", 0, 0))));

        Augmented a = service.prepare("Có bài nào về TOEIC không", List.of(), AUDIENCES);

        verify(posts, never()).rankedPosts(anyString(), anyInt());
        assertEquals(1, a.sources().size());
        assertFalse(a.prompt().contains("NỔI BẬT"));
    }

    @Test
    @DisplayName("Bảng tin Nổi bật trống: báo cho mô hình là chưa có bài, không có nguồn nào")
    void emptyTrendingFeedIsStatedExplicitly() {
        when(posts.rankedPosts(eq("trending"), anyInt())).thenReturn(ok(List.of()));

        Augmented a = service.prepare("Bài viết nào đang hot", List.of(), AUDIENCES);

        assertTrue(a.sources().isEmpty());
        assertTrue(a.prompt().startsWith("Hiện chưa có bài viết nổi bật nào"));
        assertTrue(a.prompt().endsWith("Bài viết nào đang hot"));
    }

    @Test
    @DisplayName("post-service lỗi khi lấy bảng tin Nổi bật: không ném lỗi, trò chuyện thường và không nói 'chưa có bài'")
    void trendingFailureFallsBackToPlainQuestion() {
        when(posts.rankedPosts(anyString(), anyInt())).thenThrow(new RuntimeException("post-service down"));

        Augmented a = service.prepare("Bài viết nào đang hot", List.of(), AUDIENCES);

        assertTrue(a.sources().isEmpty());
        assertEquals("Bài viết nào đang hot", a.prompt());
    }

    @Test
    @DisplayName("Kho tri thức vẫn được dùng khi hỏi bài hot")
    void knowledgeBaseStillSearchedForTrendingQuestions() {
        when(posts.rankedPosts(anyString(), anyInt())).thenReturn(ok(List.of(post("Bài A", 1, 1))));

        service.prepare("Bài viết nổi bật hiển thị ở đâu", List.of(), AUDIENCES);

        verify(knowledge).search(anyString(), anyInt(), any());
    }
}
