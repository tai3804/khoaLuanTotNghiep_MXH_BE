package iuh.fit.postservice.application.service.ranking.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import iuh.fit.postservice.application.service.ranking.FeedWeights;
import iuh.fit.postservice.application.service.ranking.PostRelevanceScorer.Signals;
import iuh.fit.postservice.application.service.ranking.eval.FeedReplay.Case;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Xuất các ca đã dựng (đã ẩn danh: chỉ còn số thứ tự, không còn UUID hay nội dung) cho trang demo HTML, kèm {@code verify.json}:
 * kết quả của mã Java thật với vài bộ trọng số, để {@code verify_demo.js} chứng minh bản JavaScript trong trang demo chấm y hệt.
 */
public final class FeedDemoExporter {

    private FeedDemoExporter() {
    }

    public static void export(FeedDataset d, Path outDir) throws IOException {
        List<Case> cases = FeedReplay.build(d, FeedWeightExperiment.STEP_DAYS, 7, FeedWeightExperiment.MIN_CANDIDATES);
        ObjectMapper om = new ObjectMapper();
        ObjectNode root = om.createObjectNode();

        ArrayNode names = root.putArray("names");
        for (String n : FeedWeights.NAMES) names.add(n);
        ArrayNode defaults = root.putArray("defaults");
        for (double v : FeedWeights.DEFAULT.toArray()) defaults.add(v);

        // Chỉ mục ẩn danh
        Map<UUID, Integer> postIdx = new LinkedHashMap<>(), userIdx = new LinkedHashMap<>(), authorIdx = new LinkedHashMap<>();
        Map<UUID, float[]> vec = new HashMap<>();
        for (Case c : cases) {
            userIdx.computeIfAbsent(c.viewer(), k -> userIdx.size());
            for (FeedReplay.Cand x : c.cands()) {
                postIdx.computeIfAbsent(x.postId(), k -> postIdx.size());
                authorIdx.computeIfAbsent(x.author(), k -> authorIdx.size());
                if (x.vec() != null) vec.put(x.postId(), x.vec());
            }
        }
        int m = postIdx.size();
        UUID[] byIdx = new UUID[m];
        postIdx.forEach((id, i) -> byIdx[i] = id);

        ArrayNode hasVec = root.putArray("hasVec");
        float[][] unit = new float[m][];
        for (int i = 0; i < m; i++) {
            unit[i] = normalize(vec.get(byIdx[i]));
            hasVec.add(unit[i] == null ? 0 : 1);
        }
        // Ma trận cosine (float64, little-endian, base64): cùng phép tính với MmrReranker.dot
        ByteBuffer bb = ByteBuffer.allocate(m * m * 8).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < m; i++) {
            for (int j = 0; j < m; j++) {
                double s = 0;
                if (unit[i] != null && unit[j] != null) {
                    int len = Math.min(unit[i].length, unit[j].length);
                    for (int k = 0; k < len; k++) s += (double) unit[i][k] * unit[j][k];
                }
                bb.putDouble(s);
            }
        }
        root.put("posts", m);
        root.put("cos", Base64.getEncoder().encodeToString(bb.array()));

        ArrayNode cs = root.putArray("cases");
        for (Case c : cases) {
            ObjectNode o = cs.addObject();
            o.put("u", userIdx.get(c.viewer()));
            o.put("t", c.at().toLocalDate().toString());
            o.put("warm", c.warm() ? 1 : 0);
            ArrayNode arr = o.putArray("c");
            for (FeedReplay.Cand x : c.cands()) {
                Signals s = x.signals();
                ArrayNode r = arr.addArray();
                r.add(postIdx.get(x.postId())).add(authorIdx.get(x.author())).add(s.ageHours())
                        .add(s.likes()).add(s.comments()).add(s.shares()).add(s.hasMedia() ? 1 : 0).add(s.contentLength())
                        .add(s.fromFriend() ? 1 : 0).add(s.fromFollowing() ? 1 : 0).add(s.fromMemberGroup() ? 1 : 0)
                        .add(s.interactionsWithAuthor30d()).add(s.pinned() ? 1 : 0).add(s.cfScore()).add(s.contentBoost())
                        .add(c.grades().getOrDefault(x.postId(), 0));
            }
        }
        Files.createDirectories(outDir);
        Files.writeString(outDir.resolve("demo_data.json"), om.writeValueAsString(root));

        // Kết quả của mã Java thật, để đối chiếu với bản JS
        ObjectNode ver = om.createObjectNode();
        ArrayNode sets = ver.putArray("sets");
        List<FeedWeights> ws = new ArrayList<>();
        ws.add(FeedWeights.DEFAULT);
        Random rnd = new Random(7);
        for (int k = 0; k < 5; k++) {
            double[] a = FeedWeights.DEFAULT.toArray();
            for (int i = 0; i < a.length; i++) a[i] = FeedExperiment.clamp(i, a[i] * (0.4 + 1.6 * rnd.nextDouble()));
            ws.add(FeedWeights.fromArray(a));
        }
        for (FeedWeights w : ws) {
            ObjectNode s = sets.addObject();
            ArrayNode wa = s.putArray("w");
            for (double v : w.toArray()) wa.add(v);
            ArrayNode per = s.putArray("ndcg");
            for (double[] mm : FeedExperiment.evaluate(cases, FeedExperiment.full(w))) per.add(mm[0]);
            ArrayNode rec = s.putArray("recall");
            for (double[] mm : FeedExperiment.evaluate(cases, FeedExperiment.full(w))) rec.add(mm[1]);
        }
        Files.writeString(outDir.resolve("verify.json"), om.writeValueAsString(ver));
    }

    private static float[] normalize(float[] v) {
        if (v == null || v.length == 0) return null;
        double s = 0;
        for (float x : v) s += (double) x * x;
        double norm = Math.sqrt(s);
        if (norm == 0) return null;
        float[] out = new float[v.length];
        for (int i = 0; i < v.length; i++) out[i] = (float) (v[i] / norm);
        return out;
    }
}
