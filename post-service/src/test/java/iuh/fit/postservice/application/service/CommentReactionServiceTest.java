package iuh.fit.postservice.application.service;

import iuh.fit.commonframework.application.exception.BusinessException;
import iuh.fit.postservice.domain.entities.Comment;
import iuh.fit.postservice.domain.entities.CommentReaction;
import iuh.fit.postservice.infrastructure.persistence.repository.CommentReactionRepository;
import iuh.fit.postservice.infrastructure.persistence.repository.CommentRepository;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CommentReactionServiceTest {

    private final UUID postId = UUID.randomUUID();
    private final UUID commentId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    /** Kho cảm xúc trong bộ nhớ, đủ để kiểm tra logic thả / đổi / bỏ. */
    private final List<CommentReaction> store = new ArrayList<>();
    private final Comment comment = Comment.builder().postId(postId).authorId(UUID.randomUUID()).build();
    private final CommentReactionService service = build();

    private CommentReactionService build() {
        CommentRepository comments = mock(CommentRepository.class);
        CommentReactionRepository reactions = mock(CommentReactionRepository.class);
        when(comments.findByIdAndDeletedFalse(commentId)).thenReturn(Optional.of(comment));
        when(reactions.findByCommentIdAndUserId(any(), any()))
                .thenAnswer(inv -> store.stream().filter(r -> r.getUserId().equals(inv.getArgument(1))).findFirst());
        when(reactions.findByCommentId(any())).thenAnswer(inv -> List.copyOf(store));
        when(reactions.save(any(CommentReaction.class))).thenAnswer(inv -> {
            CommentReaction r = inv.getArgument(0);
            if (!store.contains(r)) store.add(r);
            return r;
        });
        org.mockito.Mockito.doAnswer(inv -> store.remove((CommentReaction) inv.getArgument(0)))
                .when(reactions).delete(any(CommentReaction.class));
        return new CommentReactionService(comments, reactions);
    }

    @Test
    void addChangeAndRemoveReaction() {
        var added = service.toggle(postId, commentId, userId, "👍");
        assertThat(added.myReaction()).isEqualTo("👍");
        assertThat(added.counts()).containsEntry("👍", 1L);
        assertThat(comment.getLikeCount()).isEqualTo(1);

        var changed = service.toggle(postId, commentId, userId, "❤️");
        assertThat(changed.myReaction()).isEqualTo("❤️");
        assertThat(changed.counts()).containsOnlyKeys("❤️");

        var removed = service.toggle(postId, commentId, userId, "❤️");
        assertThat(removed.myReaction()).isNull();
        assertThat(removed.counts()).isEmpty();
        assertThat(comment.getLikeCount()).isZero();
    }

    @Test
    void rejectsEmojiOutsideTheAllowedSet() {
        assertThatThrownBy(() -> service.toggle(postId, commentId, userId, "💩"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void rejectsCommentOfAnotherPost() {
        assertThatThrownBy(() -> service.toggle(UUID.randomUUID(), commentId, userId, "👍"))
                .isInstanceOf(BusinessException.class);
    }
}
