package iuh.fit.postservice.application.service;

import iuh.fit.commonframework.application.exception.BusinessException;
import iuh.fit.postservice.application.exception.PostServiceErrorCode;
import iuh.fit.postservice.domain.entities.Comment;
import iuh.fit.postservice.domain.entities.CommentReaction;
import iuh.fit.postservice.infrastructure.persistence.repository.CommentReactionRepository;
import iuh.fit.postservice.infrastructure.persistence.repository.CommentRepository;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/** Thả / đổi / bỏ cảm xúc trên bình luận và tổng hợp số lượt cho danh sách bình luận. */
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class CommentReactionService {

    CommentRepository commentRepository;
    CommentReactionRepository reactionRepository;

    public record Summary(Map<String, Long> counts, String myReaction) {
    }

    /** Cùng emoji bấm lần nữa là bỏ; emoji khác là đổi. */
    @Transactional
    public Summary toggle(UUID postId, UUID commentId, UUID userId, String rawEmoji) {
        String emoji = ReactionEmojis.requireValid(rawEmoji);
        Comment comment = commentRepository.findByIdAndDeletedFalse(commentId)
                .filter(c -> c.getPostId().equals(postId))
                .orElseThrow(() -> new BusinessException(PostServiceErrorCode.COMMENT_NOT_FOUND));

        Optional<CommentReaction> existing = reactionRepository.findByCommentIdAndUserId(commentId, userId);
        if (existing.isPresent() && existing.get().getEmoji().equals(emoji)) {
            reactionRepository.delete(existing.get());
        } else if (existing.isPresent()) {
            existing.get().setEmoji(emoji);
            reactionRepository.save(existing.get());
        } else {
            reactionRepository.save(CommentReaction.builder().commentId(commentId).userId(userId).emoji(emoji).build());
        }
        reactionRepository.flush();

        List<CommentReaction> all = reactionRepository.findByCommentId(commentId);
        comment.setLikeCount(all.size()); // giữ likeCount = tổng cảm xúc để các chỗ dùng likeCount (vd. fan cứng) vẫn đúng
        commentRepository.save(comment);
        return summarize(all, userId).getOrDefault(commentId, new Summary(Map.of(), null));
    }

    /** Số lượt theo emoji và cảm xúc của người xem cho từng bình luận trong danh sách. */
    @Transactional(readOnly = true)
    public Map<UUID, Summary> summaries(Collection<UUID> commentIds, UUID viewerId) {
        if (commentIds.isEmpty()) {
            return Map.of();
        }
        return summarize(reactionRepository.findByCommentIdIn(commentIds), viewerId);
    }

    private Map<UUID, Summary> summarize(List<CommentReaction> reactions, UUID viewerId) {
        Map<UUID, List<CommentReaction>> byComment = reactions.stream()
                .collect(Collectors.groupingBy(CommentReaction::getCommentId));
        Map<UUID, Summary> result = new HashMap<>();
        byComment.forEach((id, list) -> {
            Map<String, Long> counts = list.stream()
                    .collect(Collectors.groupingBy(CommentReaction::getEmoji, Collectors.counting()));
            String mine = viewerId == null ? null : list.stream()
                    .filter(r -> viewerId.equals(r.getUserId()))
                    .map(CommentReaction::getEmoji)
                    .findFirst().orElse(null);
            result.put(id, new Summary(counts, mine));
        });
        return result;
    }
}
