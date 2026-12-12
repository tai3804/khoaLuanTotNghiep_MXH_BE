package iuh.fit.callservice.application.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * Cấp cấu hình ICE (STUN + TURN) cho WebRTC của cuộc gọi và phát trực tiếp.
 *
 * Nguồn TURN, theo thứ tự ưu tiên (nguồn nào chưa cấu hình hoặc đang lỗi thì chuyển xuống nguồn kế tiếp):
 * <ol>
 *   <li><b>Dịch vụ TURN</b> ({@link ManagedTurnProvider}, hiện là Cloudflare Realtime TURN): xin tài khoản tạm qua API, dùng
 *       chung cho mọi người dùng và lưu đệm trong bộ nhớ cho tới gần hết hạn. Không cần mở cổng nào, hợp với backend sau tunnel.</li>
 *   <li><b>Tài khoản tĩnh</b> ({@code TURN_USERNAME} + {@code TURN_CREDENTIAL} + {@code TURN_URLS}): dán thẳng thông tin của
 *       nhà cung cấp bất kỳ (Metered, Xirsys...).</li>
 *   <li><b>coturn tự chạy</b> theo "TURN REST API" ({@code use-auth-secret}): call-service và coturn dùng chung một khóa bí mật;
 *       mỗi người dùng nhận username = {@code <thời điểm hết hạn>:<userId>} và credential = Base64(HMAC-SHA1(khóa, username)).</li>
 * </ol>
 * Không có nguồn nào dùng được thì chỉ trả STUN (kết nối trực tiếp, không trung chuyển).
 */
@Service
public class IceServerService {

    private static final Logger log = LoggerFactory.getLogger(IceServerService.class);

    /** Sau khi xin credential thất bại, đợi chừng này rồi mới thử lại để không treo từng request vì API ngoài. */
    private static final Duration MANAGED_RETRY_BACKOFF = Duration.ofSeconds(30);
    private static final long MANAGED_MAX_REFRESH_MARGIN_SECONDS = 2 * 3600L;

    private final List<String> stunUrls;
    private final List<String> turnUrls;
    private final String turnSecret;
    private final long ttlSeconds;
    private final String staticUsername;
    private final String staticCredential;
    private final ManagedTurnProvider managed;
    private final long managedTtlSeconds;
    private final Clock clock;

    private volatile ManagedCache managedCache;
    private volatile Instant managedRetryAt = Instant.EPOCH;

    @Autowired
    public IceServerService(
            @Value("${webrtc.stun-urls:stun:stun.l.google.com:19302,stun:stun1.l.google.com:19302}") String stunUrls,
            @Value("${webrtc.turn.urls:}") String turnUrls,
            @Value("${webrtc.turn.secret:}") String turnSecret,
            @Value("${webrtc.turn.ttl-seconds:43200}") long ttlSeconds,
            @Value("${webrtc.turn.username:}") String staticUsername,
            @Value("${webrtc.turn.credential:}") String staticCredential,
            @Value("${webrtc.turn.managed-ttl-seconds:86400}") long managedTtlSeconds,
            ObjectProvider<ManagedTurnProvider> managed) {
        this(stunUrls, turnUrls, turnSecret, ttlSeconds, staticUsername, staticCredential,
                managed.getIfAvailable(), managedTtlSeconds, Clock.systemUTC());
    }

    IceServerService(String stunUrls, String turnUrls, String turnSecret, long ttlSeconds, Clock clock) {
        this(stunUrls, turnUrls, turnSecret, ttlSeconds, null, null, null, 0, clock);
    }

    IceServerService(String stunUrls, String turnUrls, String turnSecret, long ttlSeconds,
                     String staticUsername, String staticCredential,
                     ManagedTurnProvider managed, long managedTtlSeconds, Clock clock) {
        this.stunUrls = splitUrls(stunUrls);
        this.turnUrls = splitUrls(turnUrls);
        this.turnSecret = turnSecret == null ? "" : turnSecret.trim();
        this.ttlSeconds = ttlSeconds > 0 ? ttlSeconds : 43200;
        this.staticUsername = staticUsername == null ? "" : staticUsername.trim();
        this.staticCredential = staticCredential == null ? "" : staticCredential.trim();
        this.managed = managed;
        this.managedTtlSeconds = managedTtlSeconds > 0 ? managedTtlSeconds : 86400;
        this.clock = clock;
    }

