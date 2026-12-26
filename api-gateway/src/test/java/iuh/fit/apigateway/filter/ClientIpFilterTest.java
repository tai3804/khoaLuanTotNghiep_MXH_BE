package iuh.fit.apigateway.filter;

import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;

import java.net.InetSocketAddress;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClientIpFilterTest {

    private final ClientIpFilter filter = new ClientIpFilter();

    private MockServerHttpRequest.BaseBuilder<?> from(String peer) {
        return MockServerHttpRequest.get("/api/v1/auth/login").remoteAddress(new InetSocketAddress(peer, 5000));
    }

    @Test
    void behindTunnelUsesCloudflareHeaderNotLocalPeer() {
        var request = from("127.0.0.1").header("CF-Connecting-IP", "203.0.113.7").build();
        assertEquals("203.0.113.7", filter.resolve(request));
    }

    @Test
    void withoutCloudflareHeaderUsesLastProxyEntryOfForwardedFor() {
        // phần tử đầu do client tự gửi (giả), phần tử cuối do proxy tin cậy thêm
        var request = from("172.18.0.1").header("X-Forwarded-For", "1.1.1.1, 198.51.100.4").build();
        assertEquals("198.51.100.4", filter.resolve(request));
    }

    @Test
    void directPublicConnectionIgnoresAllForgeableHeaders() {
        var request = from("198.51.100.20")
                .header("CF-Connecting-IP", "9.9.9.9")
                .header("X-Forwarded-For", "8.8.8.8")
                .build();
        assertEquals("198.51.100.20", filter.resolve(request));
    }

    @Test
    void countryOnlyTrustedFromInternalPeer() {
        assertEquals("VN", filter.resolveCountry(from("127.0.0.1").header("CF-IPCountry", "vn").build()));
        assertEquals(null, filter.resolveCountry(from("198.51.100.20").header("CF-IPCountry", "VN").build()));
        assertEquals(null, filter.resolveCountry(from("127.0.0.1").header("CF-IPCountry", "Viet Nam").build()));
    }

    @Test
    void rejectsGarbageInHeader() {
        var request = from("127.0.0.1").header("CF-Connecting-IP", "evil\r\nX-Admin: 1").build();
        assertEquals("127.0.0.1", filter.resolve(request));
    }
}
