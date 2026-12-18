package iuh.fit.postservice.application.service.ranking;

import iuh.fit.postservice.application.service.PostSeenService;
import iuh.fit.postservice.application.service.PostVisibilityService;
import iuh.fit.postservice.domain.entities.Post;
import iuh.fit.postservice.infrastructure.persistence.repository.PostRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Chọn bài ứng viên cho bảng tin xếp hạng: cửa sổ thời gian phải nới theo số bài CÒN DÙNG ĐƯỢC (đã qua quyền xem, chưa xem),
 * không phải số bài thô, nếu không bảng tin "chỉ bài chưa xem" cạn sớm khi người dùng đã xem hết bài gần đây.
 */
@SuppressWarnings("unchecked")
class FeedRankingServiceCandidatesTest {

    private final UUID viewer = UUID.randomUUID();
    private final LocalDateTime now = LocalDateTime.of(2026, 12, 18, 12, 0);

    private PostRepository postRepository;
    private PostVisibilityService visibility;
    private PostSeenService seenService;
    private FeedRankingService service;

    /** Các bài người xem đã xem (do từng test đặt). */
    private final Set<UUID> seen = new HashSet<>();

    @BeforeEach
    void setUp() {
        postRepository = mock(PostRepository.class);
        visibility = mock(PostVisibilityService.class);
        seenService = mock(PostSeenService.class);
        service = new FeedRankingService(postRepository, null, null, null, visibility, null, null, seenService, null, null);

        // Mọi bài đều xem được
        when(visibility.visiblePostIds(any(Collection.class), any(), eq(true))).thenAnswer(inv ->
                ((Collection<Post>) inv.getArgument(0)).stream().map(Post::getId).collect(Collectors.toSet()));
        // PostSeenService.seenAmong trả về phần giao với tập `seen`
        when(seenService.seenAmong(eq(viewer), any(Collection.class))).thenAnswer(inv ->
                ((Collection<UUID>) inv.getArgument(1)).stream().filter(seen::contains).collect(Collectors.toSet()));
    }

    private List<Post> posts(int count) {
        return IntStream.range(0, count)
                .<Post>mapToObj(i -> Post.builder().id(UUID.randomUUID()).authorId(UUID.randomUUID()).build())
                .toList();
    }

    @Test
    void widensTheWindowWhenMostRecentPostsAreAlreadySeen() {
        List<Post> recent = posts(45);                       // cửa sổ 14 ngày: 45 bài
        recent.subList(0, 40).forEach(p -> seen.add(p.getId())); // đã xem 40, còn 5 chưa xem (< 40)
        List<Post> older = posts(50);                        // thêm 50 bài cũ chưa xem ở cửa sổ 60 ngày
        List<Post> widened = new java.util.ArrayList<>(recent);
        widened.addAll(older);
        when(postRepository.findRankingCandidates(any(), any())).thenReturn(recent, widened);

        List<Post> result = service.selectCandidates(viewer, PostRelevanceScorer.Mode.RELEVANCE, true, now);

        assertThat(result).hasSize(55);                       // 5 chưa xem gần đây + 50 cũ chưa xem
        assertThat(result).noneMatch(p -> seen.contains(p.getId()));
        verify(postRepository, times(2)).findRankingCandidates(any(), any());
    }

    @Test
    void stopsAtTheFirstWindowWhenEnoughUnseenPostsRemain() {
        List<Post> recent = posts(60);
        recent.subList(0, 10).forEach(p -> seen.add(p.getId())); // còn 50 chưa xem (>= 40)
        when(postRepository.findRankingCandidates(any(), any())).thenReturn(recent);

        List<Post> result = service.selectCandidates(viewer, PostRelevanceScorer.Mode.RELEVANCE, true, now);

        assertThat(result).hasSize(50);
        verify(postRepository, times(1)).findRankingCandidates(any(), any());
    }

    @Test
    void returnsWhatIsLeftAfterTheWidestWindowWhenThereAreNeverEnoughUnseenPosts() {
        List<Post> few = posts(30);
        few.subList(0, 25).forEach(p -> seen.add(p.getId())); // chỉ còn 5 chưa xem ở mọi cửa sổ
        when(postRepository.findRankingCandidates(any(), any())).thenReturn(few);

        List<Post> result = service.selectCandidates(viewer, PostRelevanceScorer.Mode.RELEVANCE, true, now);

        assertThat(result).hasSize(5);
        verify(postRepository, times(3)).findRankingCandidates(any(), any()); // 14, 60 rồi 365 ngày
    }

    @Test
    void doesNotLookUpSeenPostsWhenTheFullFeedIsRequested() {
        List<Post> recent = posts(45);
        recent.forEach(p -> seen.add(p.getId()));
        when(postRepository.findRankingCandidates(any(), any())).thenReturn(recent);

        List<Post> result = service.selectCandidates(viewer, PostRelevanceScorer.Mode.RELEVANCE, false, now);

        assertThat(result).hasSize(45);                       // bảng tin đầy đủ vẫn gồm cả bài đã xem
        verify(seenService, never()).seenAmong(any(), any());
        verify(postRepository, times(1)).findRankingCandidates(any(), any());
    }
}
