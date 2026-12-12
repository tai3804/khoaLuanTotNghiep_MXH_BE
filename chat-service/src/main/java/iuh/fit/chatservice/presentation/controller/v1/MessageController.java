package iuh.fit.chatservice.presentation.controller.v1;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import iuh.fit.commonframework.application.dto.ApiResponse;
import iuh.fit.commonframework.application.dto.PagedResponse;
import iuh.fit.commonframework.application.exception.BusinessException;
import iuh.fit.commonframework.infrastructure.security.JwtUtil;
import iuh.fit.chatservice.application.exception.ChatServiceErrorCode;
import iuh.fit.chatservice.application.features.message.commands.delete_for_me.DeleteMessageForMeCommand;
import iuh.fit.chatservice.application.features.message.commands.delete_for_me.DeleteMessageForMeHandler;
import iuh.fit.chatservice.application.features.message.commands.edit_message.EditMessageCommand;
import iuh.fit.chatservice.application.features.message.commands.edit_message.EditMessageCommandHandler;
import iuh.fit.chatservice.application.features.message.commands.mark_as_read.MarkAsReadCommand;
import iuh.fit.chatservice.application.features.message.commands.mark_as_read.MarkAsReadCommandHandler;
import iuh.fit.chatservice.application.features.message.commands.recall_message.RecallMessageCommand;
import iuh.fit.chatservice.application.features.message.commands.recall_message.RecallMessageHandler;
import iuh.fit.chatservice.application.features.message.commands.send_message.SendMessageCommand;
import iuh.fit.chatservice.application.features.message.commands.send_message.SendMessageCommandHandler;
import iuh.fit.chatservice.application.features.message.commands.send_message.SendMessageResult;
import iuh.fit.chatservice.application.features.message.queries.get_messages.GetMessagesHandler;
import iuh.fit.chatservice.application.features.message.queries.get_messages.GetMessagesQuery;
import iuh.fit.chatservice.application.features.message.queries.get_messages.GetMessagesResult;
import iuh.fit.chatservice.application.features.message.queries.search_messages.SearchMessagesHandler;
import iuh.fit.chatservice.application.features.message.queries.search_messages.SearchMessagesQuery;
import iuh.fit.chatservice.domain.entities.Message;
import iuh.fit.chatservice.domain.enums.MemberStatus;
import iuh.fit.chatservice.infrastructure.persistence.repository.ConversationMemberRepository;
import iuh.fit.chatservice.infrastructure.persistence.repository.MessageRepository;
import iuh.fit.chatservice.presentation.constants.ApiConstants;
import iuh.fit.chatservice.presentation.dto.request.EditMessageRequest;
import iuh.fit.chatservice.presentation.dto.request.SendMessageRequest;
import iuh.fit.chatservice.presentation.dto.response.EditMessageResponse;
import iuh.fit.chatservice.presentation.dto.response.MessageResponse;
import iuh.fit.chatservice.presentation.dto.response.RecallMessageResponse;
import iuh.fit.chatservice.presentation.mapper.ChatPresentationMapper;
import jakarta.validation.Valid;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping(ApiConstants.CHAT_API + "/conversations/{conversationId}/messages")
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
@Tag(name = "Message Management", description = "APIs for sending, retrieving, recalling, deleting for me, searching, and marking messages as read")
@SecurityRequirement(name = "bearerAuth")
public class MessageController {

    SendMessageCommandHandler sendMessageCommandHandler;
    EditMessageCommandHandler editMessageCommandHandler;
    RecallMessageHandler recallMessageHandler;
    DeleteMessageForMeHandler deleteMessageForMeHandler;
    MarkAsReadCommandHandler markAsReadCommandHandler;
    GetMessagesHandler getMessagesHandler;
    SearchMessagesHandler searchMessagesHandler;
    SimpMessagingTemplate messagingTemplate;
    ChatPresentationMapper chatPresentationMapper;
    JwtUtil jwtUtil;
    ConversationMemberRepository conversationMemberRepository;
    MessageRepository messageRepository;

    @PostMapping
    @Operation(summary = "Send message via REST API", description = "Sends a message in a conversation via REST API (also broadcasts to WebSocket subscribers)")
    public ResponseEntity<ApiResponse<MessageResponse>> sendMessage(
            @PathVariable UUID conversationId,
            @Valid @RequestBody SendMessageRequest request) {
        if (!request.isSendableByClient()) {
            throw new BusinessException(iuh.fit.commonframework.application.exception.ErrorCode.INVALID_INPUT);
        }
        UUID currentUserId = getCurrentUserId();
        SendMessageCommand command = chatPresentationMapper.toSendMessageCommand(request, conversationId, currentUserId);
        SendMessageResult result = sendMessageCommandHandler.handle(command);
        MessageResponse response = chatPresentationMapper.toResponse(result);

        // Real-time broadcast to conversation topic
        messagingTemplate.convertAndSend("/topic/conversations/" + conversationId, response);

        return ResponseEntity.ok(ApiResponse.success(response, "Message sent successfully"));
    }

