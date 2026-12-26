package iuh.fit.postservice.application.service.ranking.eval;

import iuh.fit.postservice.application.service.ranking.FeedWeights;
import iuh.fit.postservice.application.service.ranking.MmrReranker;
import iuh.fit.postservice.application.service.ranking.PostRelevanceScorer;
import iuh.fit.postservice.application.service.ranking.PostRelevanceScorer.Item;
import iuh.fit.postservice.application.service.ranking.PostRelevanceScorer.Mode;
import iuh.fit.postservice.application.service.ranking.eval.FeedReplay.Case;
import iuh.fit.postservice.application.service.ranking.eval.FeedReplay.Cand;
import iuh.fit.postservice.application.service.search.eval.RankingMetrics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/** Các cách xếp hạng cần so sánh, thước đo và thống kê (bootstrap theo người dùng) cho thí nghiệm trọng số bảng tin. */
public final class FeedExperiment {

    public static final int K = 10;
    public static final int LIST = 50;
    public static final int MMR_POOL = 120;
    /** Thứ tự cột trong ma trận kết quả từng ca. */
    public static final String[] METRICS = {"NDCG@10", "Recall@10", "HitRate@10", "MRR", "Precision@10"};

    private FeedExperiment() {
    }

    /** Một cách xếp hạng: trả về tối đa {@link #LIST} mã bài theo thứ tự hiển thị. */
    @FunctionalInterface
    public interface Ranker {
        List<UUID> rank(Case c);
    }

    // ---------- Các cách xếp hạng ----------

    private static Item score(Cand c, FeedWeights w) {
        return new Item(c.postId(), c.author(), PostRelevanceScorer.score(Mode.RELEVANCE, c.signals(), w).score(), "");
    }

    private static List<Item> scoredSorted(Case c, FeedWeights w) {
        List<Item> items = new ArrayList<>(c.cands().size());
        for (Cand cand : c.cands()) items.add(score(cand, w));
        items.sort(Comparator.comparingDouble(Item::score).reversed()); // sắp ổn định: hoà thì bài mới hơn trước
        return items;
    }

    /** Chỉ điểm số, không đa dạng hoá: dùng để tìm trọng số cho nhanh. */
    public static Ranker scoreOnly(FeedWeights w) {
        return c -> scoredSorted(c, w).stream().limit(LIST).map(Item::postId).toList();
    }

    /** Toàn bộ đường ống thật: chấm điểm → MMR cho 120 bài đầu (λ và phạt tác giả theo {@code w}). */
    public static Ranker full(FeedWeights w) {
        return c -> {
            List<Item> sorted = scoredSorted(c, w);
            List<Item> head = sorted.subList(0, Math.min(sorted.size(), MMR_POOL));
            Map<UUID, float[]> vec = new HashMap<>();
            for (Cand cand : c.cands()) if (cand.vec() != null) vec.put(cand.postId(), cand.vec());
            return MmrReranker.rerank(head, vec, w.mmrLambda(), LIST).stream().map(Item::postId).toList();
        };
    }

    public static Ranker newest() {
        return c -> c.cands().stream().limit(LIST).map(Cand::postId).toList();
    }

    public static Ranker popular() {
        return c -> c.cands().stream()
                .sorted(Comparator.comparingDouble((Cand x) -> PostRelevanceScorer.engagement(
                        x.signals().likes(), x.signals().comments(), x.signals().shares())).reversed())
                .limit(LIST).map(Cand::postId).toList();
    }

    /** Chế độ "Nổi bật" của hệ thống (độ tương tác / tuổi^1.3). */
    public static Ranker trending() {
        return c -> c.cands().stream()
                .sorted(Comparator.comparingDouble((Cand x) -> PostRelevanceScorer.score(Mode.TRENDING, x.signals()).score()).reversed())
                .limit(LIST).map(Cand::postId).toList();
    }

