package iuh.fit.notificationservice.infrastructure.kafka.consumers;

import iuh.fit.commonframework.infrastructure.messaging.IdempotentConsumer;
import iuh.fit.notificationservice.application.features.notification.commands.create_notification.CreateNotificationCommand;
import iuh.fit.notificationservice.application.features.notification.commands.create_notification.CreateNotificationHandler;
import iuh.fit.notificationservice.domain.enums.NotificationType;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class InAppNotificationEventListener {

    CreateNotificationHandler createNotificationHandler;
    IdempotentConsumer idempotentConsumer;

    @KafkaListener(topics = "notification.in-app.send", groupId = "notification-service-group")
    public void handleInAppNotificationEvent(
            Map<String, Object> event,
            @Header(name = IdempotentConsumer.EVENT_ID_HEADER, required = false) byte[] eventId) {
        log.info("Received Kafka in-app notification event: {}", event);

        String recipientIdStr = (String) event.get("recipientId");
        String actorIdStr = (String) event.get("actorId");
        String typeStr = (String) event.get("type");
        String title = (String) event.get("title");
        String content = (String) event.get("content");
        String targetId = (String) event.get("targetId");
        String targetUrl = (String) event.get("targetUrl");
        String avatarUrl = (String) event.get("avatarUrl");
        String reactionType = (String) event.get("reactionType");

        // Nếu chưa có, lấy từ query param targetUrl (?reaction=...)
        if ((reactionType == null || reactionType.isBlank()) && targetUrl != null && targetUrl.contains("reaction=")) {
            int idx = targetUrl.indexOf("reaction=");
            String sub = targetUrl.substring(idx + 9);
            int amp = sub.indexOf('&');
            reactionType = (amp != -1 ? sub.substring(0, amp) : sub).toUpperCase();
        }

        if (recipientIdStr == null || title == null || content == null || typeStr == null) {
            log.warn("Invalid payload received for in-app notification event: {}", event);
            return;
        }

        // UUID/enum sai là lỗi dữ liệu (IllegalArgumentException): vào DLT ngay, không thử lại.
        UUID recipientId = UUID.fromString(recipientIdStr);
        UUID actorId = actorIdStr != null ? UUID.fromString(actorIdStr) : null;
        NotificationType type = NotificationType.valueOf(typeStr);

        CreateNotificationCommand command = CreateNotificationCommand.builder()
                .recipientId(recipientId)
                .actorId(actorId)
                .type(type)
                .title(title)
                .content(content)
                .targetId(targetId)
                .targetUrl(targetUrl)
                .avatarUrl(avatarUrl)
                .reactionType(reactionType)
                .build();

        // Cùng một sự kiện bị giao lại thì chỉ tạo thông báo một lần. Lỗi thật (DB...) được ném ra để Kafka
        // thử lại, hết lượt thì vào notification.in-app.send.DLT thay vì mất thông báo trong im lặng.
        boolean created = idempotentConsumer.runOnce("notification.in-app.send", eventId,
                () -> createNotificationHandler.handle(command));
        if (created) {
            log.info("Successfully created in-app notification for recipient {} via Kafka event", recipientId);
        }
    }
}
