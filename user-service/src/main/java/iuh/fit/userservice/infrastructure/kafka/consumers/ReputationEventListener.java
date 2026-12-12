package iuh.fit.userservice.infrastructure.kafka.consumers;

import iuh.fit.commonframework.infrastructure.messaging.IdempotentConsumer;
import iuh.fit.userservice.application.service.ReputationService;
import iuh.fit.userservice.presentation.dto.event.ReputationAdjustEvent;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class ReputationEventListener {

    ReputationService reputationService;
    IdempotentConsumer idempotentConsumer;

    // Cấu hình consumer của user-service mặc định giải mã về UserRegisteredEvent, nên cần chỉ định kiểu riêng cho listener này
    @KafkaListener(
            topics = "user.reputation.adjust",
            groupId = "user-service-reputation-group",
            properties = "spring.json.value.default.type=iuh.fit.userservice.presentation.dto.event.ReputationAdjustEvent")
    public void handleReputationAdjust(
            ReputationAdjustEvent event,
            @Header(name = IdempotentConsumer.EVENT_ID_HEADER, required = false) byte[] eventId) {
        log.info("Received reputation event: type={}, user={}, action={}, source={}",
                event.getType(), event.getUserId(), event.getAction(), event.getSourceId());
        // Phạt/hoàn điểm KHÔNG được áp hai lần dù sự kiện bị giao lại (outbox giao ít nhất một lần), và lỗi thật
        // phải ném ra ngoài để Kafka thử lại / đưa vào user.reputation.adjust.DLT thay vì mất sự kiện trong im lặng.
        idempotentConsumer.runOnce("user.reputation.adjust", eventId, () -> {
            if ("REVERT".equals(event.getType())) {
                reputationService.revertPenalties(event);
            } else if ("PENALTY".equals(event.getType())) {
                reputationService.applyPenalty(event);
            } else {
                log.warn("Ignore reputation event with unknown type: {}", event.getType());
            }
        });
    }
}