    @GetMapping
    @Operation(summary = "Get conversation messages", description = "Retrieves paginated message history of a conversation in reverse chronological order")
    public ResponseEntity<ApiResponse<List<MessageResponse>>> getMessages(
            @PathVariable UUID conversationId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        UUID currentUserId = getCurrentUserId();
        GetMessagesQuery query = GetMessagesQuery.builder()
                .conversationId(conversationId)
                .currentUserId(currentUserId)
                .page(page)
                .size(size)
                .build();
        PagedResponse<GetMessagesResult> result = getMessagesHandler.handle(query);
        PagedResponse<MessageResponse> pagedResponse = chatPresentationMapper.toPagedMessageResponse(result);
        return ResponseEntity.ok(ApiResponse.paged(pagedResponse, "Messages retrieved successfully"));
    }

    @GetMapping("/search")
    @Operation(summary = "Search messages in conversation", description = "Searches messages in a conversation by content keyword")
    public ResponseEntity<ApiResponse<List<MessageResponse>>> searchMessages(
            @PathVariable UUID conversationId,
            @RequestParam(name = "q", defaultValue = "") String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        UUID currentUserId = getCurrentUserId();
        SearchMessagesQuery query = SearchMessagesQuery.builder()
                .conversationId(conversationId)
                .currentUserId(currentUserId)
                .keyword(keyword)
                .page(page)
                .size(size)
                .build();

        PagedResponse<GetMessagesResult> result = searchMessagesHandler.handle(query);
        PagedResponse<MessageResponse> pagedResponse = chatPresentationMapper.toPagedMessageResponse(result);
        return ResponseEntity.ok(ApiResponse.paged(pagedResponse, "Search results retrieved successfully"));
    }

    @PutMapping("/{messageId}")
    @Operation(summary = "Edit message", description = "Edits the text content of a sent message (Only sender can edit)")
    public ResponseEntity<ApiResponse<EditMessageResponse>> editMessage(
            @PathVariable UUID conversationId,
            @PathVariable UUID messageId,
            @Valid @RequestBody EditMessageRequest request) {
        UUID currentUserId = getCurrentUserId();
        EditMessageCommand command = EditMessageCommand.builder()
                .conversationId(conversationId)
                .messageId(messageId)
                .currentUserId(currentUserId)
                .newContent(request.getContent())
                .build();
        Message updated = editMessageCommandHandler.handle(command);

        EditMessageResponse response = EditMessageResponse.builder()
                .messageId(updated.getId())
                .conversationId(updated.getConversationId())
                .content(updated.getContent())
                .edited(updated.isEdited())
                .updatedAt(updated.getUpdatedAt())
                .build();

        // Real-time broadcast to conversation topic
        MessageResponse fullMsgResponse = MessageResponse.builder()
                .messageId(updated.getId())
                .conversationId(updated.getConversationId())
                .senderId(updated.getSenderId())
                .type(updated.getType())
                .content(updated.getContent())
                .mediaUrl(updated.getMediaUrl())
                .replyToMessageId(updated.getReplyToMessageId())
                .edited(updated.isEdited())
                .deleted(updated.isDeleted())
                .pinned(updated.isPinned())
                .pinnedAt(updated.getPinnedAt())
                .pinnedById(updated.getPinnedById())
                .createdAt(updated.getCreatedAt())
                .build();
        messagingTemplate.convertAndSend("/topic/conversations/" + conversationId, fullMsgResponse);
        messagingTemplate.convertAndSend("/topic/conversations/" + conversationId + "/edited", response);

        return ResponseEntity.ok(ApiResponse.success(response, "Message edited successfully"));
    }

