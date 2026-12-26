package iuh.fit.postservice.application.service.ranking.eval;

import iuh.fit.postservice.application.service.ranking.FeedWeights;
import iuh.fit.postservice.application.service.ranking.eval.FeedExperiment.Interval;
import iuh.fit.postservice.application.service.ranking.eval.FeedExperiment.Ranker;
import iuh.fit.postservice.application.service.ranking.eval.FeedReplay.Case;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static iuh.fit.postservice.application.service.ranking.eval.FeedExperiment.*;

/**
 * Thí nghiệm: các trọng số hiện tại của bảng tin có đáng tin không? Phát lại lịch sử thật, rồi (1) so với các cách xếp hạng đơn giản,
 * (2) tắt từng thành phần (ablation), (3) đổi từng trọng số lên/xuống (độ nhạy), (4) cho bộ tìm kiếm theo toạ độ thử tìm bộ tốt hơn
 * và chấm trên người dùng CHƯA từng dùng để tìm (kiểm định chéo theo người dùng). Mọi so sánh đều có khoảng tin cậy 95% bootstrap
 * theo người dùng. Xem {@code tools/feed-eval/README.md}.
 */
public final class FeedWeightExperiment {

    static final int BOOT = 2000;
    static final int STEP_DAYS = 3;
    static final int MIN_CANDIDATES = 20;
    static final int FOLDS = 5;
    static final double L2 = 0.01;

    private final StringBuilder out = new StringBuilder();
    private final FeedWeights base = FeedWeights.DEFAULT;

    public static void main(String[] args) throws IOException {
        Path data = Path.of(args[0]);
        Path report = Path.of(args.length > 1 ? args[1] : "feed_weight_report.md");
        String text = new FeedWeightExperiment().run(FeedDataset.load(data), 7);
        Files.createDirectories(report.toAbsolutePath().getParent());
        Files.writeString(report, text);
        System.out.println(text);
    }

    private void p(String s) {
        out.append(s).append('\n');
    }

    private static String f(double v) {
        return String.format(Locale.ROOT, "%.4f", v);
    }

    private static String ci(Interval i) {
        return String.format(Locale.ROOT, "%.4f [%.4f; %.4f]", i.mean(), i.lo(), i.hi());
    }

    private static String diff(Interval i) {
        return String.format(Locale.ROOT, "%+.4f [%+.4f; %+.4f]%s", i.mean(), i.lo(), i.hi(), i.significant() ? " *" : "");
    }

    public String run(FeedDataset d, int horizonDays) {
        List<Case> cases = FeedReplay.build(d, STEP_DAYS, horizonDays, MIN_CANDIDATES);
        List<Case> warm = filter(cases, Case::warm), cold = filter(cases, c -> !c.warm());
        p("# Thí nghiệm trọng số bảng tin (offline replay)\n");
        p("Dữ liệu: " + d.posts.size() + " bài, " + d.events.size() + " tương tác (thích / bình luận / chia sẻ), "
                + d.edges.size() + " quan hệ, " + d.members.size() + " thành viên nhóm. Tương tác thuộc về "
                + cases.stream().map(Case::viewer).distinct().count() + " người xem có ít nhất một ca.");
        p("Cách dựng ca: cứ " + STEP_DAYS + " ngày đặt một thời điểm T; với mỗi người sẽ tương tác trong " + horizonDays
                + " ngày tới, dựng lại bảng tin tại T (ứng viên, bạn bè, nhóm, số thích tại T, CF, hồ sơ sở thích), "
                + "đáp án = bài họ thật sự thích (1) / bình luận (2) / chia sẻ (3) sau T.");
        p("Số ca: **" + cases.size() + "** (người dùng \"ấm\" >= " + FeedReplay.WARM_MIN_EVENTS + " tương tác trong 60 ngày: "
                + warm.size() + "; \"lạnh\": " + cold.size() + "). Trung bình " + String.format(Locale.ROOT, "%.0f",
                cases.stream().mapToInt(c -> c.cands().size()).average().orElse(0)) + " ứng viên và "
                + String.format(Locale.ROOT, "%.1f", cases.stream().mapToInt(c -> c.grades().size()).average().orElse(0))
                + " bài đáp án mỗi ca.\n");
        p("> Dấu `*` = khoảng tin cậy 95% (bootstrap theo người dùng, " + BOOT + " lần) của hiệu so với cấu hình hiện tại KHÔNG chứa 0.\n"
                + "> **Giới hạn trung thực:** (a) đáp án là hành vi đã ghi lại, mà bảng tin cũ đã quyết định người dùng nhìn thấy gì (exposure bias); "
                + "(b) dữ liệu cỡ demo, ít người dùng nên khoảng tin cậy rộng; (c) không đo được boost theo chủ đề vừa tìm, điểm bài của chính mình "
                + "và điểm uy tín tác giả. Kết quả là bằng chứng so sánh tương đối giữa các cấu hình, không phải chứng minh tối ưu tuyệt đối.\n");
        if (cases.size() < 30) {
            p("**Quá ít ca để kết luận.**");
            return out.toString();
        }

        coverage(cases);
        FeedWeights w0 = base;
        Ranker current = full(w0);
        double[][] mCur = evaluate(cases, current);
        double[] curNdcg = column(mCur, 0);

        baselines(cases, warm, cold, current);
        ablation(cases, warm, curNdcg, mCur);
        sensitivity(cases, curNdcg);
        diversity(cases);
        tuning(cases, curNdcg);
        horizons(d);
        return out.toString();
    }

