package iuh.fit.authservice.presentation.controller.auth.v1;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import iuh.fit.authservice.application.features.auth.commands.login_user.LoginUserCommand;
import iuh.fit.authservice.application.features.auth.commands.mfa_verify.MfaVerifyCommand;
import jakarta.servlet.http.HttpServletRequest;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * Đọc thông tin thiết bị phục vụ truy vết khi đăng nhập.
 * <ul>
 *   <li>Do máy chủ tự xác định (đáng tin): IP (qua gateway), User-Agent, quốc gia (Cloudflare).</li>
 *   <li>Do thiết bị tự khai qua header {@code X-Device-Info} (JSON mã hoá URL): mẫu máy, hệ điều hành, màn hình.
 *       Có thể bị giả nên chỉ dùng để tham khảo, luôn đối chiếu với User-Agent và IP.</li>
 * </ul>
 */
final class DeviceMetadataReader {

    static final String INFO_HEADER = "X-Device-Info";
    private static final ObjectMapper JSON = new ObjectMapper();

    private DeviceMetadataReader() {
    }

    record Metadata(String deviceModel, String osName, String osVersion, String screenResolution, String userAgent, String country) {
    }

    static Metadata read(HttpServletRequest request) {
        String model = null, osName = null, osVersion = null, screen = null;
        String raw = request.getHeader(INFO_HEADER);
        if (raw != null && !raw.isBlank() && raw.length() <= 2000) {
            try {
                JsonNode node = JSON.readTree(URLDecoder.decode(raw, StandardCharsets.UTF_8));
                model = text(node, "model", 120);
                osName = text(node, "os", 50);
                osVersion = text(node, "osVersion", 50);
                screen = text(node, "screen", 40);
            } catch (Exception ignored) {
                // header hỏng thì bỏ qua, đăng nhập vẫn tiếp tục
            }
        }
        return new Metadata(model, osName, osVersion, screen,
                clean(request.getHeader("User-Agent"), 500), clean(request.getHeader("X-Client-Country"), 10));
    }

    static void apply(Metadata m, LoginUserCommand c) {
        c.setDeviceModel(m.deviceModel());
        c.setOsName(m.osName());
        c.setOsVersion(m.osVersion());
        c.setScreenResolution(m.screenResolution());
        c.setUserAgent(m.userAgent());
        c.setCountry(m.country());
    }

    static void apply(Metadata m, MfaVerifyCommand c) {
        c.setDeviceModel(m.deviceModel());
        c.setOsName(m.osName());
        c.setOsVersion(m.osVersion());
        c.setScreenResolution(m.screenResolution());
        c.setUserAgent(m.userAgent());
        c.setCountry(m.country());
    }

    private static String text(JsonNode node, String field, int max) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : clean(value.asText(), max);
    }

    /** Bỏ ký tự điều khiển (chống chèn dòng giả vào log) và cắt theo độ dài cột. */
    static String clean(String value, int max) {
        if (value == null) return null;
        String v = value.replaceAll("[\\p{Cntrl}]", " ").trim();
        if (v.isEmpty()) return null;
        return v.length() > max ? v.substring(0, max) : v;
    }
}
