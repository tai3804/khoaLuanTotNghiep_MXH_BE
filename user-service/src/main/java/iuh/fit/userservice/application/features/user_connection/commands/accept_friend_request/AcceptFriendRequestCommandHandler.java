package iuh.fit.userservice.application.features.user_connection.commands.accept_friend_request;

import iuh.fit.commonframework.application.exception.BusinessException;
import iuh.fit.userservice.application.exception.UserServiceErrorCode;
import iuh.fit.userservice.application.mapper.UserConnectionApplicationMapper;
import iuh.fit.userservice.application.service.UserCounterSyncService;
import iuh.fit.userservice.domain.entities.UserConnection;
import iuh.fit.userservice.domain.entities.UserProfile;
import iuh.fit.userservice.domain.enums.ConnectionStatus;
import iuh.fit.userservice.domain.enums.ConnectionType;
import iuh.fit.userservice.domain.repository.UserConnectionRepository;
import iuh.fit.userservice.domain.repository.UserProfileRepository;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class AcceptFriendRequestCommandHandler {

    UserConnectionRepository userConnectionRepository;
    UserProfileRepository userProfileRepository;
    UserConnectionApplicationMapper userConnectionApplicationMapper;
    UserCounterSyncService userCounterSyncService;
    KafkaTemplate<String, Object> kafkaTemplate;

    @Transactional
    public void handle(AcceptFriendRequestCommand command) {
        if (command == null || command.getUserId() == null || command.getRequesterId() == null) {
            throw new BusinessException(UserServiceErrorCode.INVALID_REQUEST);
        }

        UUID rawUserId = command.getUserId();
        UUID rawRequesterId = command.getRequesterId();

        // 1. Resolve real userId (Account ID) for current user
        UUID resolvedUserId = resolveUserId(rawUserId);

        // 2. Resolve real requesterId (could be connectionId, profileId, or userId)
        UUID resolvedRequesterId = resolveUserId(rawRequesterId);

        // 3. Try to locate existing friend connection
        UserConnection friendConn = null;

        // 3a. Direct check if rawRequesterId is a UserConnection primary key
        Optional<UserConnection> connById = userConnectionRepository.findById(rawRequesterId);
        if (connById.isPresent()) {
            friendConn = connById.get();
        }

        // 3b. Search between resolvedUserId and resolvedRequesterId
        if (friendConn == null) {
            friendConn = userConnectionRepository.findFirstByRequesterIdAndTargetIdAndTypeOrderByCreatedAtDesc(
                    resolvedRequesterId, resolvedUserId, ConnectionType.FRIEND
            ).or(() -> userConnectionRepository.findConnectionBetween(resolvedRequesterId, resolvedUserId, ConnectionType.FRIEND))
             .or(() -> userConnectionRepository.findFirstByRequesterIdAndTargetIdAndTypeOrderByCreatedAtDesc(
                    resolvedUserId, resolvedRequesterId, ConnectionType.FRIEND
             )).orElse(null);
        }

        // 3c. Fallback search with raw IDs in case they were stored un-normalized
        if (friendConn == null) {
            friendConn = userConnectionRepository.findFirstByRequesterIdAndTargetIdAndTypeOrderByCreatedAtDesc(
                    rawRequesterId, rawUserId, ConnectionType.FRIEND
            ).or(() -> userConnectionRepository.findConnectionBetween(rawRequesterId, rawUserId, ConnectionType.FRIEND))
             .or(() -> userConnectionRepository.findFirstByRequesterIdAndTargetIdAndTypeOrderByCreatedAtDesc(
                    rawUserId, rawRequesterId, ConnectionType.FRIEND
             )).orElse(null);
        }

        UUID finalRequesterId = resolvedRequesterId;

        // 4. Chỉ NGƯỜI NHẬN của một lời mời kết bạn đang chờ mới được chấp nhận. Trước đây: (a) không có lời mời nào thì vẫn tạo
        // ngay kết nối ACCEPTED (người lạ tự thành bạn của bất kỳ ai rồi đọc được bài "chỉ bạn bè", kể cả với mã người dùng
        // không tồn tại); (b) chính người GỬI lời mời cũng tự chấp nhận được; (c) tra theo khoá chính có thể trúng kết nối của người khác.
        if (friendConn == null || friendConn.getType() != ConnectionType.FRIEND) {
            throw new BusinessException(UserServiceErrorCode.CONNECTION_NOT_FOUND);
        }
        boolean isTarget = friendConn.getTargetId().equals(resolvedUserId) || friendConn.getTargetId().equals(rawUserId);
        boolean isRequester = friendConn.getRequesterId().equals(resolvedUserId) || friendConn.getRequesterId().equals(rawUserId);
        if (!isTarget && !isRequester) {
            throw new BusinessException(UserServiceErrorCode.FORBIDDEN);
        }

        finalRequesterId = isTarget ? friendConn.getRequesterId() : friendConn.getTargetId();

        if (friendConn.getStatus() == ConnectionStatus.ACCEPTED) {
            log.info("Friend connection between {} and {} is already ACCEPTED.", finalRequesterId, resolvedUserId);
        } else if (friendConn.getStatus() == ConnectionStatus.PENDING && isTarget) {
            friendConn.setStatus(ConnectionStatus.ACCEPTED);
            userConnectionRepository.save(friendConn);
        } else {
            // Người gửi tự chấp nhận lời mời của mình, hoặc lời mời đã bị từ chối/chặn
            throw new BusinessException(isTarget ? UserServiceErrorCode.INVALID_REQUEST : UserServiceErrorCode.FORBIDDEN);
        }

        finalRequesterId = resolveUserId(finalRequesterId);

        // 5. Ensure mutual follow
        ensureFollow(resolvedUserId, finalRequesterId);
        ensureFollow(finalRequesterId, resolvedUserId);

        // 6. Synchronize accurate counters for both users
        userCounterSyncService.syncCounters(resolvedUserId);
        userCounterSyncService.syncCounters(finalRequesterId);

        // 7. Publish ACCEPT_FRIEND notification event to Kafka (UC-NO01)
        try {
            String acceptorName = "Người dùng";
            String acceptorAvatar = null;
            Optional<UserProfile> acceptorProfile = userProfileRepository.findByUserId(resolvedUserId);
            if (acceptorProfile.isEmpty()) {
                acceptorProfile = userProfileRepository.findById(resolvedUserId);
            }
            if (acceptorProfile.isPresent()) {
                UserProfile p = acceptorProfile.get();
                acceptorName = ((p.getLastName() != null ? p.getLastName() : "") + " " + (p.getFirstName() != null ? p.getFirstName() : "")).trim();
                if (acceptorName.isBlank()) acceptorName = "Một người dùng";
                acceptorAvatar = p.getAvatarUrl();
            }

            Map<String, Object> notifEvent = new HashMap<>();
            notifEvent.put("recipientId", finalRequesterId.toString());
            notifEvent.put("actorId", resolvedUserId.toString());
            notifEvent.put("type", "ACCEPT_FRIEND");
            notifEvent.put("title", "Chấp nhận kết bạn");
            notifEvent.put("content", acceptorName + " đã chấp nhận lời mời kết bạn của bạn.");
            notifEvent.put("targetId", resolvedUserId.toString());
            notifEvent.put("targetUrl", "/profile/" + resolvedUserId);
            notifEvent.put("avatarUrl", acceptorAvatar);

            kafkaTemplate.send("notification.in-app.send", notifEvent);
            log.info("Published ACCEPT_FRIEND notification event to Kafka for requester: {}", finalRequesterId);
        } catch (Exception e) {
            log.warn("Failed to publish ACCEPT_FRIEND notification event: {}", e.getMessage());
        }
    }

    private UUID resolveUserId(UUID id) {
        if (id == null) return null;
        Optional<UserProfile> p = userProfileRepository.findByUserId(id);
        if (p.isPresent()) return p.get().getUserId();
        p = userProfileRepository.findById(id);
        if (p.isPresent()) return p.get().getUserId();
        return id;
    }

    private void ensureFollow(UUID followerId, UUID targetId) {
        userConnectionRepository.findFirstByRequesterIdAndTargetIdAndTypeOrderByCreatedAtDesc(followerId, targetId, ConnectionType.FOLLOW)
                .ifPresentOrElse(
                        follow -> {
                            follow.setStatus(ConnectionStatus.ACCEPTED);
                            userConnectionRepository.save(follow);
                        },
                        () -> userConnectionRepository.save(userConnectionApplicationMapper.toEntity(
                                followerId, targetId, ConnectionType.FOLLOW, ConnectionStatus.ACCEPTED
                        ))
                );
    }
}