    @DeleteMapping("/{messageId}/recall")
    @Operation(summary = "Recall message for everyone", description = "Recalls a message for everyone in the conversation (Only the sender can recall)")
    public ResponseEntity<ApiResponse<RecallMessageResponse>> recallMessage(
            @PathVariable UUID conversationId,
            @PathVariable UUID messageId) {
        UUID currentUserId = getCurrentUserId();
        RecallMessageCommand command = RecallMessageCommand.builder()
                .conversationId(conversationId)
                .messageId(messageId)
                .currentUserId(currentUserId)
                .build();
        Message recalled = recallMessageHandler.handle(command);

        RecallMessageResponse response = RecallMessageResponse.builder()
                .messageId(messageId)
                .conversationId(conversationId)
                .recalled(true)
                .message("Message recalled successfully")
                .build();

        // Broadcast recall event to WebSocket subscribers
        messagingTemplate.convertAndSend("/topic/conversations/" + conversationId + "/recalled", messageId);

        // Broadcast scrubbed message with deleted=true so all clients update immediately
        MessageResponse fullMsgResponse = MessageResponse.builder()
                .messageId(recalled.getId())
                .conversationId(recalled.getConversationId())
                .senderId(recalled.getSenderId())
                .type(recalled.getType())
                .content("")
                .mediaUrl(null)
                .replyToMessageId(recalled.getReplyToMessageId())
                .edited(recalled.isEdited())
                .deleted(true)
                .pinned(false)
                .pinnedAt(null)
                .pinnedById(null)
                .createdAt(recalled.getCreatedAt())
                .build();
        messagingTemplate.convertAndSend("/topic/conversations/" + conversationId, fullMsgResponse);

        return ResponseEntity.ok(ApiResponse.success(response, "Message recalled for everyone"));
    }

    @DeleteMapping("/{messageId}/for-me")
    @Operation(summary = "Delete message for me", description = "Removes a message from current user's chat view only")
    public ResponseEntity<ApiResponse<Void>> deleteMessageForMe(
            @PathVariable UUID conversationId,
            @PathVariable UUID messageId) {
        UUID currentUserId = getCurrentUserId();
        DeleteMessageForMeCommand command = DeleteMessageForMeCommand.builder()
                .conversationId(conversationId)
                .messageId(messageId)
                .currentUserId(currentUserId)
                .build();
        deleteMessageForMeHandler.handle(command);

        return ResponseEntity.ok(ApiResponse.success(null, "Message deleted for you"));
    }

    @DeleteMapping("/{messageId}")
    @Operation(summary = "Delete message (Legacy endpoint)", description = "Defaults to recalling message for everyone")
    public ResponseEntity<ApiResponse<RecallMessageResponse>> deleteMessage(
            @PathVariable UUID conversationId,
            @PathVariable UUID messageId) {
        return recallMessage(conversationId, messageId);
    }

    @PostMapping("/read")
    @Operation(summary = "Mark messages as read", description = "Updates last read message marker for current user in conversation")
    public ResponseEntity<ApiResponse<Void>> markAsRead(
            @PathVariable UUID conversationId,
            @RequestParam(required = false) UUID messageId) {
        UUID currentUserId = getCurrentUserId();
        MarkAsReadCommand command = chatPresentationMapper.toMarkAsReadCommand(conversationId, messageId, currentUserId);
        markAsReadCommandHandler.handle(command);
        messagingTemplate.convertAndSend("/topic/conversations/" + conversationId + "/receipts", (Object)
                Map.of("type", "SEEN", "userId", currentUserId.toString(), "messageId", messageId == null ? "" : messageId.toString()));
        return ResponseEntity.ok(ApiResponse.success(null, "Marked as read successfully"));
    }

    @PostMapping("/delivered")
    @Operation(summary = "Mark a message as delivered", description = "Publishes a delivery receipt when a member receives a message")
    public ResponseEntity<ApiResponse<Void>> markAsDelivered(
            @PathVariable UUID conversationId,
            @RequestParam UUID messageId) {
        UUID currentUserId = getCurrentUserId();
        if (!conversationMemberRepository.existsByConversationIdAndUserIdAndStatus(conversationId, currentUserId, MemberStatus.ACTIVE)) {
            throw new BusinessException(ChatServiceErrorCode.NOT_A_CONVERSATION_MEMBER);
        }
        Message msg = messageRepository.findById(messageId)
                .orElseThrow(() -> new BusinessException(ChatServiceErrorCode.MESSAGE_NOT_FOUND));
        if (!msg.getConversationId().equals(conversationId)) {
            throw new BusinessException(ChatServiceErrorCode.MESSAGE_NOT_FOUND);
        }
        messagingTemplate.convertAndSend("/topic/conversations/" + conversationId + "/receipts", (Object)
                Map.of("type", "DELIVERED", "userId", currentUserId.toString(), "messageId", messageId.toString()));
        return ResponseEntity.ok(ApiResponse.success(null, "Delivery receipt sent"));
    }

    private UUID getCurrentUserId() {
        String userIdStr = jwtUtil.getCurrentUserId();
        if (userIdStr == null) {
            throw new BusinessException(ChatServiceErrorCode.UNAUTHORIZED);
        }
        return UUID.fromString(userIdStr);
    }
}
