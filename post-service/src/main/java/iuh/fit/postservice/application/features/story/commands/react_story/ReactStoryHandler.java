package iuh.fit.postservice.application.features.story.commands.react_story;

import iuh.fit.commonframework.application.exception.BusinessException;
import iuh.fit.commonframework.application.exception.ErrorCode;
import iuh.fit.postservice.application.features.story.commands.view_story.ViewStoryCommand;
import iuh.fit.postservice.application.features.story.commands.view_story.ViewStoryHandler;
import iuh.fit.postservice.application.service.ReactionEmojis;
import iuh.fit.postservice.domain.entities.Story;
import iuh.fit.postservice.domain.entities.StoryReaction;
import iuh.fit.postservice.infrastructure.persistence.repository.StoryReactionRepository;
import iuh.fit.postservice.infrastructure.persistence.repository.StoryRepository;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Thả / đổi / bỏ cảm xúc trên story, và xem ai đã thả (chủ story xem tất cả, người khác chỉ thấy của mình). */
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class ReactStoryHandler {

    StoryRepository storyRepository;
    StoryReactionRepository reactionRepository;
    ViewStoryHandler viewStoryHandler;

    /** Trả về emoji hiện tại của người dùng sau khi bấm (null nếu đã bỏ). */
    @Transactional
    public String toggle(UUID storyId, UUID userId, String rawEmoji) {
        String emoji = ReactionEmojis.requireValid(rawEmoji);
        // Dùng chung kiểm tra quyền xem story (ném NOT_FOUND nếu không được xem); thả cảm xúc cũng tính là đã xem
        viewStoryHandler.handle(ViewStoryCommand.builder().storyId(storyId).viewerId(userId).build());

        Optional<StoryReaction> existing = reactionRepository.findByStoryIdAndUserId(storyId, userId);
        if (existing.isPresent() && existing.get().getEmoji().equals(emoji)) {
            reactionRepository.delete(existing.get());
            return null;
        }
        if (existing.isPresent()) {
            existing.get().setEmoji(emoji);
            reactionRepository.save(existing.get());
        } else {
            reactionRepository.save(StoryReaction.builder().storyId(storyId).userId(userId).emoji(emoji).build());
        }
        return emoji;
    }

    @Transactional(readOnly = true)
    public List<StoryReaction> list(UUID storyId, UUID userId) {
        Story story = storyRepository.findByIdAndIsDeletedFalse(storyId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (userId.equals(story.getUserId())) {
            return reactionRepository.findByStoryId(storyId);
        }
        return reactionRepository.findByStoryIdAndUserId(storyId, userId).map(List::of).orElse(List.of());
    }
}
