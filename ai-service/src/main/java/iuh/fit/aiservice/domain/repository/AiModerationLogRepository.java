package iuh.fit.aiservice.domain.repository;

import iuh.fit.aiservice.domain.entities.AiModerationLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface AiModerationLogRepository extends JpaRepository<AiModerationLog, UUID> {

    Page<AiModerationLog> findByOrderByCreatedAtDesc(Pageable pageable);

    /** Lọc theo hành động / mức độ / đối tượng; chuỗi rỗng nghĩa là không lọc theo trường đó. */
    @Query("SELECT l FROM AiModerationLog l WHERE (:action = '' OR l.actionTaken = :action) "
            + "AND (:severity = '' OR l.severity = :severity) AND (:targetType = '' OR l.targetType = :targetType) "
            + "AND (:q = '' OR LOWER(l.contentSnippet) LIKE LOWER(CONCAT('%', :q, '%')) "
            + "OR LOWER(l.reason) LIKE LOWER(CONCAT('%', :q, '%')) "
            + "OR LOWER(l.extractedKeywords) LIKE LOWER(CONCAT('%', :q, '%'))) "
            + "ORDER BY l.createdAt DESC")
    Page<AiModerationLog> search(@Param("action") String action, @Param("severity") String severity,
                                 @Param("targetType") String targetType, @Param("q") String q, Pageable pageable);

    Page<AiModerationLog> findByActionTaken(String actionTaken, Pageable pageable);

    @Query("SELECT COUNT(l) FROM AiModerationLog l WHERE l.actionTaken != 'ALLOW'")
    long countFlaggedContent();

    boolean existsByTargetTypeAndTargetId(String targetType, UUID targetId);
}

