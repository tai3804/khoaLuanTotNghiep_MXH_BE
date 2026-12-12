package iuh.fit.chatservice.presentation.controller.v1;

import iuh.fit.chatservice.application.features.message.commands.send_message.SendMessageCommand;
import iuh.fit.chatservice.application.features.message.commands.send_message.SendMessageCommandHandler;
import iuh.fit.chatservice.application.features.message.commands.send_message.SendMessageResult;
import iuh.fit.chatservice.domain.enums.MemberStatus;
import iuh.fit.chatservice.infrastructure.persistence.repository.ConversationMemberRepository;
import iuh.fit.chatservice.presentation.dto.request.SendMessageRequest;
import iuh.fit.chatservice.presentation.dto.response.MessageResponse;
import iuh.fit.chatservice.presentation.mapper.ChatPresentationMapper;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Controller;

import java.security.Principal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Controller
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class WebSocketChatController {

    SendMessageCommandHandler sendMessageCommandHandler;
    SimpMessagingTemplate messagingTemplate;
    ChatPresentationMapper chatPresentationMapper;
    StringRedisTemplate redisTemplate;
    ConversationMemberRepository conversationMemberRepository;

    @MessageMapping("/chat.sendMessage/{conversationId}")
    public void sendMessage(
            @DestinationVariable UUID conversationId,
            @Payload SendMessageRequest request,
            Principal principal,
            SimpMessageHeaderAccessor headerAccessor) {

        UUID senderId = null;
        if (principal instanceof org.springframework.security.authentication.AbstractAuthenticationToken token) {
            if (token.getPrincipal() instanceof Jwt jwt) {
                senderId = UUID.fromString(jwt.getSubject());
            }
        }

        if (senderId == null && principal != null) {
            try {
                senderId = UUID.fromString(principal.getName());
            } catch (Exception ignored) {
            }
        }

        if (senderId == null && headerAccessor != null && headerAccessor.getSessionAttributes() != null) {
            Object userIdObj = headerAccessor.getSessionAttributes().get("userId");
            if (userIdObj != null) {
                try {
                    senderId = UUID.fromString(userIdObj.toString());
                } catch (Exception ignored) {
                }
            }
        }

        if (senderId == null) {
            log.error("Unauthenticated WebSocket message attempt to conversation: {}", conversationId);
            return;
        }

        if (request == null || !request.isSendableByClient()) {
            log.warn("Rejected invalid chat message (SYSTEM type or empty) from {} to {}", senderId, conversationId);
            return;
        }
        SendMessageCommand command = chatPresentationMapper.toSendMessageCommand(request, conversationId, senderId);
        SendMessageResult result = sendMessageCommandHandler.handle(command);
        MessageResponse response = chatPresentationMapper.toResponse(result);

        // Broadcast to topic /topic/conversations/{conversationId}
        messagingTemplate.convertAndSend("/topic/conversations/" + conversationId, response);
    }

    /**
     * Chỉ báo "đang nhập". Máy khách gửi {typing:true} khi gõ (và {typing:false} khi dừng/gửi); chỉ phát lại cho các thành viên
     * của cuộc trò chuyện qua /topic/conversations/{id}/typing. Dùng Redis để (1) giới hạn tối đa 1 sự kiện "đang nhập" mỗi
     * 0,5 giây cho mỗi (cuộc trò chuyện, người dùng), (2) nhớ tạm quyền thành viên 2 phút, nên mỗi phím gõ không gây truy vấn DB.
     */
    @MessageMapping("/chat.typing/{conversationId}")
    public void typing(
            @DestinationVariable UUID conversationId,
            @Payload(required = false) Map<String, Object> body,
            Principal principal,
            SimpMessageHeaderAccessor headerAccessor) {

        UUID userId = null;
        if (principal instanceof org.springframework.security.authentication.AbstractAuthenticationToken token
                && token.getPrincipal() instanceof Jwt jwt) {
            userId = UUID.fromString(jwt.getSubject());
        }
        if (userId == null && principal != null) {
            try {
                userId = UUID.fromString(principal.getName());
            } catch (Exception ignored) {
            }
        }
        if (userId == null && headerAccessor != null && headerAccessor.getSessionAttributes() != null) {
            Object userIdObj = headerAccessor.getSessionAttributes().get("userId");
            if (userIdObj != null) {
                try {
                    userId = UUID.fromString(userIdObj.toString());
                } catch (Exception ignored) {
                }
            }
        }
        if (userId == null) {
            return;
        }

        boolean typing = body == null || !Boolean.FALSE.equals(body.get("typing"));
        try {
            if (typing) {
                Boolean first = redisTemplate.opsForValue()
                        .setIfAbsent("chat:typing:" + conversationId + ":" + userId, "1", Duration.ofMillis(500));
                if (!Boolean.TRUE.equals(first)) {
                    return;
                }
            }
            String memberKey = "chat:member:" + conversationId + ":" + userId;
            boolean member = Boolean.TRUE.equals(redisTemplate.hasKey(memberKey));
            if (!member) {
                member = conversationMemberRepository.existsByConversationIdAndUserIdAndStatus(conversationId, userId, MemberStatus.ACTIVE);
                if (member) {
                    redisTemplate.opsForValue().set(memberKey, "1", Duration.ofMinutes(2));
                }
            }
            if (!member) {
                return;
            }
        } catch (Exception e) {
            // Redis lỗi không được làm hỏng chat: bỏ qua giới hạn tần suất, vẫn kiểm tra thành viên bằng DB
            if (!conversationMemberRepository.existsByConversationIdAndUserIdAndStatus(conversationId, userId, MemberStatus.ACTIVE)) {
                return;
            }
        }

        Map<String, Object> event = new LinkedHashMap<>();
        event.put("userId", userId.toString());
        event.put("typing", typing);
        messagingTemplate.convertAndSend("/topic/conversations/" + conversationId + "/typing", (Object) event);
    }
}
