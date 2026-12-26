package iuh.fit.postservice.application.service.ranking.eval;

import iuh.fit.postservice.application.service.ranking.ItemCollaborativeFilter;
import iuh.fit.postservice.application.service.ranking.PostRelevanceScorer.Signals;
import iuh.fit.postservice.application.service.ranking.UserInterestProfile;
import iuh.fit.postservice.application.service.ranking.eval.FeedDataset.Event;
import iuh.fit.postservice.application.service.ranking.eval.FeedDataset.Post;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Phát lại lịch sử (time-split replay): tại mỗi thời điểm cắt T, dựng lại đúng thứ hệ thống "biết" lúc đó cho từng người xem
 * (bài ứng viên, bạn bè, nhóm, số thích / bình luận tại T, lọc cộng tác, hồ sơ sở thích), rồi lấy những bài người đó thật sự
 * tương tác trong {@code (T, T + horizon]} làm đáp án. Mỗi bộ trọng số sau đó chỉ cần chấm lại các đặc trưng đã đóng băng.
 *
 * <p>Giống mã chạy thật ({@code FeedRankingService.selectCandidates}): cửa sổ 14 → 60 → 365 ngày, tối đa 400 bài mới nhất,
 * nới tới khi còn ≥ 40 bài dùng được; bảng tin chính chỉ có bài công khai ngoài nhóm và bài của nhóm mình đã tham gia;
 * bài đã tương tác thì không đưa lại. Khác: bài của chính người xem bị loại (tự thích bài mình là tín hiệu tầm thường) và
 * không có boost theo chủ đề vừa tìm (không lưu lịch sử tìm kiếm theo thời gian).
 */
public final class FeedReplay {

    public static final int MIN_USABLE = 40;
    public static final int CANDIDATE_LIMIT = 400;
    public static final int WARM_MIN_EVENTS = 5;

    public record Cand(UUID postId, UUID author, Signals signals, float[] vec) {
    }

    /** Một lần "mở bảng tin" mô phỏng: người xem, thời điểm, ứng viên (mới nhất trước) và đáp án có độ liên quan 1..3. */
    public record Case(UUID viewer, LocalDateTime at, boolean warm, List<Cand> cands, Map<UUID, Integer> grades) {
    }

    private FeedReplay() {
    }

