package iuh.fit.aiservice.application.service;

import iuh.fit.aiservice.application.dto.PostResponse;
import iuh.fit.aiservice.application.service.knowledge.KnowledgeSearchService;
import iuh.fit.aiservice.application.service.rag.RagContextBuilder;
import iuh.fit.aiservice.application.service.rag.RagContextBuilder.Augmented;
import iuh.fit.aiservice.application.service.rag.RagContextBuilder.Passage;
import iuh.fit.aiservice.infrastructure.feign.PostFeignClient;
import iuh.fit.commonframework.application.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Bước truy xuất của RAG cho trợ lý chat, từ hai nguồn:
 * <ol>
 * <li><b>Kho tri thức</b> (tài liệu hướng dẫn trong pgvector): trả lời câu hỏi về cách dùng và quy định của KLTN Social. Chỉ những đoạn
 * đủ giống mới được dùng, và người hỏi chỉ thấy tài liệu đúng vai trò của mình.</li>
 * <li><b>Bài viết</b>: tìm kiếm lai của post-service kèm JWT của người hỏi (được chuyển tiếp bởi Feign interceptor), nên chỉ những bài
 * người đó được phép xem mới trở thành tư liệu.</li>
 * </ol>
 * Mỗi nguồn lỗi độc lập và bị nuốt: nguồn còn lại vẫn dùng được, và nếu cả hai đều lỗi thì trợ lý quay về trò chuyện thường.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RagAssistantService {

    private static final int RETRIEVE_SIZE = 8;
    private static final int KNOWLEDGE_TOP_K = 3;
    /** Chế độ xếp hạng "Nổi bật" của post-service, cũng là tab "Nổi bật" trên web. */
    private static final String TRENDING_SORT = "trending";

    private final PostFeignClient postFeignClient;
    private final KnowledgeSearchService knowledgeSearch;

    /** Truy xuất tư liệu và dựng lời nhắc. Không cần hoặc không tìm được tư liệu thì {@code sources} rỗng. */
    public Augmented prepare(String question, Set<String> audiences) {
        return prepare(question, List.of(), audiences);
    }

    /**
     * Như {@link #prepare(String, Set)} nhưng câu hỏi ngắn được truy xuất cùng tin trước của người dùng
     * ({@link RagContextBuilder#retrievalQuery}), để câu nối tiếp như "bài viết hot ý" không mất ngữ cảnh.
     * Lời nhắc gửi cho mô hình vẫn dùng đúng câu hỏi gốc.
     */
    public Augmented prepare(String question, List<String> priorUserMessages, Set<String> audiences) {
        // Câu nối tiếp rất ngắn như "hot ý" không qua được ngưỡng độ dài, nhưng vẫn là một câu hỏi thật về bài nổi bật
        boolean trending = RagContextBuilder.asksForTrendingPosts(question, priorUserMessages);
        if (!trending && !RagContextBuilder.shouldRetrieve(question)) {
            return new Augmented(question, List.of());
        }
        String query = RagContextBuilder.retrievalQuery(question, priorUserMessages);
        List<Passage> ranked = new ArrayList<>();

        // 1) Tài liệu hướng dẫn. Chạy trước để vector của câu hỏi nằm sẵn trong bộ nhớ đệm cho lần tìm bài viết ngay sau đó.
        try {
            for (KnowledgeSearchService.Hit hit : knowledgeSearch.search(query, KNOWLEDGE_TOP_K, audiences)) {
                ranked.add(Passage.doc(hit.key(), hit.docTitle() + " > " + hit.heading(), hit.content()));
            }
        } catch (Exception e) {
            log.warn("Knowledge retrieval failed, continuing without documents: {}", e.getMessage());
        }

        // 2) Bài viết. Hỏi bài hot/nổi bật thì lấy đúng bảng tin "Nổi bật" (xếp theo tương tác), không tìm theo nghĩa của chữ "hot":
        // tìm theo nghĩa chỉ trả về bài có nội dung giống câu hỏi chứ không phải bài nhiều tương tác, nên trước đây trợ lý trả lời
        // "chưa có bài hot" rồi đưa một bài lạc đề.
        boolean trendingFetched = false;
        int postCandidates = 0;
        try {
            ApiResponse<List<PostResponse>> resp = trending
                    ? postFeignClient.rankedPosts(TRENDING_SORT, RETRIEVE_SIZE)
                    : postFeignClient.searchPosts(query, RETRIEVE_SIZE);
            List<PostResponse> posts = resp == null || resp.getData() == null ? List.of() : resp.getData();
            for (PostResponse p : posts) {
                String text = trending
                        ? RagContextBuilder.trendingText(p.getContent(), p.getLikeCount(), p.getCommentCount(), p.getShareCount())
                        : p.getContent();
                ranked.add(new Passage(p.getId(), text));
            }
            postCandidates = posts.size();
            trendingFetched = trending;
        } catch (Exception e) {
            log.warn("Post retrieval failed, continuing without posts: {}", e.getMessage());
        }

        Augmented augmented = RagContextBuilder.augment(question, ranked, trending);
        // Hỏi bài hot mà bảng tin Nổi bật đang trống: nói rõ cho mô hình biết, kẻo nó bịa hoặc đưa bài không liên quan
        if (trendingFetched && postCandidates == 0) {
            augmented = new Augmented("Hiện chưa có bài viết nổi bật nào trên KLTN Social mà người dùng này xem được. "
                    + "Nếu người dùng hỏi về bài hot, nói thẳng điều đó, không bịa bài viết.\n\n" + augmented.prompt(), augmented.sources());
        }
        log.debug("RAG retrieved {} candidates ({}), {} used as sources", ranked.size(), trending ? "trending" : "search",
                augmented.sources().size());
        return augmented;
    }
}