    public static Ranker random(long seed) {
        return c -> {
            List<UUID> ids = new ArrayList<>(c.cands().stream().map(Cand::postId).toList());
            java.util.Collections.shuffle(ids, new Random(seed * 1_000_003L + c.viewer().hashCode() * 31L + c.at().hashCode()));
            return ids.subList(0, Math.min(LIST, ids.size()));
        };
    }

    // ---------- Thước đo ----------

    public static double[] metrics(Case c, List<UUID> ranked) {
        double p = RankingMetrics.precisionAtK(ranked, c.grades(), K);
        return new double[]{RankingMetrics.ndcgAtK(ranked, c.grades(), K), RankingMetrics.recallAtK(ranked, c.grades(), K),
                p > 0 ? 1 : 0, RankingMetrics.reciprocalRank(ranked, c.grades()), p};
    }

    /** Ma trận [ca][thước đo]. */
    public static double[][] evaluate(List<Case> cases, Ranker r) {
        double[][] m = new double[cases.size()][];
        for (int i = 0; i < m.length; i++) m[i] = metrics(cases.get(i), r.rank(cases.get(i)));
        return m;
    }

    /** Trung bình của nhiều lần chạy ngẫu nhiên (để so với xếp hạng ngẫu nhiên một cách ổn định). */
    public static double[][] evaluateRandom(List<Case> cases, int reps) {
        double[][] sum = new double[cases.size()][METRICS.length];
        for (int rep = 0; rep < reps; rep++) {
            double[][] m = evaluate(cases, random(rep + 1));
            for (int i = 0; i < m.length; i++) for (int j = 0; j < METRICS.length; j++) sum[i][j] += m[i][j] / reps;
        }
        return sum;
    }

    public static double[] column(double[][] m, int metric) {
        double[] out = new double[m.length];
        for (int i = 0; i < m.length; i++) out[i] = m[i][metric];
        return out;
    }

    public static double mean(double[] v) {
        if (v.length == 0) return 0;
        double s = 0;
        for (double x : v) s += x;
        return s / v.length;
    }

    /** Độ đa dạng nội dung của top-k: 1 − cosine trung bình giữa mọi cặp (càng cao càng đa dạng). */
    public static double intraListDiversity(Case c, List<UUID> ranked, int k) {
        Map<UUID, float[]> vec = new HashMap<>();
        for (Cand cand : c.cands()) if (cand.vec() != null) vec.put(cand.postId(), cand.vec());
        List<float[]> top = new ArrayList<>();
        for (UUID id : ranked.subList(0, Math.min(k, ranked.size()))) if (vec.get(id) != null) top.add(vec.get(id));
        if (top.size() < 2) return Double.NaN;
        double s = 0;
        int n = 0;
        for (int i = 0; i < top.size(); i++) for (int j = i + 1; j < top.size(); j++) { s += 1 - FeedReplay.cosine(top.get(i), top.get(j)); n++; }
        return s / n;
    }

    public static double distinctAuthors(Case c, List<UUID> ranked, int k) {
        Map<UUID, UUID> author = new HashMap<>();
        for (Cand cand : c.cands()) author.put(cand.postId(), cand.author());
        Set<UUID> s = new HashSet<>();
        for (UUID id : ranked.subList(0, Math.min(k, ranked.size()))) s.add(author.get(id));
        return s.size();
    }

    // ---------- Thống kê: bootstrap theo người dùng ----------

    public record Interval(double mean, double lo, double hi) {
        /** Khoảng tin cậy không chứa 0 (dùng cho hiệu hai phương án). */
        public boolean significant() {
            return lo > 0 || hi < 0;
        }
    }

