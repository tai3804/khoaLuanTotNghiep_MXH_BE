package iuh.fit.callservice.application.service;

import java.util.List;

/**
 * Nhà cung cấp TURN dạng dịch vụ (Cloudflare Realtime TURN...): call-service xin tài khoản TURN tạm thời qua API của họ
 * thay vì tự chạy coturn. Không cần mở cổng nào trên máy chủ của mình, nên dùng được khi backend nằm sau Cloudflare Tunnel.
 */
public interface ManagedTurnProvider {

    /** Đã đủ cấu hình (khóa + token) để gọi API của nhà cung cấp chưa. */
    boolean isConfigured();

    /**
     * Xin bộ máy chủ ICE mới có hiệu lực {@code ttlSeconds} giây.
     *
     * @throws RuntimeException khi nhà cung cấp lỗi, từ chối hoặc không phản hồi kịp
     */
    List<IceServerService.IceServer> fetch(long ttlSeconds);
}
