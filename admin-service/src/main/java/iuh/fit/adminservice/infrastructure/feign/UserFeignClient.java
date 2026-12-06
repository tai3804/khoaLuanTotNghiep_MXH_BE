package iuh.fit.adminservice.infrastructure.feign;

import iuh.fit.adminservice.application.dto.response.UserResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;

import java.util.List;

@FeignClient(name = "user-service", url = "${USER_SERVICE_URL:}")
public interface UserFeignClient {
    
    @GetMapping("/api/v1/users/admin/all")
    List<UserResponse> getAllUsers();

    @GetMapping("/api/v1/users/admin/count")
    Long countUsers();

    @PutMapping("/api/v1/users/admin/{userId}/ban")
    void banUser(@PathVariable("userId") String userId);
    
    @PutMapping("/api/v1/users/admin/{userId}/unban")
    void unbanUser(@PathVariable("userId") String userId);

    @GetMapping("/api/v1/groups/admin/all")
    List<Object> getAllGroups();

    @GetMapping("/api/v1/groups/admin/{groupId}/members")
    List<Object> getGroupMembers(@PathVariable("groupId") String groupId);

    /** Tên và ảnh đại diện theo danh sách mã người dùng (phân tách bằng dấu phẩy). */
    @GetMapping("/api/v1/users/admin/lookup")
    List<java.util.Map<String, Object>> lookupUsers(@org.springframework.web.bind.annotation.RequestParam("ids") String ids);

    @DeleteMapping("/api/v1/groups/admin/{groupId}")
    void deleteGroup(@PathVariable("groupId") String groupId);
}

