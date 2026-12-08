package iuh.fit.adminservice.presentation.controller;

import iuh.fit.adminservice.application.service.AuditLogService;
import iuh.fit.adminservice.infrastructure.feign.PostFeignClient;
import iuh.fit.adminservice.infrastructure.feign.UserFeignClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@RestController
@RequestMapping("/api/v1/admin/groups")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AdminGroupController {

    private final UserFeignClient userFeignClient;
    private final PostFeignClient postFeignClient;
    private final AuditLogService auditLogService;

    /** Nhóm (từ user-service, đã kèm trưởng nhóm) cộng số bài của từng nhóm (từ post-service). */
    @SuppressWarnings("unchecked")
    @GetMapping
    public ResponseEntity<List<Object>> getAllGroups() {
        try {
            List<Object> groups = userFeignClient.getAllGroups();
            Map<String, Long> counts = Map.of();
            try {
                counts = postFeignClient.getGroupPostCounts();
            } catch (Exception e) {
                log.warn("Could not load group post counts: {}", e.getMessage());
            }
            List<Object> out = new ArrayList<>(groups.size());
            for (Object g : groups) {
                if (g instanceof Map<?, ?> raw) {
                    Map<String, Object> m = new LinkedHashMap<>((Map<String, Object>) raw);
                    m.put("postsCount", counts.getOrDefault(String.valueOf(m.get("id")), 0L));
                    out.add(m);
                } else {
                    out.add(g);
                }
            }
            return ResponseEntity.ok(out);
        } catch (Exception e) {
            return ResponseEntity.ok(List.of());
        }
    }

    @GetMapping("/{groupId}/members")
    public ResponseEntity<List<Object>> getMembers(@PathVariable String groupId) {
        return ResponseEntity.ok(userFeignClient.getGroupMembers(groupId));
    }

    /** Bài viết của nhóm kèm tên và ảnh tác giả. */
    @SuppressWarnings("unchecked")
    @GetMapping("/{groupId}/posts")
    public ResponseEntity<Map<String, Object>> getPosts(@PathVariable String groupId,
                                                         @RequestParam(value = "page", defaultValue = "0") int page,
                                                         @RequestParam(value = "size", defaultValue = "20") int size) {
        Map<String, Object> result = new LinkedHashMap<>(postFeignClient.getGroupPosts(groupId, page, size));
        Object itemsObj = result.get("items");
        if (itemsObj instanceof List<?> items && !items.isEmpty()) {
            String ids = items.stream()
                    .map(i -> ((Map<String, Object>) i).get("authorId"))
                    .filter(java.util.Objects::nonNull).map(String::valueOf).distinct().collect(Collectors.joining(","));
            Map<String, Map<String, Object>> authors = new HashMap<>();
            try {
                for (Map<String, Object> u : userFeignClient.lookupUsers(ids)) authors.put(String.valueOf(u.get("id")), u);
            } catch (Exception e) {
                log.warn("Could not resolve group post authors: {}", e.getMessage());
            }
            List<Object> enriched = new ArrayList<>(items.size());
            for (Object i : items) {
                Map<String, Object> post = new LinkedHashMap<>((Map<String, Object>) i);
                Map<String, Object> a = authors.get(String.valueOf(post.get("authorId")));
                Map<String, Object> author = new LinkedHashMap<>();
                author.put("id", post.get("authorId"));
                author.put("fullName", a == null ? "Người dùng đã xóa" : a.get("fullName"));
                author.put("avatarUrl", a == null ? null : a.get("avatarUrl"));
                post.put("author", author);
                enriched.add(post);
            }
            result.put("items", enriched);
        }
        return ResponseEntity.ok(result);
    }

    @DeleteMapping("/{groupId}")
    public ResponseEntity<Void> deleteGroup(@PathVariable String groupId) {
        userFeignClient.deleteGroup(groupId);
        auditLogService.log("DELETE_GROUP", "GROUP", groupId, "Giải tán hội nhóm vi phạm");
        return ResponseEntity.ok().build();
    }
}