    // ---------- 0. Tín hiệu nào có mặt trong dữ liệu ----------

    private void coverage(List<Case> cases) {
        long n = 0, friend = 0, followOnly = 0, group = 0, history = 0, cf = 0, content = 0, media = 0;
        for (Case c : cases) {
            for (FeedReplay.Cand x : c.cands()) {
                var s = x.signals();
                n++;
                if (s.fromFriend()) friend++;
                else if (s.fromFollowing()) followOnly++;
                if (s.fromMemberGroup()) group++;
                if (s.interactionsWithAuthor30d() > 0) history++;
                if (s.cfScore() > 0) cf++;
                if (s.contentBoost() > 0) content++;
                if (s.hasMedia()) media++;
            }
        }
        p("## 0. Tín hiệu nào thật sự có mặt trong dữ liệu (tỉ lệ bài ứng viên)\n");
        p("Một trọng số chỉ đo được khi tín hiệu của nó xuất hiện đủ nhiều và đủ khác nhau giữa các bài. Bảng này giải thích vì sao có trọng số cho kết quả \"không phân biệt được\" ở các mục sau.\n");
        p("| Tín hiệu | Tỉ lệ ứng viên có tín hiệu |");
        p("|:---|--:|");
        String[][] rows = {{"Tác giả là bạn bè", pct(friend, n)}, {"Tác giả chỉ được theo dõi (không phải bạn)", pct(followOnly, n)},
                {"Bài trong nhóm mình tham gia", pct(group, n)}, {"Đã tương tác với tác giả trong 30 ngày", pct(history, n)},
                {"Có điểm lọc cộng tác (CF > 0)", pct(cf, n)}, {"Có điểm hồ sơ sở thích (> 0)", pct(content, n)}, {"Có ảnh / video", pct(media, n)}};
        for (String[] r : rows) p("| " + r[0] + " | " + r[1] + " |");
        p("");
    }

    private static String pct(long a, long n) {
        return String.format(Locale.ROOT, "%.1f%%", n == 0 ? 0 : 100.0 * a / n);
    }

    // ---------- 1. So với cách xếp hạng đơn giản ----------

    private void baselines(List<Case> all, List<Case> warm, List<Case> cold, Ranker current) {
        p("## 1. Hệ thống hiện tại so với các cách xếp hạng đơn giản\n");
        Map<String, Object[]> rankers = new LinkedHashMap<>();
        rankers.put("Ngẫu nhiên (trung bình 20 lần)", new Object[]{null});
        rankers.put("Mới nhất trước", new Object[]{newest()});
        rankers.put("Nhiều tương tác nhất", new Object[]{popular()});
        rankers.put("Nổi bật (HN gravity)", new Object[]{trending()});
        rankers.put("**Hiện tại (đầy đủ)**", new Object[]{current});
        for (var seg : List.of(Map.entry("Tất cả các ca", all), Map.entry("Người dùng ấm", warm), Map.entry("Người dùng lạnh", cold))) {
            if (seg.getValue().size() < 10) continue;
            p("### " + seg.getKey() + " (" + seg.getValue().size() + " ca)\n");
            p("| Cách xếp hạng | NDCG@10 [CI 95%] | Recall@10 | HitRate@10 | MRR | Hiện tại − cách này (NDCG@10) |");
            p("|:---|:---|--:|--:|--:|:---|");
            double[][] mc = evaluate(seg.getValue(), current);
            for (var e : rankers.entrySet()) {
                Ranker r = (Ranker) e.getValue()[0];
                double[][] m = r == null ? evaluateRandom(seg.getValue(), 20) : evaluate(seg.getValue(), r);
                Interval self = bootstrap(seg.getValue(), column(m, 0), BOOT, 11);
                Interval d = pairedDiff(seg.getValue(), column(m, 0), column(mc, 0), BOOT, 12);
                p("| " + e.getKey() + " | " + ci(self) + " | " + f(mean(column(m, 1))) + " | " + f(mean(column(m, 2))) + " | "
                        + f(mean(column(m, 3))) + " | " + (e.getKey().startsWith("**") ? "—" : diff(d)) + " |");
            }
            p("");
        }
    }

