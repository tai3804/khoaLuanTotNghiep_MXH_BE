package iuh.fit.chatservice.presentation.dto.request;

import iuh.fit.chatservice.domain.enums.MessageType;
import lombok.*;
import lombok.experimental.FieldDefaults;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE)
public class SendMessageRequest {
    MessageType type;

    @jakarta.validation.constraints.Size(max = 5000, message = "Nội dung tin nhắn tối đa 5000 ký tự")
    String content;

    // Chặn các scheme thực thi được (javascript:, data:, vbscript:) trong đường dẫn media
    @jakarta.validation.constraints.Size(max = 2048, message = "Đường dẫn media quá dài")
    @jakarta.validation.constraints.Pattern(regexp = "^(?!\\s*(?i:javascript|data|vbscript)\\s*:).*$", message = "Đường dẫn media không hợp lệ")
    String mediaUrl;

    UUID replyToMessageId;

    /**
     * Máy khách chỉ được gửi tin do người dùng soạn: tin SYSTEM do chính dịch vụ tạo ra (sự kiện nhóm...) nên không được giả mạo,
     * và tin không có cả nội dung lẫn media là rỗng.
     */
    public boolean isSendableByClient() {
        if (type == MessageType.SYSTEM) {
            return false;
        }
        boolean hasContent = content != null && !content.isBlank();
        boolean hasMedia = mediaUrl != null && !mediaUrl.isBlank();
        return hasContent || hasMedia;
    }
}
