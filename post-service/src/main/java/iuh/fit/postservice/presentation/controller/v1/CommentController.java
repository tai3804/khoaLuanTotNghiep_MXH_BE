package iuh.fit.postservice.presentation.controller.v1;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import iuh.fit.commonframework.application.dto.ApiResponse;
import iuh.fit.commonframework.application.dto.PagedResponse;
import iuh.fit.commonframework.application.exception.BusinessException;
import iuh.fit.commonframework.application.exception.ErrorCode;
import iuh.fit.commonframework.infrastructure.filter.BaseFilter;
import iuh.fit.commonframework.infrastructure.security.JwtUtil;
import iuh.fit.postservice.application.features.comment.commands.create_comment.CreateCommentCommand;
import iuh.fit.postservice.application.features.comment.commands.create_comment.CreateCommentCommandHandler;
import iuh.fit.postservice.application.features.comment.commands.create_comment.CreateCommentResult;
import iuh.fit.postservice.application.features.comment.commands.delete_comment.DeleteCommentCommand;
import iuh.fit.postservice.application.features.comment.commands.delete_comment.DeleteCommentCommandHandler;
import iuh.fit.postservice.application.features.comment.commands.update_comment.UpdateCommentCommand;
import iuh.fit.postservice.application.features.comment.commands.update_comment.UpdateCommentCommandHandler;
import iuh.fit.postservice.application.features.comment.queries.get_all_comments.GetAllCommentsQuery;
import iuh.fit.postservice.application.features.comment.queries.get_all_comments.GetAllCommentsQueryHandler;
import iuh.fit.postservice.application.features.comment.queries.get_post_comments.GetPostCommentsQuery;
import iuh.fit.postservice.application.features.comment.queries.get_post_comments.GetPostCommentsQueryHandler;
import iuh.fit.postservice.presentation.constants.ApiConstants;
import iuh.fit.postservice.presentation.constants.MessageConstants;
import iuh.fit.postservice.presentation.dto.request.CreateCommentRequest;
import iuh.fit.postservice.presentation.dto.request.UpdateCommentRequest;
import iuh.fit.postservice.presentation.dto.response.CommentResponse;
import iuh.fit.postservice.presentation.mapper.CommentPresentationMapper;
import iuh.fit.postservice.application.service.CommentReactionService;
import iuh.fit.postservice.presentation.dto.request.ReactionEmojiRequest;
import iuh.fit.postservice.presentation.dto.response.CommentReactionResponse;
import jakarta.validation.Valid;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.HashMap;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping(ApiConstants.POST_API + "/{postId}/comments")
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
@Tag(name = "Post Comments", description = "APIs for adding, deleting, and viewing comments on posts")
@SecurityRequirement(name = "bearerAuth")
public class CommentController {

    CreateCommentCommandHandler createCommentCommandHandler;
    DeleteCommentCommandHandler deleteCommentCommandHandler;
    UpdateCommentCommandHandler updateCommentCommandHandler;
    GetPostCommentsQueryHandler getPostCommentsQueryHandler;
    GetAllCommentsQueryHandler getAllCommentsQueryHandler;
    CommentPresentationMapper commentPresentationMapper;
    CommentReactionService commentReactionService;
    JwtUtil jwtUtil;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(
            summary = "Create comment on post (Form Data)",
            description = "Adds a comment or reply to a post with optional media file upload via form-data",
            requestBody = @RequestBody(
                    content = @Content(
                            mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
                            schemaProperties = {
                                    @SchemaProperty(name = "parentCommentId", schema = @Schema(type = "string", format = "uuid")),
                                    @SchemaProperty(name = "content", schema = @Schema(type = "string")),
                                    @SchemaProperty(name = "file", schema = @Schema(type = "string", format = "binary"))
                            }
                    )
            )
    )
    public ResponseEntity<ApiResponse<CommentResponse>> createComment(
            @PathVariable("postId") UUID postId,
            @Valid @ModelAttribute CreateCommentRequest request,
            @RequestPart(value = "file", required = false) MultipartFile file) {
        UUID currentUserId = getCurrentUserId();
        MultipartFile validFile = (file != null && !file.isEmpty()) ? file : null;

        CreateCommentCommand command = commentPresentationMapper.toCreateCommand(request, validFile, postId, currentUserId);
        CreateCommentResult result = createCommentCommandHandler.handle(command);
        CommentResponse response = commentPresentationMapper.toResponse(result);
        return ResponseEntity.ok(ApiResponse.success(response, MessageConstants.COMMENT_CREATED_SUCCESSFULLY));
    }

