package iuh.fit.adminservice.infrastructure.feign;

import iuh.fit.adminservice.application.dto.response.PostPagedResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "post-service", url = "${POST_SERVICE_URL:}")
public interface PostFeignClient {

    /**
     * Dùng public endpoint để lấy tổng số bài viết qua totalElements.
     * Endpoint /admin/count chưa được deploy vào JAR hiện tại.
     */
    @GetMapping("/api/v1/posts")
    PostPagedResponse getPosts(@RequestParam(value = "page", defaultValue = "1") int page,
                               @RequestParam(value = "size", defaultValue = "1") int size);

    @GetMapping("/api/v1/posts/{postId}")
    Object getPostById(@PathVariable("postId") String postId);

    /** Số bài, bình luận, lượt cảm xúc mới theo ngày (post-service đếm bằng GROUP BY); cần token ADMIN/MODERATOR được chuyển tiếp. */
    @GetMapping("/api/v1/posts/admin/daily-activity")
    java.util.List<java.util.Map<String, Object>> getDailyActivity(@RequestParam("days") int days);

    /** Số bài chưa xoá theo từng nhóm: {groupId: số bài}. */
    @GetMapping("/api/v1/posts/admin/group-counts")
    java.util.Map<String, Long> getGroupPostCounts();

    /** Bài viết của một nhóm, mới nhất trước: {items, total, page, size}. */
    @GetMapping("/api/v1/posts/admin/group/{groupId}")
    java.util.Map<String, Object> getGroupPosts(@PathVariable("groupId") String groupId,
                                                @RequestParam("page") int page,
                                                @RequestParam("size") int size);

    @DeleteMapping("/api/v1/posts/admin/{postId}")
    void deletePost(@PathVariable("postId") String postId);
}
