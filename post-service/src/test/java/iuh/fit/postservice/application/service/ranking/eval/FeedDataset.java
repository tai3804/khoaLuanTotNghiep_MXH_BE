package iuh.fit.postservice.application.service.ranking.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Dữ liệu thật (đã xuất bằng {@code tools/feed-eval/export_dataset.py}) để phát lại lịch sử cho thí nghiệm trọng số bảng tin. */
public final class FeedDataset {

    /** Trọng số theo loại tương tác, cùng thang với bảng tin và lọc cộng tác (thích 1, bình luận 2, chia sẻ 3). */
    public static final double W_REACTION = 1.0, W_COMMENT = 2.0, W_SHARE = 3.0;

    public record Post(UUID id, UUID author, LocalDateTime at, UUID group, String privacy, boolean pinned,
                       UUID original, int length, boolean media, float[] vec) {
    }

    /** Một lần {@code user} tương tác với bài {@code post}; {@code weight} xác định loại (1, 2 hoặc 3). */
    public record Event(UUID user, UUID post, double weight, LocalDateTime at) {
    }

    public record Edge(UUID a, UUID b, boolean friend, LocalDateTime at) {
    }

    public record Member(UUID group, UUID user, LocalDateTime at) {
    }

    public final List<Post> posts = new ArrayList<>();
    public final List<Event> events = new ArrayList<>();
    public final List<Edge> edges = new ArrayList<>();
    public final List<Member> members = new ArrayList<>();

    public static FeedDataset load(Path file) throws IOException {
        JsonNode root = new ObjectMapper().readTree(Files.readAllBytes(file));
        FeedDataset d = new FeedDataset();
        for (JsonNode p : root.get("posts")) {
            float[] vec = null;
            if (p.hasNonNull("vec")) {
                vec = new float[p.get("vec").size()];
                for (int i = 0; i < vec.length; i++) vec[i] = (float) p.get("vec").get(i).asDouble();
            }
            d.posts.add(new Post(UUID.fromString(p.get("id").asText()), UUID.fromString(p.get("author").asText()),
                    LocalDateTime.parse(p.get("at").asText()),
                    p.hasNonNull("group") ? UUID.fromString(p.get("group").asText()) : null,
                    p.get("privacy").asText(), p.get("pinned").asBoolean(),
                    p.hasNonNull("original") ? UUID.fromString(p.get("original").asText()) : null,
                    p.get("length").asInt(), p.get("media").asBoolean(), vec));
        }
        for (JsonNode r : root.get("reactions")) {
            d.events.add(new Event(UUID.fromString(r.get("user").asText()), UUID.fromString(r.get("post").asText()),
                    W_REACTION, LocalDateTime.parse(r.get("at").asText())));
        }
        for (JsonNode c : root.get("comments")) {
            d.events.add(new Event(UUID.fromString(c.get("user").asText()), UUID.fromString(c.get("post").asText()),
                    W_COMMENT, LocalDateTime.parse(c.get("at").asText())));
        }
        for (Post p : d.posts) {
            if (p.original() != null) d.events.add(new Event(p.author(), p.original(), W_SHARE, p.at()));
        }
        d.events.sort(Comparator.comparing(Event::at));
        for (JsonNode e : root.get("connections")) {
            d.edges.add(new Edge(UUID.fromString(e.get("a").asText()), UUID.fromString(e.get("b").asText()),
                    "FRIEND".equals(e.get("type").asText()), LocalDateTime.parse(e.get("at").asText())));
        }
        for (JsonNode m : root.get("members")) {
            d.members.add(new Member(UUID.fromString(m.get("group").asText()), UUID.fromString(m.get("user").asText()),
                    LocalDateTime.parse(m.get("at").asText())));
        }
        return d;
    }
}
