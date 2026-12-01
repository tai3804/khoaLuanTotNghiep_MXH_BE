package iuh.fit.callservice.infrastructure.websocket;

import iuh.fit.callservice.domain.entities.CallSession;
import iuh.fit.callservice.infrastructure.persistence.repository.CallParticipantRepository;
import iuh.fit.callservice.infrastructure.persistence.repository.CallSessionRepository;
import iuh.fit.commonframework.infrastructure.cache.RedisCacheService;
import iuh.fit.commonframework.infrastructure.security.JwtUtil;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.stereotype.Component;

import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class WebSocketCallAuthInterceptor implements ChannelInterceptor {

    JwtDecoder jwtDecoder;
    JwtUtil jwtUtil;
    RedisCacheService redisCacheService;
    CallSessionRepository callSessionRepository;
    CallParticipantRepository callParticipantRepository;

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }

        StompCommand command = accessor.getCommand();

        if (StompCommand.CONNECT.equals(command)) {
            String authHeader = accessor.getFirstNativeHeader("Authorization");
            String token;

            if (authHeader != null && authHeader.startsWith("Bearer ")) {
                token = authHeader.substring(7);
            } else {
                token = accessor.getFirstNativeHeader("access_token");
            }

            if (token == null || token.isBlank()) {
                log.warn("WebSocket Call CONNECT attempted without token");
                throw new MessageDeliveryException("Unauthorized STOMP connection: token is required");
            }

            try {
                Jwt jwt = jwtDecoder.decode(token);
                validateJwt(jwt);

                String userId = jwt.getSubject();
                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(userId, jwt, Collections.emptyList());
                accessor.setUser(authentication);
                if (accessor.getSessionAttributes() != null) {
                    accessor.getSessionAttributes().put("userId", userId);
                    accessor.getSessionAttributes().put("jwt", jwt);
                }
                log.info("WebSocket Call connection authenticated for user: {}", userId);
            } catch (MessageDeliveryException e) {
                throw e;
            } catch (Exception e) {
                log.error("WebSocket Call JWT Authentication failed: {}", e.getMessage());
                throw new MessageDeliveryException("Unauthorized STOMP connection: invalid or expired token");
            }
            return message;
        }

        if (StompCommand.SEND.equals(command)) {
            Jwt jwt = resolveAndValidateSessionJwt(accessor);
            String destination = accessor.getDestination();
            if (destination == null || !destination.startsWith("/app/")) {
                log.warn("Blocked client Call STOMP SEND to restricted destination '{}' by user {}", destination, jwt.getSubject());
                throw new MessageDeliveryException("Forbidden STOMP SEND destination");
            }
            return message;
        }

        if (StompCommand.SUBSCRIBE.equals(command)) {
            Jwt jwt = resolveAndValidateSessionJwt(accessor);
            String currentUserId = jwt.getSubject();
            String destination = accessor.getDestination();
            if (destination == null || destination.isBlank()) {
                throw new MessageDeliveryException("Invalid subscription destination");
            }

            if (destination.startsWith("/user/")) {
                return message;
            }

            if (destination.startsWith("/topic/call-user.")) {
                String targetUserId = destination.substring("/topic/call-user.".length());
                if (currentUserId == null || !currentUserId.equalsIgnoreCase(targetUserId)) {
                    log.warn("User {} attempted to subscribe to call signals of user {}", currentUserId, targetUserId);
                    throw new MessageDeliveryException("Forbidden subscription: cannot subscribe to another user's call signals");
                }
                return message;
            }

            if (destination.startsWith("/topic/user/") && destination.endsWith("/call")) {
                String middle = destination.substring("/topic/user/".length(), destination.length() - "/call".length());
                if (currentUserId == null || !currentUserId.equalsIgnoreCase(middle)) {
                    throw new MessageDeliveryException("Forbidden subscription: cannot subscribe to another user's call signals");
                }
                return message;
            }

            if (destination.startsWith("/topic/call/")) {
                String rawSessionId = destination.substring("/topic/call/".length());
                int slashIdx = rawSessionId.indexOf('/');
                if (slashIdx >= 0) {
                    rawSessionId = rawSessionId.substring(0, slashIdx);
                }
                UUID callSessionId = parseUuidOrThrow(rawSessionId, "Invalid call session ID");
                UUID userUuid = parseUuidOrThrow(currentUserId, "Invalid user ID");

                CallSession session = callSessionRepository.findById(callSessionId)
                        .orElseThrow(() -> new MessageDeliveryException("Call session not found"));

                boolean isAllowed = userUuid.equals(session.getHostUserId())
                        || callParticipantRepository.findByCallSessionIdAndUserId(callSessionId, userUuid).isPresent();
                if (!isAllowed) {
                    log.warn("User {} attempted unauthorized subscription to call room {}", currentUserId, callSessionId);
                    throw new MessageDeliveryException("Forbidden subscription: not a participant in this call session");
                }
                return message;
            }

            if (destination.startsWith("/topic/live/")) {
                // Live stream room topic for authenticated viewers and broadcaster
                return message;
            }

            if (destination.equals("/topic/feed")) {
                // Sự kiện bài mới xuất bản: chỉ mã định danh; nội dung bảng tin vẫn tải qua REST (có kiểm tra quyền xem)
                return message;
            }

            if (destination.startsWith("/topic/posts/")) {
                // Sự kiện bình luận của bài viết (do máy chủ phát qua Redis): chỉ mã định danh + số đếm; nội dung phải tải
                // lại qua REST nên quyền xem bài vẫn được kiểm tra ở đó
                return message;
            }

            log.warn("Rejected subscription to unknown call broker destination '{}' by user {}", destination, currentUserId);
            throw new MessageDeliveryException("Forbidden subscription destination");
        }

        return message;
    }

    private Jwt resolveAndValidateSessionJwt(StompHeaderAccessor accessor) {
        Principal user = accessor.getUser();
        Jwt jwt = null;
        if (user instanceof AbstractAuthenticationToken authToken) {
            if (authToken.getCredentials() instanceof Jwt credJwt) {
                jwt = credJwt;
            } else if (authToken.getPrincipal() instanceof Jwt principalJwt) {
                jwt = principalJwt;
            }
        }
        if (jwt == null && accessor.getSessionAttributes() != null) {
            Object cached = accessor.getSessionAttributes().get("jwt");
            if (cached instanceof Jwt sessionJwt) {
                jwt = sessionJwt;
            }
        }
        if (jwt == null) {
            throw new MessageDeliveryException("Unauthorized STOMP frame: authentication required");
        }
        validateSessionJwt(jwt);
        return jwt;
    }

    /**
     * Khung SEND/SUBSCRIBE trên phiên STOMP đã xác thực lúc CONNECT. Hạn của access token chỉ ép ở CONNECT (bộ giải mã JWT);
     * phiên WebSocket sống lâu hơn token (15 phút) nên nếu khung nào cũng đòi token còn hạn thì sau 15 phút mọi lần gửi tín hiệu,
     * bình luận live hay đăng ký phòng mới đều bị từ chối. Phiên chỉ bị cắt khi token bị thu hồi hoặc quá cũ hơn 6 giờ sau hạn.
     */
    private void validateSessionJwt(Jwt jwt) {
        Instant expiresAt = jwt.getExpiresAt();
        if (expiresAt == null || expiresAt.plus(Duration.ofHours(6)).isBefore(Instant.now())) {
            throw new MessageDeliveryException("Unauthorized STOMP frame: session too old, reconnect with a fresh token");
        }
        if (jwtUtil.isTokenRevoked(jwt, redisCacheService)) {
            throw new MessageDeliveryException("Unauthorized STOMP frame: token has been revoked");
        }
    }

    private void validateJwt(Jwt jwt) {
        if (!jwtUtil.isTokenValid(jwt)) {
            throw new MessageDeliveryException("Unauthorized STOMP frame: token has expired");
        }
        if (jwtUtil.isTokenRevoked(jwt, redisCacheService)) {
            throw new MessageDeliveryException("Unauthorized STOMP frame: token has been revoked");
        }
    }

    private UUID parseUuidOrThrow(String raw, String errorMessage) {
        try {
            return UUID.fromString(raw);
        } catch (Exception e) {
            throw new MessageDeliveryException(errorMessage);
        }
    }
}