    // ---------- 2. Tắt từng thành phần ----------

    private void ablation(List<Case> all, List<Case> warm, double[] curNdcg, double[][] mCur) {
        p("## 2. Tắt từng thành phần (ablation)\n");
        p("Câu hỏi: thành phần này có thật sự đóng góp không? Δ < 0 và có `*` nghĩa là bỏ nó làm kết quả TỆ đi (thành phần có ích); "
                + "Δ > 0 có `*` nghĩa là bỏ nó làm kết quả TỐT hơn (thành phần có hại); không có `*` = không phân biệt được với nhiễu.\n");
        Map<String, FeedWeights> v = new LinkedHashMap<>();
        FeedWeights b = base;
        v.put("Bỏ điểm bạn bè (3.0 → 0)", b.with(0, 0));
        v.put("Bỏ điểm đang theo dõi (2.0 → 0)", b.with(1, 0));
        v.put("Bỏ điểm nhóm đã tham gia (1.5 → 0)", b.with(2, 0));
        v.put("Bỏ lịch sử tương tác với tác giả", b.with(3, 0));
        v.put("Bỏ toàn bộ tín hiệu xã hội", b.with(0, 0).with(1, 0).with(2, 0).with(3, 0));
        v.put("Bỏ lọc cộng tác CF (2.5 → 0)", b.with(5, 0));
        v.put("Bỏ hồ sơ sở thích (2.0 → 0)", b.with(6, 0));
        v.put("Bỏ cả CF và hồ sơ sở thích", b.with(5, 0).with(6, 0));
        v.put("Bỏ mức tương tác (0.6 → 0)", b.with(7, 0));
        v.put("Bỏ suy giảm theo độ mới (sàn 1.0)", b.with(10, 1.0));
        v.put("Bỏ thưởng chất lượng (media, bài dài)", b.with(11, 0).with(12, 0));
        v.put("Bỏ MMR (λ = 1)", b.with(13, 1.0));
        p("| Phiên bản | NDCG@10 [CI 95%] | Δ so với hiện tại (tất cả) | Δ (người dùng ấm) |");
        p("|:---|:---|:---|:---|");
        p("| **Hiện tại** | " + ci(bootstrap(all, curNdcg, BOOT, 21)) + " | — | — |");
        List<Integer> warmIdx = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) if (all.get(i).warm()) warmIdx.add(i);
        for (var e : v.entrySet()) {
            double[][] m = evaluate(all, full(e.getValue()));
            double[] n = column(m, 0);
            Interval d = pairedDiff(all, curNdcg, n, BOOT, 22);
            String dw = "—";
            if (warm.size() >= 10) {
                double[] a = new double[warmIdx.size()], c = new double[warmIdx.size()];
                for (int i = 0; i < a.length; i++) { a[i] = curNdcg[warmIdx.get(i)]; c[i] = n[warmIdx.get(i)]; }
                dw = diff(pairedDiff(warm, a, c, BOOT, 23));
            }
            p("| " + e.getKey() + " | " + ci(bootstrap(all, n, BOOT, 21)) + " | " + diff(d) + " | " + dw + " |");
        }
        p("");
    }

    // ---------- 3. Độ nhạy từng trọng số ----------

    private void sensitivity(List<Case> all, double[] curNdcg) {
        p("## 3. Độ nhạy: đổi từng trọng số một (các trọng số khác giữ nguyên)\n");
        p("Mỗi ô là Δ NDCG@10 so với cấu hình hiện tại (kèm khoảng tin cậy 95%). Nếu trọng số hiện tại \"tối ưu\" thì không có ô nào "
                + "dương có `*`; các ô gần 0 nghĩa là kết quả không nhạy với trọng số đó (chọn giá trị nào cũng như nhau, nên khó biện hộ một con số cụ thể).\n");
        double[] mults = {0.5, 0.75, 1.25, 1.5, 2.0};
        p("| Tham số (mặc định) | ×0.5 | ×0.75 | ×1.25 | ×1.5 | ×2 |");
        p("|:---|:---|:---|:---|:---|:---|");
        List<String> improvements = new ArrayList<>();
        double[] w0 = base.toArray();
        for (int i = 0; i < FeedExperiment.TUNABLE; i++) {
            StringBuilder row = new StringBuilder("| " + FeedWeights.NAMES[i] + " (" + trim(w0[i]) + ") |");
            for (double mult : mults) {
                double val = clamp(i, w0[i] * mult);
                if (val == w0[i]) { row.append(" (chạm giới hạn) |"); continue; }
                double[] n = column(evaluate(all, full(base.with(i, val))), 0);
                Interval d = pairedDiff(all, curNdcg, n, BOOT, 31 + i);
                row.append(' ').append(diff(d)).append(" |");
                if (d.significant() && d.mean() > 0) improvements.add(FeedWeights.NAMES[i] + " = " + trim(val) + " (" + diff(d) + ")");
            }
            p(row.toString());
        }
        p("");
        if (improvements.isEmpty()) {
            p("**Kết quả:** không có thay đổi một trọng số nào cho NDCG@10 cao hơn có ý nghĩa thống kê so với cấu hình hiện tại.\n");
        } else {
            p("**Kết quả:** các thay đổi một trọng số sau cho NDCG@10 cao hơn có ý nghĩa (chưa hiệu chỉnh cho việc thử nhiều lần):");
            improvements.forEach(s -> p("- " + s));
            p("");
        }
    }

    // ---------- 4. Đa dạng hoá ----------

    private void diversity(List<Case> all) {
        p("## 4. MMR: đánh đổi giữa độ chính xác và độ đa dạng\n");
        p("λ = 1 là không đa dạng hoá. Độ đa dạng (ILD@10) = 1 − cosine trung bình giữa mọi cặp bài trong top 10. "
                + "Hai thước đo kéo ngược nhau nên λ không có \"tối ưu\" duy nhất, đây là một lựa chọn sản phẩm.\n");
        p("| λ | NDCG@10 | ILD@10 | Số tác giả khác nhau trong top 10 |");
        p("|--:|--:|--:|--:|");
        for (double lam : new double[]{1.0, 0.9, 0.8, 0.7, 0.6, 0.5, 0.4}) {
            Ranker r = full(base.with(13, lam));
            double nd = 0, ild = 0, au = 0;
            int nIld = 0;
            for (Case c : all) {
                List<UUID> ranked = r.rank(c);
                nd += metrics(c, ranked)[0];
                double x = intraListDiversity(c, ranked, 10);
                if (!Double.isNaN(x)) { ild += x; nIld++; }
                au += distinctAuthors(c, ranked, 10);
            }
            p("| " + trim(lam) + (lam == base.mmrLambda() ? " (hiện tại)" : "") + " | " + f(nd / all.size()) + " | "
                    + f(nIld == 0 ? 0 : ild / nIld) + " | " + String.format(Locale.ROOT, "%.2f", au / all.size()) + " |");
        }
        p("");
    }

    // ---------- 5. Học trọng số + kiểm định chéo ----------

    private void tuning(List<Case> all, double[] curNdcg) {
        p("## 5. Bộ tìm kiếm trọng số (coordinate ascent) và kiểm định chéo theo người dùng\n");
        p("Tìm 13 tham số chấm điểm bằng cách tối đa hoá NDCG@10 trên các ca huấn luyện (có điều chuẩn L2 = " + L2
                + " kéo về mặc định), rồi chấm bộ tìm được trên những người dùng KHÔNG tham gia huấn luyện (" + FOLDS + "-fold theo người dùng).\n");
        List<UUID> users = new ArrayList<>(new TreeSet<>(all.stream().map(Case::viewer).toList()));
        Collections.shuffle(users, new Random(2026));
        int[] foldOf = new int[all.size()];
        Map<UUID, Integer> userFold = new java.util.HashMap<>();
        for (int i = 0; i < users.size(); i++) userFold.put(users.get(i), i % FOLDS);
        for (int i = 0; i < all.size(); i++) foldOf[i] = userFold.get(all.get(i).viewer());

        double[] heldDefault = new double[all.size()], heldTuned = new double[all.size()];
        for (int fold = 0; fold < FOLDS; fold++) {
            List<Case> train = new ArrayList<>(), test = new ArrayList<>();
            List<Integer> testIdx = new ArrayList<>();
            for (int i = 0; i < all.size(); i++) {
                if (foldOf[i] == fold) { test.add(all.get(i)); testIdx.add(i); } else train.add(all.get(i));
            }
            if (test.isEmpty() || train.isEmpty()) continue;
            FeedWeights tuned = FeedExperiment.tune(train, base, L2);
            double[][] md = evaluate(test, full(base)), mt = evaluate(test, full(tuned));
            for (int k = 0; k < testIdx.size(); k++) {
                heldDefault[testIdx.get(k)] = md[k][0];
                heldTuned[testIdx.get(k)] = mt[k][0];
            }
        }
        Interval dHeld = pairedDiff(all, heldDefault, heldTuned, BOOT, 41);
        p("| | NDCG@10 trên người dùng chưa thấy khi học [CI 95%] |");
        p("|:---|:---|");
        p("| Trọng số hiện tại | " + ci(bootstrap(all, heldDefault, BOOT, 42)) + " |");
        p("| Trọng số do bộ tìm kiếm học (mỗi fold một bộ) | " + ci(bootstrap(all, heldTuned, BOOT, 43)) + " |");
        p("| Hiệu (học − hiện tại) | " + diff(dHeld) + " |\n");

        FeedWeights all2 = FeedExperiment.tune(all, base, L2);
        double[] inSample = column(evaluate(all, full(all2)), 0);
        Interval dIn = pairedDiff(all, curNdcg, inSample, BOOT, 44);
        p("Bộ tìm được khi học trên TOÀN BỘ dữ liệu (chỉ để xem hướng thay đổi; điểm này là trong mẫu nên lạc quan, không dùng làm bằng chứng): "
                + "Δ NDCG@10 trong mẫu = " + diff(dIn) + "\n");
        p("| Tham số | Hiện tại | Bộ tìm được | Thay đổi |");
        p("|:---|--:|--:|--:|");
        double[] a = base.toArray(), b = all2.toArray();
        for (int i = 0; i < FeedExperiment.TUNABLE; i++) {
            p("| " + FeedWeights.NAMES[i] + " | " + trim(a[i]) + " | " + trim(b[i]) + " | "
                    + String.format(Locale.ROOT, "%+.0f%%", a[i] == 0 ? 0 : (b[i] / a[i] - 1) * 100) + " |");
        }
        p("");
        String verdict;
        if (dHeld.significant() && dHeld.mean() > 0) {
            verdict = "Bộ học được tốt hơn trọng số hiện tại một cách có ý nghĩa trên người dùng chưa thấy: **trọng số hiện tại KHÔNG tối ưu** theo dữ liệu này.";
        } else if (dHeld.significant()) {
            verdict = "Bộ học được TỆ hơn trọng số hiện tại trên người dùng chưa thấy (học thuộc): không có bằng chứng để đổi trọng số.";
        } else {
            verdict = "Không phân biệt được bộ học được với trọng số hiện tại trên người dùng chưa thấy (khoảng tin cậy chứa 0): "
                    + "dữ liệu này không đủ để chứng minh trọng số hiện tại là sai, cũng không đủ để chứng minh nó tối ưu.";
        }
        p("**Kết luận kiểm định chéo:** " + verdict + "\n");
    }

    // ---------- 6. Độ vững theo cửa sổ đáp án ----------

    private void horizons(FeedDataset d) {
        p("## 6. Độ vững: đổi cửa sổ \"đáp án\" (tương tác trong bao nhiêu ngày sau T)\n");
        p("| Cửa sổ | Số ca | Ngẫu nhiên | Mới nhất | Nhiều tương tác | Hiện tại | Hiện tại − tốt nhất trong ba cách đơn giản |");
        p("|--:|--:|--:|--:|--:|--:|:---|");
        for (int h : new int[]{3, 7, 14}) {
            List<Case> cs = FeedReplay.build(d, STEP_DAYS, h, MIN_CANDIDATES);
            if (cs.size() < 30) { p("| " + h + " ngày | " + cs.size() + " | (quá ít ca) | | | | |"); continue; }
            double[][] r = evaluateRandom(cs, 20), n = evaluate(cs, newest()), pop = evaluate(cs, popular()), cur = evaluate(cs, full(base));
            double[] best = mean(column(n, 0)) >= mean(column(pop, 0)) ? column(n, 0) : column(pop, 0);
            if (mean(column(r, 0)) > mean(best)) best = column(r, 0);
            p("| " + h + " ngày | " + cs.size() + " | " + f(mean(column(r, 0))) + " | " + f(mean(column(n, 0))) + " | "
                    + f(mean(column(pop, 0))) + " | " + f(mean(column(cur, 0))) + " | " + diff(pairedDiff(cs, best, column(cur, 0), BOOT, 51 + h)) + " |");
        }
        p("");
    }

    private static String trim(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.format(Locale.ROOT, "%.3g", v);
    }
}