    @DeleteMapping("/{commentId}")
    @Operation(summary = "Delete comment", description = "Deletes a comment and removes associated media file from S3")
    public ResponseEntity<ApiResponse<Void>> deleteComment(
            @PathVariable("postId") UUID postId,
            @PathVariable("commentId") UUID commentId) {
        UUID currentUserId = getCurrentUserId();
        DeleteCommentCommand command = DeleteCommentCommand.builder()
                .postId(postId)
                .commentId(commentId)
                .userId(currentUserId)
                .build();
        deleteCommentCommandHandler.handle(command);
        return ResponseEntity.ok(ApiResponse.success(null, MessageConstants.COMMENT_DELETED_SUCCESSFULLY));
    }

    @PostMapping("/{commentId}/reactions")
    @Operation(summary = "Toggle comment reaction", description = "Adds, changes or removes the current user's emoji reaction on a comment")
    public ResponseEntity<ApiResponse<CommentReactionResponse>> toggleReaction(
            @PathVariable("postId") UUID postId,
            @PathVariable("commentId") UUID commentId,
            @Valid @org.springframework.web.bind.annotation.RequestBody ReactionEmojiRequest request) {
        CommentReactionService.Summary summary = commentReactionService.toggle(postId, commentId, getCurrentUserId(), request.getEmoji());
        return ResponseEntity.ok(ApiResponse.success(
                new CommentReactionResponse(summary.counts(), summary.myReaction()), "Reaction updated"));
    }

    @PutMapping("/{commentId}")
    @Operation(summary = "Update comment", description = "Updates the authenticated user's comment content")
    public ResponseEntity<ApiResponse<CommentResponse>> updateComment(
            @PathVariable("postId") UUID postId,
            @PathVariable("commentId") UUID commentId,
            @Valid @org.springframework.web.bind.annotation.RequestBody UpdateCommentRequest request) {
        CreateCommentResult result = updateCommentCommandHandler.handle(UpdateCommentCommand.builder()
                .postId(postId)
                .commentId(commentId)
                .userId(getCurrentUserId())
                .content(request.getContent())
                .build());
        return ResponseEntity.ok(ApiResponse.success(commentPresentationMapper.toResponse(result), "Comment updated successfully"));
    }

    @GetMapping
    @Operation(summary = "Get post comments", description = "Retrieves paginated list of top-level comments or nested replies for a post")
    public ResponseEntity<ApiResponse<List<CommentResponse>>> getPostComments(
            @PathVariable("postId") UUID postId,
            @RequestParam(value = "parentCommentId", required = false) UUID parentCommentId,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "10") int size) {
        GetPostCommentsQuery query = GetPostCommentsQuery.builder()
                .postId(postId)
                .parentCommentId(parentCommentId)
                .viewerId(getOptionalCurrentUserId())
                .page(page)
                .size(size)
                .build();
        PagedResponse<CreateCommentResult> result = getPostCommentsQueryHandler.handle(query);
        PagedResponse<CommentResponse> pagedResponse = commentPresentationMapper.toPagedResponse(result);
        return ResponseEntity.ok(ApiResponse.paged(pagedResponse, MessageConstants.COMMENTS_RETRIEVED_SUCCESSFULLY));
    }

    @GetMapping("/all")
    @Operation(summary = "Get all comments with BaseFilter", description = "Retrieves paginated list of comments using BaseFilter")
    public ResponseEntity<ApiResponse<List<CommentResponse>>> getAllComments(
            @PathVariable("postId") UUID postId,
            @ParameterObject @Valid @ModelAttribute BaseFilter filter) {
        BaseFilter safeFilter = filter != null ? filter : new BaseFilter();
        if (safeFilter.getFilters() == null) {
            safeFilter.setFilters(new HashMap<>());
        }
        safeFilter.getFilters().put("postId", postId);

        GetAllCommentsQuery query = GetAllCommentsQuery.builder()
                .postId(postId)
                .viewerId(getOptionalCurrentUserId())
                .filter(safeFilter)
                .build();
        PagedResponse<CreateCommentResult> result = getAllCommentsQueryHandler.handle(query);
        PagedResponse<CommentResponse> pagedResponse = commentPresentationMapper.toPagedResponse(result);
        return ResponseEntity.ok(ApiResponse.paged(pagedResponse, MessageConstants.COMMENTS_RETRIEVED_SUCCESSFULLY));
    }

    private UUID getCurrentUserId() {
        String userIdStr = jwtUtil.getCurrentUserId();
        if (userIdStr == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        return UUID.fromString(userIdStr);
    }

    private UUID getOptionalCurrentUserId() {
        String userIdStr = jwtUtil.getCurrentUserId();
        if (userIdStr == null || userIdStr.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(userIdStr);
        } catch (Exception e) {
            return null;
        }
    }
}