    public IceConfig issue(UUID userId) {
        List<IceServer> servers = new ArrayList<>();
        if (!stunUrls.isEmpty()) {
            servers.add(new IceServer(stunUrls, null, null));
        }

        ManagedCache fromProvider = managedCredentials();
        if (fromProvider != null) {
            servers.addAll(fromProvider.servers());
            long remaining = Math.max(1, Duration.between(clock.instant(), fromProvider.expiresAt()).getSeconds());
            return new IceConfig(servers, remaining);
        }
        if (isStaticTurnEnabled()) {
            servers.add(new IceServer(turnUrls, staticUsername, staticCredential));
        } else if (isCoturnEnabled()) {
            long expiresAt = clock.instant().getEpochSecond() + ttlSeconds;
            String username = expiresAt + ":" + userId;
            servers.add(new IceServer(turnUrls, username, sign(username)));
        }
        return new IceConfig(servers, ttlSeconds);
    }

    public boolean isTurnEnabled() {
        return (managed != null && managed.isConfigured()) || isStaticTurnEnabled() || isCoturnEnabled();
    }

    private boolean isStaticTurnEnabled() {
        return !turnUrls.isEmpty() && !staticUsername.isEmpty() && !staticCredential.isEmpty();
    }

    private boolean isCoturnEnabled() {
        return !turnUrls.isEmpty() && !turnSecret.isEmpty();
    }

    /**
     * Credential của nhà cung cấp TURN, lấy từ bộ đệm; xin mới khi còn ít hơn "ngưỡng làm mới" (tối đa 2 giờ, hoặc 1/4 thời hạn).
     * Xin lỗi thì vẫn dùng bản cũ nếu chưa hết hạn; chưa có bản nào dùng được thì trả null để chuyển sang nguồn kế tiếp.
     */
    private ManagedCache managedCredentials() {
        if (managed == null || !managed.isConfigured()) return null;
        long marginSeconds = Math.min(MANAGED_MAX_REFRESH_MARGIN_SECONDS, managedTtlSeconds / 4);

        ManagedCache cached = managedCache;
        if (isFresh(cached, marginSeconds)) return cached;

        synchronized (this) {
            cached = managedCache;
            if (isFresh(cached, marginSeconds)) return cached;
            Instant now = clock.instant();
            if (now.isBefore(managedRetryAt)) return stillUsable(cached, now);
            try {
                List<IceServer> fetched = managed.fetch(managedTtlSeconds);
                managedCache = new ManagedCache(List.copyOf(fetched), now.plusSeconds(managedTtlSeconds));
                managedRetryAt = Instant.EPOCH;
                log.info("Đã lấy credential TURN từ nhà cung cấp, hiệu lực {} giây", managedTtlSeconds);
                return managedCache;
            } catch (RuntimeException e) {
                managedRetryAt = now.plus(MANAGED_RETRY_BACKOFF);
                log.warn("Không lấy được credential TURN từ nhà cung cấp ({}), thử lại sau {} giây",
                        e.getMessage(), MANAGED_RETRY_BACKOFF.toSeconds());
                return stillUsable(cached, now);
            }
        }
    }

    private boolean isFresh(ManagedCache cache, long marginSeconds) {
        return cache != null && clock.instant().isBefore(cache.expiresAt().minusSeconds(marginSeconds));
    }

    private static ManagedCache stillUsable(ManagedCache cache, Instant now) {
        return cache != null && now.isBefore(cache.expiresAt()) ? cache : null;
    }

    private String sign(String username) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(turnSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            return Base64.getEncoder().encodeToString(mac.doFinal(username.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Không tạo được chữ ký TURN", e);
        }
    }

    private static List<String> splitUrls(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    private record ManagedCache(List<IceServer> servers, Instant expiresAt) {}

    /** Một máy chủ ICE theo định dạng RTCIceServer của trình duyệt. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record IceServer(List<String> urls, String username, String credential) {}

    /** Danh sách máy chủ ICE và thời gian hiệu lực (giây) của tài khoản TURN. */
    public record IceConfig(List<IceServer> iceServers, long ttlSeconds) {}
}
