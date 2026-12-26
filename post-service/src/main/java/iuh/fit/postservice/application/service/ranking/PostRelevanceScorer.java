package iuh.fit.postservice.application.service.ranking;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Chấm điểm một bài viết cho bảng tin của một người xem. Hàm thuần, không truy cập DB để dễ kiểm thử.
 *
 * <h3>Chế độ RELEVANCE ("Tất cả")</h3>
 * <pre>
 * affinity   = bạn bè 3,0 | đang theo dõi 2,0 | bài của chính mình 0,5 (+1,5 trong 2 giờ đầu)
 *            + nhóm mình tham gia 1,5
 *            + min(3, 1,2 · ln(1 + số lần mình tương tác với tác giả trong 30 ngày qua))
 *            + 3,5 · CosineSimilarity(bài viết, chủ đề vừa tìm kiếm) (Retargeting)
 *            + 2,5 · điểm lọc cộng tác theo bài viết (Item-based CF, trong [0, 1])
 *            + 2,0 · mức giống hồ sơ sở thích của người xem (Content-based, trong [0, 1])
 * engagement = ln(1 + thích + 2·bình luận + 3·chia sẻ)
 * freshness  = 0,5 ^ (tuổi bài / 24 giờ)                 // nửa đời 24 giờ
 * score      = (affinity + 0,6·engagement + 0,4) · (0,2 + 0,8·freshness) · chất lượng
 * </pre>
 *
 * <h3>Chế độ TRENDING ("Nổi bật")</h3>
 * Không dùng độ thân thiết, chỉ xét tốc độ tương tác, giống công thức "gravity" của Hacker News:
 * <pre>score = (thích + 2·bình luận + 3·chia sẻ) / (tuổi giờ + 2) ^ 1,3</pre>
 */
public final class PostRelevanceScorer {

    public enum Mode { RELEVANCE, TRENDING }

    public static final double FRIEND = 3.0;
    public static final double FOLLOWING = 2.0;
    public static final double OWN = 0.5;
    /** Bài mình vừa đăng trong vòng 2 giờ được cộng thêm để luôn nằm gần đầu bảng tin của chính mình. */
    static final double OWN_FRESH_BONUS = 1.5;
    static final double OWN_FRESH_HOURS = 2.0;
    public static final double MEMBER_GROUP = 1.5;
    public static final double INTERACTION_CAP = 3.0;
    static final double FRESHNESS_HALF_LIFE_HOURS = 24.0;
    static final double TRENDING_GRAVITY = 1.3;
    /** Hệ số cộng điểm cộng tác (điểm lọc cộng tác nằm trong [0, 1]) và ngưỡng để hiện làm lý do gợi ý. */
    public static final double CF_WEIGHT = 2.5;
    static final double CF_REASON_MIN = 0.15;
    /** Hệ số cộng điểm theo nội dung (độ giống với hồ sơ sở thích đã quy về [0, 1]) và ngưỡng để hiện làm lý do. */
    public static final double CONTENT_WEIGHT = 2.0;
    static final double CONTENT_REASON_MIN = 0.20;

    /** Hệ số nhân điểm cho lần chọn thứ k của cùng một tác giả trong một trang kết quả (đa dạng hoá). */
    static final double AUTHOR_REPEAT_PENALTY = 0.75;
    static final double CONSECUTIVE_PENALTY = 0.5;

    private PostRelevanceScorer() {
    }

