package iuh.fit.callservice.infrastructure.realtime;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Nhận sự kiện bình luận mà post-service phát lên Redis Pub/Sub và đẩy tới trình duyệt qua kênh STOMP của call-service.
 *
 * <ul>
 *   <li>{@code /topic/posts/{postId}}: chỉ mã định danh + số đếm. Trang bài viết tự tải bình luận mới qua REST nên vẫn
 *       được kiểm tra quyền xem (bài riêng tư/bạn bè).</li>
 *   <li>{@code /topic/live/{postId}}: nguyên bình luận dưới dạng tín hiệu {@code LIVE_COMMENT} do máy chủ phát. Nội dung và
 *       người gửi lấy từ bản ghi đã lưu nên người xem không thể giả mạo; người gửi không cần có WebSocket sống.</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class PostCommentRelay implements MessageListener {

    public static final String CHANNEL = "rt:post-comments";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    SimpMessagingTemplate messagingTemplate;

    @Override
    @SuppressWarnings("unchecked")
    public void onMessage(Message message, byte[] pattern) {
        try {
            Map<String, Object> event = MAPPER.readValue(message.getBody(), Map.class);
            Object postIdValue = event.get("postId");
            Object typeValue = event.get("event");
            if (postIdValue == null || typeValue == null) {
                return;
            }
            String postId = postIdValue.toString();
            String type = typeValue.toString();

            if ("POST_PUBLISHED".equals(type)) {
                // Bảng tin: chỉ mã định danh + quyền riêng tư; máy khách tự quyết định có phải bài của bạn bè mình không
                Map<String, Object> feedPointer = new LinkedHashMap<>();
                for (String key : new String[]{"event", "postId", "authorId", "privacy", "groupId"}) {
                    feedPointer.put(key, event.get(key));
                }
                messagingTemplate.convertAndSend("/topic/feed", (Object) feedPointer);
                return;
            }

            Map<String, Object> pointer = new LinkedHashMap<>();
            for (String key : new String[]{"event", "postId", "commentId", "parentCommentId", "authorId", "commentCount", "likesCount"}) {
                pointer.put(key, event.get(key));
            }
            messagingTemplate.convertAndSend("/topic/posts/" + postId, (Object) pointer);

            Map<String, Object> signal = new LinkedHashMap<>();
            signal.put("postId", postId);
            signal.put("senderId", event.get("authorId"));
            signal.put("serverEvent", true);
            if ("COMMENT_CREATED".equals(type)) {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("id", event.get("commentId"));
                payload.put("authorId", event.get("authorId"));
                payload.put("content", event.get("content"));
                payload.put("mediaUrl", event.get("mediaUrl"));
                payload.put("parentCommentId", event.get("parentCommentId"));
                payload.put("createdAt", event.get("createdAt"));
                payload.put("commentCount", event.get("commentCount"));
                signal.put("signalType", "LIVE_COMMENT");
                signal.put("payload", payload);
                messagingTemplate.convertAndSend("/topic/live/" + postId, (Object) signal);
            } else if ("COMMENT_DELETED".equals(type)) {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("id", event.get("commentId"));
                payload.put("commentCount", event.get("commentCount"));
                signal.put("signalType", "LIVE_COMMENT_DELETED");
                signal.put("payload", payload);
                messagingTemplate.convertAndSend("/topic/live/" + postId, (Object) signal);
            }
        } catch (Exception e) {
            log.warn("Failed to relay post comment event from Redis: {}", e.getMessage());
        }
    }
}
