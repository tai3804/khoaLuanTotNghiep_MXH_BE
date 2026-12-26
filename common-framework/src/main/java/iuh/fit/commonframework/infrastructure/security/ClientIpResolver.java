package iuh.fit.commonframework.infrastructure.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * IP thật của người dùng cuối, dùng để truy vết (thiết bị đăng nhập, nhật ký quản trị...).
 *
 * <p>API Gateway là nơi duy nhất xác định IP thật (từ Cloudflare / proxy tin cậy) rồi gắn vào header
 * {@value #HEADER}; gateway luôn ghi đè header này nên client không tự giả được. Các service chỉ đọc lại header đó,
 * không tự tin vào X-Forwarded-For (phần tử đầu do client tự gửi). Không có header (gọi trực tiếp, chạy thử) thì dùng
 * địa chỉ kết nối.
 */
public final class ClientIpResolver {

    public static final String HEADER = "X-Client-IP";

    private ClientIpResolver() {
    }

    public static String resolve(HttpServletRequest request) {
        if (request == null) return null;
        String forwarded = request.getHeader(HEADER);
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.trim();
        }
        return request.getRemoteAddr();
    }

    /** IP của request đang xử lý trên luồng hiện tại (null nếu không nằm trong request, vd. tác vụ nền). */
    public static String current() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servlet) {
            return resolve(servlet.getRequest());
        }
        return null;
    }
}
