package iuh.fit.postservice.application.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import iuh.fit.postservice.domain.entities.PostPoll;
import iuh.fit.postservice.presentation.dto.request.CreatePollRequest;
import iuh.fit.postservice.presentation.dto.response.PostPollResponse;
import lombok.extern.slf4j.Slf4j;

import java.time.Instant;
import java.util.*;

@Slf4j
public class PostPollHelper {

    // findAndRegisterModules: cần cho Instant (closedAt) khi đọc/ghi bình chọn có hạn đóng
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper().findAndRegisterModules()
            .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public static String buildPollJson(CreatePollRequest request) {
        if (request == null || request.getQuestion() == null || request.getQuestion().isBlank()) {
            return null;
        }
        if (request.getOptions() == null || request.getOptions().size() < 2) {
            return null;
        }

        List<PostPoll.PollOption> options = new ArrayList<>();
        int index = 1;
        for (String optText : request.getOptions()) {
            if (optText != null && !optText.isBlank()) {
                options.add(PostPoll.PollOption.builder()
                        .id("opt_" + index++)
                        .text(optText.trim())
                        .voteCount(0)
                        .voterIds(new HashSet<>())
                        .build());
            }
        }

        if (options.size() < 2) {
            return null;
        }

        PostPoll poll = PostPoll.builder()
                .question(request.getQuestion().trim())
                .options(options)
                .multipleChoice(request.isMultipleChoice())
                .closed(false)
                .closedAt(request.getClosedAt())
                .build();

        try {
            return OBJECT_MAPPER.writeValueAsString(poll);
        } catch (JsonProcessingException e) {
            log.error("Failed to serialize PostPoll: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Form đăng bài (multipart) gửi `pollJson` ở dạng của request: options là mảng chuỗi. Đổi sang dạng lưu trữ
     * (options là các đối tượng có id/voteCount/voterIds) và kiểm tra hợp lệ như đường gửi JSON thường.
     */
    public static String buildPollJsonFromRequestJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) return null;
        try {
            CreatePollRequest request = OBJECT_MAPPER.readValue(rawJson, CreatePollRequest.class);
            return buildPollJson(request);
        } catch (Exception e) {
            log.warn("Invalid pollJson from client, poll dropped: {}", e.getMessage());
            return null;
        }
    }

    public static PostPoll fromJson(String pollData) {
        if (pollData == null || pollData.isBlank()) return null;
        try {
            JsonNode root = OBJECT_MAPPER.readTree(pollData);
            // Bài cũ đã lưu thô từ form với options là mảng chuỗi: đọc lại được bằng cách đổi sang dạng đối tượng.
            JsonNode options = root.get("options");
            if (root instanceof ObjectNode objectRoot && options != null && options.isArray()) {
                boolean hasPlainText = false;
                for (JsonNode option : options) {
                    if (option.isTextual()) { hasPlainText = true; break; }
                }
                if (hasPlainText) {
                    ArrayNode fixed = OBJECT_MAPPER.createArrayNode();
                    int index = 1;
                    for (JsonNode option : options) {
                        if (option.isTextual()) {
                            if (option.asText().isBlank()) continue;
                            ObjectNode node = OBJECT_MAPPER.createObjectNode();
                            node.put("id", "opt_" + index++);
                            node.put("text", option.asText().trim());
                            node.put("voteCount", 0);
                            node.putArray("voterIds");
                            fixed.add(node);
                        } else {
                            fixed.add(option);
                            index++;
                        }
                    }
                    objectRoot.set("options", fixed);
                }
            }
            return OBJECT_MAPPER.treeToValue(root, PostPoll.class);
        } catch (Exception e) {
            log.error("Failed to deserialize PostPoll: {}", e.getMessage());
            return null;
        }
    }

    public static String toJson(PostPoll poll) {
        if (poll == null) return null;
        try {
            return OBJECT_MAPPER.writeValueAsString(poll);
        } catch (JsonProcessingException e) {
            log.error("Failed to serialize PostPoll: {}", e.getMessage());
            return null;
        }
    }

    public static PostPollResponse toResponse(String pollData, UUID currentUserId) {
        PostPoll poll = fromJson(pollData);
        if (poll == null) return null;

        boolean isExpired = poll.getClosedAt() != null && Instant.now().isAfter(poll.getClosedAt());
        boolean isClosed = poll.isClosed() || isExpired;

        long totalVotes = 0;
        List<String> userVotedOptionIds = new ArrayList<>();

        if (poll.getOptions() != null) {
            for (PostPoll.PollOption opt : poll.getOptions()) {
                long count = opt.getVoterIds() != null ? opt.getVoterIds().size() : opt.getVoteCount();
                totalVotes += count;
                if (currentUserId != null && opt.getVoterIds() != null && opt.getVoterIds().contains(currentUserId)) {
                    userVotedOptionIds.add(opt.getId());
                }
            }
        }

        List<PostPollResponse.PollOptionResponse> optionResponses = new ArrayList<>();
        if (poll.getOptions() != null) {
            for (PostPoll.PollOption opt : poll.getOptions()) {
                long count = opt.getVoterIds() != null ? opt.getVoterIds().size() : opt.getVoteCount();
                double percentage = totalVotes > 0 ? Math.round((count * 1000.0) / totalVotes) / 10.0 : 0.0;
                boolean votedByMe = currentUserId != null && opt.getVoterIds() != null && opt.getVoterIds().contains(currentUserId);

                optionResponses.add(PostPollResponse.PollOptionResponse.builder()
                        .id(opt.getId())
                        .text(opt.getText())
                        .voteCount(count)
                        .votePercentage(percentage)
                        .votedByCurrentUser(votedByMe)
                        .build());
            }
        }

        return PostPollResponse.builder()
                .question(poll.getQuestion())
                .options(optionResponses)
                .totalVotes(totalVotes)
                .multipleChoice(poll.isMultipleChoice())
                .closed(isClosed)
                .closedAt(poll.getClosedAt())
                .userVoted(!userVotedOptionIds.isEmpty())
                .userVotedOptionIds(userVotedOptionIds)
                .build();
    }
}
