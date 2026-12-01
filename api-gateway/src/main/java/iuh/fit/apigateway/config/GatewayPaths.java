package iuh.fit.apigateway.config;

import org.springframework.util.StringUtils;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Chuẩn hoá đường dẫn trước khi so khớp các luật chặn / giới hạn tốc độ.
 *
 * <p>Các luật so khớp bằng {@code startsWith} trên đường dẫn thô nên bị qua mặt bằng biến thể mà dịch vụ phía sau vẫn hiểu như
 * đường dẫn gốc: {@code /api/v1/ai//embeddings/...}, {@code /api/v1/ai/%65mbeddings/...}, {@code /api/v1/./auth/login},
 * {@code /API/v1/...}. Hàm này giải mã phần trăm (nhiều lớp), gộp dấu gạch chéo lặp, giải {@code .} và {@code ..}, rồi hạ chữ thường.
 */
public final class GatewayPaths {

    private GatewayPaths() {
    }

    public static String canonical(String rawPath) {
        if (rawPath == null) {
            return "";
        }
        String path = rawPath;
        for (int i = 0; i < 3; i++) {
            String decoded;
            try {
                decoded = URLDecoder.decode(path.replace("+", "%2B"), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                break;
            }
            if (decoded.equals(path)) {
                break;
            }
            path = decoded;
        }
        path = path.replace('\\', '/').replaceAll("/{2,}", "/");
        path = StringUtils.cleanPath(path);
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        return path.toLowerCase(Locale.ROOT);
    }
}
