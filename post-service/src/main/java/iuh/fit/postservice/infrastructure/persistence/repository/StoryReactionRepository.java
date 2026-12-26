package iuh.fit.postservice.infrastructure.persistence.repository;

import iuh.fit.commonframework.infrastructure.persistence.jpa.BaseJpaRepository;
import iuh.fit.postservice.domain.entities.StoryReaction;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface StoryReactionRepository extends BaseJpaRepository<StoryReaction, UUID> {

    Optional<StoryReaction> findByStoryIdAndUserId(UUID storyId, UUID userId);

    List<StoryReaction> findByStoryId(UUID storyId);
}
