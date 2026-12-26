package iuh.fit.postservice.application.service;

import iuh.fit.commonframework.application.exception.BusinessException;
import iuh.fit.commonframework.application.exception.ErrorCode;

import java.util.Set;

/** Bộ cảm xúc được phép dùng cho bình luận và story (cùng bộ với bài viết). */
public final class ReactionEmojis {

    private static final Set<String> ALLOWED = Set.of("👍", "❤️", "😆", "😮", "😢", "😡");

    private ReactionEmojis() {
    }

    public static String requireValid(String emoji) {
        if (emoji == null || !ALLOWED.contains(emoji.trim())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        return emoji.trim();
    }
}
