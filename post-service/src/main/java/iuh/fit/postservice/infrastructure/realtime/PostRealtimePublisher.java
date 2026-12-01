package iuh.fit.postservice.infrastructure.realtime;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

/**
 * Phát sự kiện thời gian thực của bài viết (bình luận mới/xoá...) lên Redis Pub/Sub.
 *
 * <p>Người gửi chỉ cần gọi REST; máy chủ lưu rồi phát cho mọi người đang xem qua Redis -> call-service (nơi giữ các kênh STOMP)
 * -> trình duyệt. Nhờ vậy việc người khác có thấy bình luận hay không không còn phụ thuộc vào WebSocket của người gửi
 * (rớt mạng, token hết hạn, chưa kịp nối lại...), và dịch vụ nhận có thể mở rộng nhiều bản vì Redis chia sẻ kênh.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class PostRealtimePublisher {

    /** Kênh Redis cho sự kiện bình luận (call-service lắng nghe kênh này). */
    public static final String COMMENT_CHANNEL = "rt:post-comments";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    StringRedisTemplate redisTemplate;

    /**
     * Phát SAU KHI giao dịch hiện tại commit để người nhận không bao giờ thấy dữ liệu chưa lưu (hoặc bị rollback).
     * Lỗi Redis chỉ ghi log: bình luận đã lưu, người xem vẫn thấy khi tải lại hoặc khi nạp bù.
     */
    public void publishAfterCommit(String channel, Map<String, Object> payload) {
        Runnable send = () -> {
            try {
                redisTemplate.convertAndSend(channel, MAPPER.writeValueAsString(payload));
            } catch (Exception e) {
                log.warn("Failed to publish realtime event to {}: {}", channel, e.getMessage());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send.run();
                }
            });
        } else {
            send.run();
        }
    }
}