    public record Signals(
            double ageHours,
            long likes,
            long comments,
            long shares,
            boolean hasMedia,
            int contentLength,
            boolean own,
            boolean fromFriend,
            boolean fromFollowing,
            boolean fromMemberGroup,
            int interactionsWithAuthor30d,
            boolean pinned,
            double searchSimilarity,
            String searchInterestTopic,
            double cfScore,
            double contentBoost) {

        public Signals(
                double ageHours, long likes, long comments, long shares,
                boolean hasMedia, int contentLength, boolean own,
                boolean fromFriend, boolean fromFollowing, boolean fromMemberGroup,
                int interactionsWithAuthor30d, boolean pinned,
                double searchSimilarity, String searchInterestTopic, double cfScore) {
            this(ageHours, likes, comments, shares, hasMedia, contentLength, own,
                 fromFriend, fromFollowing, fromMemberGroup, interactionsWithAuthor30d, pinned,
                 searchSimilarity, searchInterestTopic, cfScore, 0.0);
        }

        public Signals(
                double ageHours, long likes, long comments, long shares,
                boolean hasMedia, int contentLength, boolean own,
                boolean fromFriend, boolean fromFollowing, boolean fromMemberGroup,
                int interactionsWithAuthor30d, boolean pinned,
                double searchSimilarity, String searchInterestTopic) {
            this(ageHours, likes, comments, shares, hasMedia, contentLength, own,
                 fromFriend, fromFollowing, fromMemberGroup, interactionsWithAuthor30d, pinned,
                 searchSimilarity, searchInterestTopic, 0.0, 0.0);
        }

        public Signals(
                double ageHours, long likes, long comments, long shares,
                boolean hasMedia, int contentLength, boolean own,
                boolean fromFriend, boolean fromFollowing, boolean fromMemberGroup,
                int interactionsWithAuthor30d, boolean pinned) {
            this(ageHours, likes, comments, shares, hasMedia, contentLength, own,
                 fromFriend, fromFollowing, fromMemberGroup, interactionsWithAuthor30d, pinned, 0.0, null, 0.0, 0.0);
        }
    }

    public record Scored(double score, String reason) {
    }

    public static double engagement(long likes, long comments, long shares) {
        return Math.log(1.0 + Math.max(0, likes) + 2.0 * Math.max(0, comments) + 3.0 * Math.max(0, shares));
    }

    public static double freshness(double ageHours) {
        return freshness(ageHours, FRESHNESS_HALF_LIFE_HOURS);
    }

    static double freshness(double ageHours, double halfLifeHours) {
        return Math.pow(0.5, Math.max(0, ageHours) / halfLifeHours);
    }

    public static Scored score(Mode mode, Signals s) {
        return score(mode, s, FeedWeights.DEFAULT);
    }

    /** Như {@link #score(Mode, Signals)} nhưng với bộ tham số tuỳ chọn (chỉ dùng cho thí nghiệm offline). */
    public static Scored score(Mode mode, Signals s, FeedWeights w) {
        return mode == Mode.TRENDING ? trending(s) : relevance(s, w);
    }