    public static List<Case> build(FeedDataset d, int stepDays, int horizonDays, int minCandidates) {
        if (d.events.isEmpty()) return List.of();
        List<Post> posts = new ArrayList<>(d.posts);
        posts.sort(Comparator.comparing(Post::at));
        Map<UUID, Post> byId = new HashMap<>();
        for (Post p : posts) byId.put(p.id(), p);
        Map<UUID, float[]> vectors = new HashMap<>();
        for (Post p : posts) if (p.vec() != null) vectors.put(p.id(), p.vec());

        Map<UUID, List<Event>> eventsByUser = new HashMap<>();
        for (Event e : d.events) eventsByUser.computeIfAbsent(e.user(), k -> new ArrayList<>()).add(e);

        LocalDateTime first = d.events.get(0).at();
        LocalDateTime last = d.events.get(d.events.size() - 1).at();
        List<Case> cases = new ArrayList<>();

        for (LocalDateTime t = first.plusDays(14); !t.plusDays(horizonDays).isAfter(last); t = t.plusDays(stepDays)) {
            final LocalDateTime T = t;
            LocalDateTime end = T.plusDays(horizonDays);

            // Trạng thái tại T
            Map<UUID, long[]> counts = new HashMap<>(); // post -> {thích, bình luận, chia sẻ}
            List<ItemCollaborativeFilter.Interaction> dataT = new ArrayList<>();
            for (Event e : d.events) {
                if (e.at().isAfter(T)) break;
                long[] c = counts.computeIfAbsent(e.post(), k -> new long[3]);
                c[e.weight() == FeedDataset.W_REACTION ? 0 : e.weight() == FeedDataset.W_COMMENT ? 1 : 2]++;
                if (!e.at().isBefore(T.minusDays(60))) {
                    dataT.add(new ItemCollaborativeFilter.Interaction(e.user(), e.post(), e.weight(), e.at()));
                }
            }
            Map<UUID, Set<UUID>> friends = new HashMap<>(), following = new HashMap<>();
            for (FeedDataset.Edge e : d.edges) {
                if (e.at().isAfter(T)) continue;
                if (e.friend()) {
                    friends.computeIfAbsent(e.a(), k -> new HashSet<>()).add(e.b());
                    friends.computeIfAbsent(e.b(), k -> new HashSet<>()).add(e.a());
                } else {
                    following.computeIfAbsent(e.a(), k -> new HashSet<>()).add(e.b());
                }
            }
            Map<UUID, Set<UUID>> groupsOf = new HashMap<>();
            for (FeedDataset.Member m : d.members) {
                if (!m.at().isAfter(T)) groupsOf.computeIfAbsent(m.user(), k -> new HashSet<>()).add(m.group());
            }
            List<Post> existing = posts.stream().filter(p -> !p.at().isAfter(T)).toList();

            Set<UUID> viewers = new HashSet<>();
            for (Event e : d.events) if (e.at().isAfter(T) && !e.at().isAfter(end)) viewers.add(e.user());

            for (UUID viewer : viewers) {
                Set<UUID> myGroups = groupsOf.getOrDefault(viewer, Set.of());
                List<Event> mine = eventsByUser.getOrDefault(viewer, List.of());
                Set<UUID> seen = new HashSet<>();
                Map<UUID, Integer> authorTouches = new HashMap<>();
                int recent = 0;
                for (Event e : mine) {
                    if (e.at().isAfter(T)) break;
                    seen.add(e.post());
                    if (!e.at().isBefore(T.minusDays(60))) recent++;
                    Post tp = byId.get(e.post());
                    if (tp != null && e.at().isAfter(T.minusDays(30))) authorTouches.merge(tp.author(), 1, Integer::sum);
                }

                // Ứng viên giống FeedRankingService.selectCandidates
                List<Post> usable = List.of();
                for (int days : new int[]{14, 60, 365}) {
                    LocalDateTime from = T.minusDays(days);
                    List<Post> window = new ArrayList<>();
                    for (int i = existing.size() - 1; i >= 0 && window.size() < CANDIDATE_LIMIT; i--) {
                        Post p = existing.get(i);
                        if (p.at().isBefore(from)) break;
                        window.add(p);
                    }
                    usable = window.stream().filter(p -> visible(p, viewer, myGroups) && !seen.contains(p.id())).toList();
                    if (usable.size() >= MIN_USABLE) break;
                }
                if (usable.size() < minCandidates) continue;

                Map<UUID, Integer> grades = new HashMap<>();
                Set<UUID> candIds = new HashSet<>();
                for (Post p : usable) candIds.add(p.id());
                for (Event e : mine) {
                    if (!e.at().isAfter(T) || e.at().isAfter(end) || !candIds.contains(e.post())) continue;
                    grades.merge(e.post(), (int) e.weight(), Math::max);
                }
                if (grades.isEmpty()) continue;

                List<UUID> ids = usable.stream().map(Post::id).toList();
                Map<UUID, Double> cf = ItemCollaborativeFilter.score(viewer, ids, dataT, T);
                Map<UUID, Double> content = contentBoosts(viewer, usable, dataT, T, vectors);

                List<Cand> cands = new ArrayList<>(usable.size());
                for (Post p : usable) {
                    long[] c = counts.getOrDefault(p.id(), new long[3]);
                    long shares = c[2];
                    Signals s = new Signals(
                            Duration.between(p.at(), T).toMinutes() / 60.0, c[0], c[1], shares, p.media(), p.length(), false,
                            friends.getOrDefault(viewer, Set.of()).contains(p.author()),
                            following.getOrDefault(viewer, Set.of()).contains(p.author()),
                            p.group() != null && myGroups.contains(p.group()),
                            authorTouches.getOrDefault(p.author(), 0), p.pinned(), 0.0, null,
                            cf.getOrDefault(p.id(), 0.0), content.getOrDefault(p.id(), 0.0));
                    cands.add(new Cand(p.id(), p.author(), s, p.vec()));
                }
                cases.add(new Case(viewer, T, recent >= WARM_MIN_EVENTS, cands, grades));
            }
        }
        return cases;
    }

    /** Bài công khai ngoài nhóm, hoặc bài của nhóm người xem đã tham gia (bảng tin chính); bài của chính mình bị loại. */
    static boolean visible(Post p, UUID viewer, Set<UUID> myGroups) {
        if (p.author().equals(viewer)) return false;
        if (p.group() != null) return myGroups.contains(p.group());
        return "PUBLIC".equals(p.privacy());
    }

    /** Giống FeedRankingService.contentBoosts nhưng độ giống tính trực tiếp bằng cosine. */
    static Map<UUID, Double> contentBoosts(UUID viewer, List<Post> candidates,
                                           List<ItemCollaborativeFilter.Interaction> data, LocalDateTime now,
                                           Map<UUID, float[]> vectors) {
        List<UserInterestProfile.Weighted> items = UserInterestProfile.aggregate(viewer, data, now);
        if (items.size() < UserInterestProfile.MIN_ITEMS) return Map.of();
        var profile = UserInterestProfile.centroid(items, vectors);
        if (profile.isEmpty()) return Map.of();
        float[] c = profile.get();
        Map<UUID, Double> out = new HashMap<>();
        for (Post p : candidates) {
            if (p.vec() == null || p.vec().length != c.length) continue;
            double b = UserInterestProfile.boost(cosine(p.vec(), c));
            if (b > 0) out.put(p.id(), b);
        }
        return out;
    }

    public static double cosine(float[] a, float[] b) {
        double dot = 0, na = 0, nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        return na == 0 || nb == 0 ? 0 : dot / Math.sqrt(na * nb);
    }
}
