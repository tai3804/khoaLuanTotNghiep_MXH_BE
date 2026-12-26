package iuh.fit.postservice.domain.entities;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.FieldDefaults;

import java.time.Instant;
import java.util.UUID;

/** Cảm xúc của một người dùng trên một story (mỗi người một cảm xúc cho mỗi story). */
@Entity
@Table(name = "story_reactions",
        uniqueConstraints = @UniqueConstraint(name = "uk_story_reaction_user", columnNames = {"story_id", "user_id"}),
        indexes = @Index(name = "idx_story_reaction_story", columnList = "story_id"))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@FieldDefaults(level = AccessLevel.PRIVATE)
public class StoryReaction {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    UUID id;

    @Column(name = "story_id", nullable = false)
    UUID storyId;

    @Column(name = "user_id", nullable = false)
    UUID userId;

    @Column(name = "emoji", nullable = false, length = 16)
    String emoji;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = Instant.now();
    }
}
