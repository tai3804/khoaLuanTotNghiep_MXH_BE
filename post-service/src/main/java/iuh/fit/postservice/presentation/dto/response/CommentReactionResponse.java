package iuh.fit.postservice.presentation.dto.response;

import java.util.Map;

/** Số lượt theo emoji sau khi thả cảm xúc, và emoji hiện tại của người dùng (null nếu đã bỏ). */
public record CommentReactionResponse(Map<String, Long> reactionsCount, String currentUserReaction) {
}