    /**
     * Bootstrap theo cụm: rút lại NGƯỜI DÙNG (không phải từng ca) có hoàn lại, vì các ca của cùng một người tương quan với nhau.
     * Trả về trung bình theo ca và khoảng tin cậy 95% theo phân vị.
     */
    public static Interval bootstrap(List<Case> cases, double[] values, int reps, long seed) {
        Map<UUID, double[]> perUser = new HashMap<>(); // {tổng, số ca}
        for (int i = 0; i < values.length; i++) {
            double[] a = perUser.computeIfAbsent(cases.get(i).viewer(), k -> new double[2]);
            a[0] += values[i];
            a[1] += 1;
        }
        List<double[]> users = new ArrayList<>(perUser.values());
        double total = 0, n = 0;
        for (double[] u : users) { total += u[0]; n += u[1]; }
        double[] boots = new double[reps];
        Random rnd = new Random(seed);
        for (int b = 0; b < reps; b++) {
            double s = 0, m = 0;
            for (int i = 0; i < users.size(); i++) {
                double[] u = users.get(rnd.nextInt(users.size()));
                s += u[0];
                m += u[1];
            }
            boots[b] = m == 0 ? 0 : s / m;
        }
        java.util.Arrays.sort(boots);
        return new Interval(n == 0 ? 0 : total / n, boots[(int) (0.025 * reps)], boots[Math.min(reps - 1, (int) (0.975 * reps))]);
    }

    /** Khoảng tin cậy của hiệu (b − a) ghép cặp theo từng ca. */
    public static Interval pairedDiff(List<Case> cases, double[] a, double[] b, int reps, long seed) {
        double[] d = new double[a.length];
        for (int i = 0; i < d.length; i++) d[i] = b[i] - a[i];
        return bootstrap(cases, d, reps, seed);
    }

    public static List<Case> filter(List<Case> cases, java.util.function.Predicate<Case> p) {
        return cases.stream().filter(p).toList();
    }

    // ---------- Tìm trọng số (tìm kiếm theo toạ độ, giống SearchWeightTuner) ----------

    /** Số tham số được tìm: mười ba tham số chấm điểm đầu tiên (hai tham số đa dạng hoá không ảnh hưởng điểm gốc). */
    public static final int TUNABLE = 13;
    private static final double[] STEPS = {0.50, 0.25, 0.12, 0.06};
    private static final int MAX_SWEEPS = 8;

    public static double objective(List<Case> cases, FeedWeights w, FeedWeights w0, double l2) {
        double[][] m = evaluate(cases, scoreOnly(w));
        double ndcg = mean(column(m, 0));
        double[] a = w.toArray(), b = w0.toArray();
        double pen = 0;
        for (int i = 0; i < TUNABLE; i++) pen += Math.pow((a[i] - b[i]) / b[i], 2);
        return ndcg - l2 * pen;
    }

    /** Tìm theo toạ độ trên các ca huấn luyện; điều chuẩn L2 kéo về trọng số mặc định để tránh học thuộc. */
    public static FeedWeights tune(List<Case> train, FeedWeights start, double l2) {
        double[] cur = start.toArray();
        double[] w0 = start.toArray();
        double best = objective(train, FeedWeights.fromArray(cur), start, l2);
        for (double step : STEPS) {
            for (int sweep = 0; sweep < MAX_SWEEPS; sweep++) {
                boolean improved = false;
                for (int i = 0; i < TUNABLE; i++) {
                    for (int dir : new int[]{+1, -1}) {
                        double delta = Math.max(cur[i], 0.05 * w0[i]) * step * dir;
                        double cand = clamp(i, cur[i] + delta);
                        if (cand == cur[i]) continue;
                        double[] trial = cur.clone();
                        trial[i] = cand;
                        double v = objective(train, FeedWeights.fromArray(trial), start, l2);
                        if (v > best + 1e-9) {
                            best = v;
                            cur = trial;
                            improved = true;
                        }
                    }
                }
                if (!improved) break;
            }
        }
        return FeedWeights.fromArray(cur);
    }

    /** Giới hạn hợp lệ của từng tham số (theo thứ tự {@link FeedWeights#NAMES}). */
    public static double clamp(int index, double v) {
        double lo = 0, hi = 50;
        switch (index) {
            case 9 -> { lo = 1; hi = 24 * 30; }        // nửa đời (giờ)
            case 10 -> hi = 1;                        // sàn độ mới
            case 13, 14 -> hi = 1;                    // λ MMR, phạt tác giả
            default -> { }
        }
        return Math.min(hi, Math.max(lo, v));
    }
}
