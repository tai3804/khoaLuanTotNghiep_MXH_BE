package iuh.fit.callservice.application.features.call.commands.reject_call;

import iuh.fit.callservice.application.exception.CallServiceErrorCode;
import iuh.fit.callservice.domain.entities.CallParticipant;
import iuh.fit.callservice.domain.entities.CallSession;
import iuh.fit.callservice.domain.enums.CallStatus;
import iuh.fit.callservice.domain.enums.ChannelType;
import iuh.fit.callservice.domain.enums.ParticipantStatus;
import iuh.fit.callservice.domain.enums.WebRtcSignalType;
import iuh.fit.callservice.infrastructure.persistence.repository.CallParticipantRepository;
import iuh.fit.callservice.infrastructure.persistence.repository.CallSessionRepository;
import iuh.fit.callservice.presentation.dto.response.WebRtcSignalResponse;
import iuh.fit.commonframework.application.exception.BusinessException;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class RejectCallCommandHandler {

    CallSessionRepository callSessionRepository;
    CallParticipantRepository callParticipantRepository;
    SimpMessagingTemplate messagingTemplate;
    KafkaTemplate<String, Object> kafkaTemplate;

    @Transactional
    public void handle(RejectCallCommand command) {
        CallSession session = callSessionRepository.findById(command.getCallSessionId())
                .orElseThrow(() -> new BusinessException(CallServiceErrorCode.CALL_SESSION_NOT_FOUND));

        CallParticipant participant = callParticipantRepository
                .findByCallSessionIdAndUserId(command.getCallSessionId(), command.getCurrentUserId())
                .orElseThrow(() -> new BusinessException(CallServiceErrorCode.NOT_A_CALL_PARTICIPANT));

        participant.setStatus(ParticipantStatus.DECLINED);
        participant.setLeftAt(LocalDateTime.now());
        callParticipantRepository.save(participant);

        // Cuộc gọi 1-1: người nhận từ chối là hết cuộc gọi. Cuộc gọi nhóm: một người từ chối chỉ là riêng người đó,
        // những người khác đang đổ chuông vẫn phải nghe máy được; chỉ khi không còn ai được mời thì mới kết thúc phiên.
        boolean endedBecauseEveryoneDeclined = false;
        if (session.getStatus() == CallStatus.INITIATED && noInviteeLeft(session)) {
            session.setStatus(command.isMissed() ? CallStatus.MISSED : CallStatus.REJECTED);
            session.setEndedAt(LocalDateTime.now());
            session.setDurationInSeconds(0);
            callSessionRepository.save(session);
            endedBecauseEveryoneDeclined = session.getChannelType() == ChannelType.GROUP;
        }

        // Notify caller (host) that call was rejected
        WebRtcSignalResponse rejectSignal = WebRtcSignalResponse.builder()
                .callSessionId(session.getId())
                .senderId(command.getCurrentUserId())
                .targetUserId(session.getHostUserId())
                .signalType(WebRtcSignalType.REJECT)
                .mediaType(session.getMediaType())
                .timestamp(Instant.now())
                .build();

        try {
            messagingTemplate.convertAndSendToUser(
                    session.getHostUserId().toString(),
                    "/queue/call-signal",
                    rejectSignal
            );
            messagingTemplate.convertAndSend(
                    "/topic/call-user." + session.getHostUserId(),
                    rejectSignal
            );
            messagingTemplate.convertAndSend(
                    "/topic/call/" + session.getId(),
                    rejectSignal
            );
            log.info("Sent REJECT signal for call session {} from participant {}", session.getId(), command.getCurrentUserId());
        } catch (Exception e) {
            log.error("Failed to broadcast REJECT signal: {}", e.getMessage());
        }

        // Người cuối cùng được mời đã từ chối: báo cho chủ phòng biết cuộc gọi nhóm đã kết thúc để màn hình đang đổ
        // chuông tự đóng ngay, không phải chờ hết 35 giây.
        if (endedBecauseEveryoneDeclined) {
            WebRtcSignalResponse endSignal = WebRtcSignalResponse.builder()
                    .callSessionId(session.getId())
                    .senderId(command.getCurrentUserId())
                    .targetUserId(session.getHostUserId())
                    .signalType(WebRtcSignalType.END_CALL)
                    .channelType(session.getChannelType())
                    .mediaType(session.getMediaType())
                    .timestamp(Instant.now())
                    .build();
            try {
                messagingTemplate.convertAndSendToUser(
                        session.getHostUserId().toString(),
                        "/queue/call-signal",
                        endSignal
                );
                messagingTemplate.convertAndSend("/topic/call-user." + session.getHostUserId(), endSignal);
                messagingTemplate.convertAndSend("/topic/call/" + session.getId(), endSignal);
            } catch (Exception e) {
                log.error("Failed to broadcast END_CALL after everyone declined: {}", e.getMessage());
            }
        }

        publishCallOutcomeNotification(session, command);
    }

    /** Cuộc gọi 1-1 luôn coi là hết người được mời; cuộc gọi nhóm thì còn ai INVITED/RINGING (ngoài chủ phòng) hay không. */
    private boolean noInviteeLeft(CallSession session) {
        if (session.getChannelType() != ChannelType.GROUP) {
            return true;
        }
        return callParticipantRepository.findByCallSessionId(session.getId()).stream()
                .filter(p -> !p.getUserId().equals(session.getHostUserId()))
                .noneMatch(p -> p.getStatus() == ParticipantStatus.INVITED || p.getStatus() == ParticipantStatus.RINGING);
    }

    private void publishCallOutcomeNotification(CallSession session, RejectCallCommand command) {
        try {
            Map<String, Object> event = new HashMap<>();
            event.put("recipientId", session.getHostUserId().toString());
            event.put("actorId", command.getCurrentUserId().toString());
            event.put("type", command.isMissed() ? "CALL_MISSED" : "CALL_REJECTED");
            event.put("title", command.isMissed() ? "Cuộc gọi nhỡ" : "Cuộc gọi bị từ chối");
            event.put("content", command.isMissed()
                    ? "Người nhận đã không trả lời cuộc gọi của bạn"
                    : "Người nhận đã từ chối cuộc gọi của bạn");
            event.put("targetId", session.getId().toString());
            event.put("targetUrl", "/calls");
            kafkaTemplate.send("notification.in-app.send", event);
        } catch (Exception ignored) {
            // A notification failure must not alter the call result.
        }
    }
}
