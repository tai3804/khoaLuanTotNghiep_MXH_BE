package iuh.fit.apigateway.filter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.regex.Pattern;

/**
 * Xác định IP thật của người dùng và gắn vào header {@code X-Client-IP} cho mọi service phía sau (truy vết đăng nhập,
 * nhật ký quản trị...). Client có gửi sẵn header này cũng bị ghi đè.
 *
 * <p>Đường đi thật: người dùng -> Cloudflare -> cloudflared (cùng máy) -> gateway. Gateway chỉ thấy kết nối từ máy nội bộ
 * (127.0.0.1 / mạng Docker) nên không dùng địa chỉ kết nối làm IP người dùng. Chỉ khi kết nối đến từ proxy nội bộ mới
 * tin các header proxy gửi kèm, theo thứ tự: {@code CF-Connecting-IP} (Cloudflare tự đặt, client không giả được),
 * phần tử X-Forwarded-For do proxy tin cậy thêm, rồi {@code X-Real-IP}. Kết nối từ địa chỉ công cộng thì bỏ qua mọi header.
 */
@Component
public class ClientIpFilter implements GlobalFilter, Ordered {

    public static final String CLIENT_IP_HEADER = "X-Client-IP";
    public static final String CLIENT_COUNTRY_HEADER = "X-Client-Country";

    /** Số proxy tin cậy nối thêm vào X-Forwarded-For trước gateway (Cloudflare nối IP người dùng vào cuối). */
    @Value("${rate-limit.trusted-proxy-hops:1}")
    private int trustedProxyHops = 1;

    private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    private static final Pattern IPV6 = Pattern.compile("^[0-9a-fA-F:.]{2,45}$");

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 2;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String ip = resolve(exchange.getRequest());
        String country = resolveCountry(exchange.getRequest());
        ServerHttpRequest mutated = exchange.getRequest().mutate()
                .headers(headers -> {
                    headers.remove(CLIENT_IP_HEADER);
                    headers.remove(CLIENT_COUNTRY_HEADER);
                    if (ip != null) headers.set(CLIENT_IP_HEADER, ip);
                    if (country != null) headers.set(CLIENT_COUNTRY_HEADER, country);
                })
                .build();
        return chain.filter(exchange.mutate().request(mutated).build());
    }

    /** Mã quốc gia do Cloudflare đặt (CF-IPCountry); chỉ tin khi kết nối đến từ proxy nội bộ. */
    String resolveCountry(ServerHttpRequest request) {
        InetSocketAddress remote = request.getRemoteAddress();
        InetAddress peer = remote != null ? remote.getAddress() : null;
        if (peer == null || !(peer.isLoopbackAddress() || peer.isSiteLocalAddress() || peer.isLinkLocalAddress())) return null;
        String value = request.getHeaders().getFirst("CF-IPCountry");
        return value != null && value.trim().matches("^[A-Za-z0-9]{2}$") ? value.trim().toUpperCase() : null;
    }

    String resolve(ServerHttpRequest request) {
        InetSocketAddress remote = request.getRemoteAddress();
        InetAddress peer = remote != null ? remote.getAddress() : null;
        String peerIp = peer != null ? peer.getHostAddress() : null;

        if (peer == null || !(peer.isLoopbackAddress() || peer.isSiteLocalAddress() || peer.isLinkLocalAddress())) {
            return peerIp; // kết nối thẳng từ ngoài: không tin header nào
        }

        String cf = clean(request.getHeaders().getFirst("CF-Connecting-IP"));
        if (cf != null) return cf;

        String xff = request.getHeaders().getFirst("X-Forwarded-For");
        if (xff != null && !xff.isBlank() && trustedProxyHops > 0) {
            String[] parts = xff.split(",");
            String fromProxy = clean(parts[Math.max(0, parts.length - trustedProxyHops)]);
            if (fromProxy != null) return fromProxy;
        }

        String real = clean(request.getHeaders().getFirst("X-Real-IP"));
        return real != null ? real : peerIp;
    }

    /** Chỉ nhận chuỗi đúng dạng địa chỉ IP (không phân giải tên miền, không cho ký tự lạ lọt vào header). */
    private static String clean(String value) {
        if (value == null) return null;
        String v = value.trim();
        if (v.isEmpty()) return null;
        return (IPV4.matcher(v).matches() || (v.contains(":") && IPV6.matcher(v).matches())) ? v : null;
    }
}