    private static Scored relevance(Signals s, FeedWeights w) {
        double affinity = 0;
        String reason = "recent";
        double strongest = 0;

        if (s.fromFriend()) { affinity += w.friend(); if (w.friend() > strongest) { strongest = w.friend(); reason = "friend"; } }
        else if (s.fromFollowing()) { affinity += w.following(); if (w.following() > strongest) { strongest = w.following(); reason = "following"; } }
        else if (s.own()) {
            affinity += OWN + (s.ageHours() < OWN_FRESH_HOURS ? OWN_FRESH_BONUS : 0.0);
            reason = "own";
            strongest = OWN;
        }

        if (s.fromMemberGroup()) { affinity += w.memberGroup(); if (w.memberGroup() > strongest) { strongest = w.memberGroup(); reason = "group"; } }

        double interaction = Math.min(w.interactionCap(), w.interactionCoef() * Math.log(1.0 + Math.max(0, s.interactionsWithAuthor30d())));
        affinity += interaction;
        if (interaction > strongest) { strongest = interaction; reason = "interacted"; }

        // Boost theo chủ đề người dùng vừa tìm kiếm gần đây (Search-biased Retargeting)
        if (s.searchSimilarity() >= 0.40) {
            double searchBoost = s.searchSimilarity() * 3.5;
            affinity += searchBoost;
            if (searchBoost > strongest || s.searchSimilarity() >= 0.55) {
                strongest = searchBoost;
                String topic = s.searchInterestTopic() != null ? s.searchInterestTopic() : "chủ đề bạn quan tâm";
                reason = "Gợi ý theo chủ đề bạn vừa tìm: " + topic;
            }
        }

        // Lọc cộng tác theo bài viết (Item-based CF): người có thói quen tương tác giống mình cũng quan tâm bài này
        if (s.cfScore() > 0) {
            double cfBoost = w.cfWeight() * Math.min(1.0, s.cfScore());
            affinity += cfBoost;
            if (s.cfScore() >= CF_REASON_MIN && cfBoost > strongest) {
                strongest = cfBoost;
                reason = "collaborative";
            }
        }

        // Đề xuất theo nội dung: bài giống các bài người xem từng quan tâm (hồ sơ sở thích dựng từ lịch sử tương tác)
        if (s.contentBoost() > 0) {
            double contentPoints = w.contentWeight() * Math.min(1.0, s.contentBoost());
            affinity += contentPoints;
            if (s.contentBoost() >= CONTENT_REASON_MIN && contentPoints > strongest) {
                strongest = contentPoints;
                reason = "content";
            }
        }

        double engagement = engagement(s.likes(), s.comments(), s.shares());
        if (affinity < 1.0 && engagement >= 2.0) reason = "popular";

        double quality = 1.0 + (s.hasMedia() ? w.mediaBonus() : 0.0) + (s.contentLength() > 200 ? w.longTextBonus() : 0.0);
        double base = affinity + w.engagementCoef() * engagement + w.baseConstant();
        double score = base * (w.freshnessFloor() + (1.0 - w.freshnessFloor()) * freshness(s.ageHours(), w.halfLifeHours())) * quality;
        if (s.pinned()) score *= 1.1;
        return new Scored(score, reason);
    }

    private static Scored trending(Signals s) {
        double interactions = Math.max(0, s.likes()) + 2.0 * Math.max(0, s.comments()) + 3.0 * Math.max(0, s.shares());
        double score = interactions / Math.pow(Math.max(0, s.ageHours()) + 2.0, TRENDING_GRAVITY);
        return new Scored(score, "trending");
    }

    /** Một mục đã chấm điểm, kèm tác giả để đa dạng hoá. */
    public record Item(UUID postId, UUID authorId, double score, String reason) {
    }

    /**
     * Chọn tối đa {@code limit} mục theo thứ tự điểm, nhưng phạt những bài của cùng một tác giả đã được chọn
     * (mỗi bài thêm nhân 0,75) và phạt mạnh hơn nếu ba bài liên tiếp cùng một người. Tránh tình trạng một người
     * đăng dồn dập chiếm cả bảng tin.
     */
    public static List<Item> diversify(List<Item> items, int limit) {
        return diversify(items, limit, AUTHOR_REPEAT_PENALTY);
    }

    static List<Item> diversify(List<Item> items, int limit, double authorRepeatPenalty) {
        List<Item> pool = new ArrayList<>(items);
        List<Item> picked = new ArrayList<>(Math.min(limit, pool.size()));
        Map<UUID, Integer> perAuthor = new HashMap<>();

        while (!pool.isEmpty() && picked.size() < limit) {
            int bestIndex = -1;
            double bestAdjusted = -1;
            UUID last1 = picked.size() >= 1 ? picked.get(picked.size() - 1).authorId() : null;
            UUID last2 = picked.size() >= 2 ? picked.get(picked.size() - 2).authorId() : null;

            for (int i = 0; i < pool.size(); i++) {
                Item it = pool.get(i);
                double adjusted = it.score() * Math.pow(authorRepeatPenalty, perAuthor.getOrDefault(it.authorId(), 0));
                if (it.authorId() != null && it.authorId().equals(last1) && it.authorId().equals(last2)) {
                    adjusted *= CONSECUTIVE_PENALTY;
                }
                if (adjusted > bestAdjusted) {
                    bestAdjusted = adjusted;
                    bestIndex = i;
                }
            }
            Item chosen = pool.remove(bestIndex);
            picked.add(chosen);
            perAuthor.merge(chosen.authorId(), 1, Integer::sum);
        }
        return picked;
    }
}
