package iuh.fit.postservice.domain.entities;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.FieldDefaults;

import java.time.Instant;
import java.util.UUID;

/** Cảm xúc của một người dùng trên một bình luận (mỗi người một cảm xúc cho mỗi bình luận). */
@Entity
@Table(name = "comment_reactions",
        uniqueConstraints = @UniqueConstraint(name = "uk_comment_reaction_user", columnNames = {"comment_id", "user_id"}),
        indexes = @Index(name = "idx_comment_reaction_comment", columnList = "comment_id"))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@FieldDefaults(level = AccessLevel.PRIVATE)
public class CommentReaction {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    UUID id;

    @Column(name = "comment_id", nullable = false)
    UUID commentId;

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
