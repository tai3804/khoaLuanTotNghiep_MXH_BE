package iuh.fit.callservice.application.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Cấp cấu hình ICE (STUN/TURN) cho WebRTC theo chuẩn TURN REST API của coturn")
class IceServerServiceTest {

    private static final Clock FIXED = Clock.fixed(Instant.parse("2026-11-27T10:00:00Z"), ZoneOffset.UTC);
    private static final UUID USER = UUID.fromString("11111111-2222-3333-4444-555555555555");

    private static String hmacSha1Base64(String secret, String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
        return Base64.getEncoder().encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    @DisplayName("Có khóa bí mật: cấp tài khoản TURN tạm thời username = hạn_dùng:userId, credential = HMAC-SHA1")
    void issuesTimeLimitedTurnCredentials() throws Exception {
        IceServerService service = new IceServerService(
                "stun:stun.l.google.com:19302",
                "turn:turn.example.com:3478?transport=udp, turn:turn.example.com:3478?transport=tcp",
                "bi-mat-dung-chung", 3600, FIXED);

        IceServerService.IceConfig config = service.issue(USER);

        assertEquals(3600, config.ttlSeconds());
        assertEquals(2, config.iceServers().size());
        assertEquals(List.of("stun:stun.l.google.com:19302"), config.iceServers().get(0).urls());
        assertNull(config.iceServers().get(0).username());

        IceServerService.IceServer turn = config.iceServers().get(1);
        assertEquals(List.of("turn:turn.example.com:3478?transport=udp", "turn:turn.example.com:3478?transport=tcp"), turn.urls());
        long expiry = Instant.parse("2026-11-27T10:00:00Z").getEpochSecond() + 3600;
        assertEquals(expiry + ":" + USER, turn.username());
        assertEquals(hmacSha1Base64("bi-mat-dung-chung", turn.username()), turn.credential());
    }

    @Test
    @DisplayName("Chưa cấu hình TURN (thiếu khóa hoặc địa chỉ): chỉ trả STUN, không cấp tài khoản")
    void onlyStunWhenTurnNotConfigured() {
        IceServerService noSecret = new IceServerService("stun:a:3478", "turn:t:3478", "", 3600, FIXED);
        IceServerService noUrls = new IceServerService("stun:a:3478", "", "bi-mat", 3600, FIXED);

        for (IceServerService service : List.of(noSecret, noUrls)) {
            IceServerService.IceConfig config = service.issue(USER);
            assertEquals(1, config.iceServers().size());
            assertTrue(config.iceServers().get(0).urls().get(0).startsWith("stun:"));
        }
    }

    // ---- nhà cung cấp TURN dạng dịch vụ (Cloudflare) -------------------------------------------------------------------

    /** Nhà cung cấp giả: đếm số lần gọi, có thể bật/tắt lỗi, mỗi lần trả credential khác nhau. */
    private static final class FakeProvider implements ManagedTurnProvider {
        boolean configured = true;
        boolean failing = false;
        int calls = 0;

        @Override public boolean isConfigured() { return configured; }

        @Override public List<IceServerService.IceServer> fetch(long ttlSeconds) {
            calls++;
            if (failing) throw new IllegalStateException("Cloudflare TURN trả HTTP 500");
            return List.of(new IceServerService.IceServer(
                    List.of("turn:turn.cloudflare.com:3478?transport=udp", "turns:turn.cloudflare.com:443?transport=tcp"),
                    "user-" + calls, "pass-" + calls));
        }
    }

    /** Đồng hồ có thể tua để thử hết hạn / làm mới. */
    private static final class MutableClock extends Clock {
        private Instant now;
        MutableClock(Instant start) { this.now = start; }
        void advance(long seconds) { now = now.plusSeconds(seconds); }
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private static IceServerService withProvider(ManagedTurnProvider provider, Clock clock, long managedTtl) {
        return new IceServerService("stun:stun.l.google.com:19302", "", "", 3600, null, null, provider, managedTtl, clock);
    }

    @Test
    @DisplayName("Có nhà cung cấp TURN: trả STUN + TURN của họ, ttl = thời hạn còn lại của credential")
    void issuesProviderCredentials() {
        FakeProvider provider = new FakeProvider();
        IceServerService service = withProvider(provider, FIXED, 86400);

        IceServerService.IceConfig config = service.issue(USER);

        assertEquals(2, config.iceServers().size());
        assertEquals(List.of("stun:stun.l.google.com:19302"), config.iceServers().get(0).urls());
        IceServerService.IceServer turn = config.iceServers().get(1);
        assertEquals("user-1", turn.username());
        assertEquals("pass-1", turn.credential());
        assertEquals(86400, config.ttlSeconds());
        assertTrue(service.isTurnEnabled());
    }

    @Test
    @DisplayName("Credential được dùng chung và lưu đệm: nhiều người dùng, một lần gọi API; gần hết hạn thì xin mới")
    void cachesAndRefreshesBeforeExpiry() {
        FakeProvider provider = new FakeProvider();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-12T00:00:00Z"));
        IceServerService service = withProvider(provider, clock, 86400);

        service.issue(USER);
        service.issue(UUID.randomUUID());
        clock.advance(86400 - 7200 - 60);                 // còn hơn 2 giờ: vẫn dùng bản cũ
        IceServerService.IceConfig stillCached = service.issue(UUID.randomUUID());
        assertEquals(1, provider.calls);
        assertEquals("user-1", stillCached.iceServers().get(1).username());

        clock.advance(120);                                // còn dưới 2 giờ: xin bản mới
        IceServerService.IceConfig refreshed = service.issue(USER);
        assertEquals(2, provider.calls);
        assertEquals("user-2", refreshed.iceServers().get(1).username());
        assertEquals(86400, refreshed.ttlSeconds());
    }

    @Test
    @DisplayName("Nhà cung cấp lỗi: chuyển sang coturn tự chạy nếu có, không thì chỉ STUN; không gọi lại dồn dập")
    void fallsBackWhenProviderFails() {
        FakeProvider provider = new FakeProvider();
        provider.failing = true;
        MutableClock clock = new MutableClock(Instant.parse("2026-12-12T00:00:00Z"));
        IceServerService onlyStun = withProvider(provider, clock, 86400);

        IceServerService.IceConfig first = onlyStun.issue(USER);
        onlyStun.issue(USER);
        onlyStun.issue(USER);
        assertEquals(1, first.iceServers().size());
        assertEquals(1, provider.calls, "trong thời gian chờ thử lại không được gọi API tiếp");

        clock.advance(31);                                 // hết thời gian chờ: thử lại
        onlyStun.issue(USER);
        assertEquals(2, provider.calls);

        IceServerService withCoturn = new IceServerService("stun:a:3478", "turn:t:3478", "bi-mat", 3600,
                null, null, provider, 86400, clock);
        IceServerService.IceConfig config = withCoturn.issue(USER);
        assertEquals(2, config.iceServers().size());
        assertNotNull(config.iceServers().get(1).credential());
        assertTrue(config.iceServers().get(1).username().endsWith(":" + USER));
    }

    @Test
    @DisplayName("Lỗi giữa chừng nhưng credential cũ chưa hết hạn: vẫn dùng bản cũ")
    void keepsServingStaleCredentialUntilExpiry() {
        FakeProvider provider = new FakeProvider();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-12T00:00:00Z"));
        IceServerService service = withProvider(provider, clock, 86400);
        service.issue(USER);

        provider.failing = true;
        clock.advance(86400 - 600);                        // đã qua ngưỡng làm mới, nhưng còn 10 phút hiệu lực
        IceServerService.IceConfig config = service.issue(USER);

        assertEquals(2, config.iceServers().size());
        assertEquals("user-1", config.iceServers().get(1).username());
        assertEquals(600, config.ttlSeconds());

        clock.advance(601);                                // hết hạn thật sự: bỏ, chỉ còn STUN
        clock.advance(31);
        assertEquals(1, service.issue(USER).iceServers().size());
    }

    @Test
    @DisplayName("Tài khoản TURN tĩnh (username + credential + urls): trả nguyên xi, không ký HMAC")
    void staticCredentials() {
        IceServerService service = new IceServerService("stun:a:3478", "turn:t:3478?transport=udp", "", 3600,
                "tai-khoan", "mat-khau", null, 0, FIXED);

        IceServerService.IceServer turn = service.issue(USER).iceServers().get(1);

        assertEquals(List.of("turn:t:3478?transport=udp"), turn.urls());
        assertEquals("tai-khoan", turn.username());
        assertEquals("mat-khau", turn.credential());
        assertTrue(service.isTurnEnabled());
    }

    @Test
    @DisplayName("Nhà cung cấp chưa đủ cấu hình (thiếu khóa/token): bị bỏ qua, không gọi API")
    void unconfiguredProviderIsIgnored() {
        FakeProvider provider = new FakeProvider();
        provider.configured = false;
        IceServerService service = withProvider(provider, FIXED, 86400);

        assertEquals(1, service.issue(USER).iceServers().size());
        assertEquals(0, provider.calls);
        assertFalse(service.isTurnEnabled());
    }
}
