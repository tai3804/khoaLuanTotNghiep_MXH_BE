package iuh.fit.userservice.presentation.controller.admin.v1;

import iuh.fit.commonframework.application.exception.BusinessException;
import iuh.fit.userservice.application.exception.UserServiceErrorCode;
import iuh.fit.userservice.domain.entities.Group;
import iuh.fit.userservice.domain.entities.GroupMember;
import iuh.fit.userservice.domain.entities.UserProfile;
import iuh.fit.userservice.domain.enums.GroupMemberStatus;
import iuh.fit.userservice.domain.repository.GroupMemberRepository;
import iuh.fit.userservice.domain.repository.GroupRepository;
import iuh.fit.userservice.domain.repository.UserProfileRepository;
import iuh.fit.userservice.infrastructure.kafka.producers.GroupEventPublisher;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@RestController
@RequestMapping("/api/v1/groups/admin")
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
@PreAuthorize("hasRole('ADMIN')")
public class AdminGroupController {

    GroupRepository groupRepository;
    GroupMemberRepository groupMemberRepository;
    UserProfileRepository userProfileRepository;
    GroupEventPublisher groupEventPublisher;

    /**
     * Danh sách nhóm kèm thông tin trưởng nhóm (người tạo nhóm). Trước đây trả nguyên thực thể chỉ có {@code creatorId}
     * nên trang quản trị không có tên để hiển thị và luôn rơi về nhãn mặc định "Trưởng nhóm".
     */
    @GetMapping("/all")
    public ResponseEntity<List<Map<String, Object>>> getAllGroups() {
        List<Group> groups = groupRepository.findAll();
        Map<UUID, UserProfile> owners = profilesByUserId(groups.stream().map(Group::getCreatorId).distinct().toList());
        List<Map<String, Object>> out = new ArrayList<>(groups.size());
        for (Group g : groups) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", g.getId());
            m.put("name", g.getName());
            m.put("description", g.getDescription());
            m.put("coverUrl", g.getCoverUrl());
            m.put("privacy", g.getPrivacy());
            m.put("membersCount", g.getMemberCount());
            m.put("createdAt", g.getCreatedAt());
            m.put("owner", personOf(g.getCreatorId(), owners.get(g.getCreatorId())));
            out.add(m);
        }
        return ResponseEntity.ok(out);
    }

    /** Thành viên của nhóm (đã tham gia, đang chờ duyệt hoặc bị cấm), quản trị viên trước rồi theo thời điểm tham gia. */
    @GetMapping("/{groupId}/members")
    public ResponseEntity<List<Map<String, Object>>> getMembers(@PathVariable UUID groupId) {
        groupRepository.findById(groupId).orElseThrow(() -> new BusinessException(UserServiceErrorCode.GROUP_NOT_FOUND));
        List<GroupMember> members = groupMemberRepository.findAllByGroupId(groupId).stream()
                .filter(m -> m.getStatus() == GroupMemberStatus.APPROVED || m.getStatus() == GroupMemberStatus.PENDING
                        || m.getStatus() == GroupMemberStatus.BANNED)
                .sorted(Comparator.comparingInt((GroupMember m) -> m.getRole() == null ? 9 : m.getRole().ordinal())
                        .thenComparing(GroupMember::getJoinedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        Map<UUID, UserProfile> profiles = profilesByUserId(members.stream().map(GroupMember::getUserId).distinct().toList());
        List<Map<String, Object>> out = new ArrayList<>(members.size());
        for (GroupMember m : members) {
            Map<String, Object> row = personOf(m.getUserId(), profiles.get(m.getUserId()));
            row.put("role", m.getRole());
            row.put("status", m.getStatus());
            row.put("joinedAt", m.getJoinedAt());
            out.add(row);
        }
        return ResponseEntity.ok(out);
    }

    private Map<UUID, UserProfile> profilesByUserId(List<UUID> ids) {
        if (ids.isEmpty()) return Map.of();
        Map<UUID, UserProfile> byId = new HashMap<>();
        for (UserProfile p : userProfileRepository.findByUserIdIn(ids)) byId.put(p.getUserId(), p);
        return byId;
    }

    private static Map<String, Object> personOf(UUID userId, UserProfile p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", userId);
        m.put("fullName", fullName(p));
        m.put("avatarUrl", p == null ? null : p.getAvatarUrl());
        return m;
    }

    private static String fullName(UserProfile p) {
        if (p == null) return "Người dùng đã xóa";
        String name = java.util.stream.Stream.of(p.getLastName(), p.getMiddleName(), p.getFirstName())
                .filter(s -> s != null && !s.isBlank()).map(String::trim).collect(Collectors.joining(" "));
        return name.isEmpty() ? "Người dùng" : name;
    }

    @DeleteMapping("/{groupId}")
    public ResponseEntity<Void> deleteGroup(@PathVariable UUID groupId) {
        log.info("Admin requested delete for group: {}", groupId);
        Group group = groupRepository.findById(groupId)
                .orElseThrow(() -> new BusinessException(UserServiceErrorCode.GROUP_NOT_FOUND));

        group.setDeleted(true);
        groupRepository.save(group);
        groupEventPublisher.publishGroupDeleted(groupId);
        return ResponseEntity.noContent().build();
    }
}
