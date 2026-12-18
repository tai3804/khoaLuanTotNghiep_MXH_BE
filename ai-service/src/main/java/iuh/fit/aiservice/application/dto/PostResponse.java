package iuh.fit.aiservice.application.dto;

import lombok.Data;
import java.util.UUID;

@Data
public class PostResponse {
    private UUID id;
    private UUID authorId;
    private String content;
    private String status;
    private Double relevanceScore;
    private Long likeCount;
    private Long commentCount;
    private Long shareCount;
}
