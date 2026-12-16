package iuh.fit.callservice.application.features.call.commands.join_call;

import iuh.fit.commonframework.application.exception.BusinessException;
import iuh.fit.callservice.application.exception.CallServiceErrorCode;
import iuh.fit.callservice.application.mapper.CallFeatureMapper;
import iuh.fit.callservice.domain.entities.CallParticipant;
import iuh.fit.callservice.domain.entities.CallSession;
import iuh.fit.callservice.domain.enums.*;
import iuh.fit.callservice.infrastructure.persistence.repository.CallParticipantRepository;
import iuh.fit.callservice.infrastructure.persistence.repository.CallSessionRepository;
import iuh.fit.callservice.presentation.dto.response.WebRtcSignalResponse;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class JoinCallCommandHandler {

    CallSessionRepository callSessionRepository;
    CallParticipantRepository callParticipantRepository;
    CallFeatureMapper callFeatureMapper;
    SimpMessagingTemplate messagingTemplate;

    @Transactional
    public JoinCallResult handle(JoinCallCommand command) {
        CallSession session = callSessionRepository.findById(command.getCallSessionId())
                .orElseThrow(() -> new BusinessException(CallServiceErrorCode.CALL_SESSION_NOT_FOUND));

        if (session.getStatus() == CallStatus.ENDED
                || session.getStatus() == CallStatus.MISSED
                || session.getStatus() == CallStatus.REJECTED) {
            throw new BusinessException(CallServiceErrorCode.CALL_SESSION_ALREADY_ENDED);
        }

        Optional<CallParticipant> participantOpt = callParticipantRepository
                .findByCallSessionIdAndUserId(command.getCallSessionId(), command.getCurrentUserId());

        // Check if user is banned from this live stream session
        if (participantOpt.isPresent() && participantOpt.get().getStatus() == ParticipantStatus.BANNED) {
            throw new BusinessException(CallServiceErrorCode.USER_BANNED_FROM_CALL);
        }

        if (session.getChannelType() == ChannelType.DIRECT
                && participantOpt.isEmpty()
                && !command.getCurrentUserId().equals(session.getHostUserId())) {
            throw new BusinessException(CallServiceErrorCode.NOT_A_CALL_PARTICIPANT);
        }

        CallParticipant participant;
        if (participantOpt.isPresent()) {
            participant = participantOpt.get();
            participant.setStatus(ParticipantStatus.CONNECTED);
            participant.setJoinedAt(LocalDateTime.now());
        } else {
            participant = CallParticipant.builder()
                    .callSessionId(command.getCallSessionId())
                    .userId(command.getCurrentUserId())
                    .role(command.getCurrentUserId().equals(session.getHostUserId())
                            ? ParticipantRole.HOST : ParticipantRole.PARTICIPANT)
                    .status(ParticipantStatus.CONNECTED)
                    .joinedAt(LocalDateTime.now())
                    .build();
        }
        callParticipantRepository.save(participant);

        if (session.getStatus() == CallStatus.INITIATED) {
            session.setStatus(CallStatus.ACTIVE);
            callSessionRepository.save(session);
        }

        List<CallParticipant> allParticipants = callParticipantRepository.findByCallSessionId(session.getId());
        List<JoinCallResult.ParticipantResult> participantResults = allParticipants.stream()
                .map(callFeatureMapper::toJoinParticipantResult)
                .toList();

        // Broadcast real viewer count to live room if session is associated with a post
        if (session.getConversationId() != null) {
            // Người xem = những người đang kết nối, không tính chủ phòng (nếu không 1 người xem sẽ hiện thành 2)
            long connectedCount = allParticipants.stream()
                    .filter(p -> p.getStatus() == ParticipantStatus.CONNECTED)
                    .filter(p -> !p.getUserId().equals(session.getHostUserId()))
                    .count();
            WebRtcSignalResponse countSignal = WebRtcSignalResponse.builder()
                    .callSessionId(session.getId())
                    .senderId(command.getCurrentUserId())
                    .signalType(WebRtcSignalType.VIEWER_COUNT)
                    .viewerCount((int) connectedCount)
                    .timestamp(Instant.now())
                    .build();
            try {
                messagingTemplate.convertAndSend("/topic/live/" + session.getConversationId(), countSignal);
            } catch (Exception ignored) {}
        }

        return callFeatureMapper.toJoinCallResult(session, participantResults);
    }
}
