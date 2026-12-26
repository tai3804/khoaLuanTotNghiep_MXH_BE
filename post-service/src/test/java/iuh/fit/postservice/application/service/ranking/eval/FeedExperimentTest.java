package iuh.fit.postservice.application.service.ranking.eval;

import iuh.fit.postservice.application.service.ranking.FeedWeights;
import iuh.fit.postservice.application.service.ranking.PostRelevanceScorer;
import iuh.fit.postservice.application.service.ranking.PostRelevanceScorer.Mode;
import iuh.fit.postservice.application.service.ranking.PostRelevanceScorer.Signals;
import iuh.fit.postservice.application.service.ranking.eval.FeedExperiment.Interval;
import iuh.fit.postservice.application.service.ranking.eval.FeedReplay.Case;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Kiểm thử chính bộ thí nghiệm (dữ liệu tổng hợp): không phải kết quả thực nghiệm về chất lượng bảng tin. */
class FeedExperimentTest {

    private static final LocalDateTime D0 = LocalDateTime.of(2026, 1, 1, 0, 0);

    @Test
    void defaultWeightsReproduceTheProductionScore() {
        Signals[] samples = {
                new Signals(5, 10, 3, 1, true, 300, false, true, false, false, 4, false, 0, null, 0.3, 0.5),
                new Signals(70, 0, 0, 0, false, 50, false, false, true, true, 0, true, 0, null, 0, 0),
                new Signals(1, 2, 0, 0, false, 10, true, false, false, false, 1, false, 0, null, 0, 0.9)};
        for (Signals s : samples) {
            assertEquals(PostRelevanceScorer.score(Mode.RELEVANCE, s).score(),
                    PostRelevanceScorer.score(Mode.RELEVANCE, s, FeedWeights.DEFAULT).score(), 1e-12);
        }
        double[] a = FeedWeights.DEFAULT.toArray();
        assertEquals(FeedWeights.NAMES.length, a.length);
        assertEquals(FeedWeights.DEFAULT, FeedWeights.fromArray(a));
        assertEquals(7.0, FeedWeights.DEFAULT.with(0, 7.0).friend());
    }

    @Test
    void replayDoesNotLeakTheFutureIntoFeaturesOrAnswers() {
        UUID viewer = UUID.randomUUID(), other = UUID.randomUUID(), author = UUID.randomUUID();
        FeedDataset d = new FeedDataset();
        UUID target = null;
        for (int i = 0; i < 30; i++) {
            UUID id = UUID.randomUUID();
            if (i == 29) target = id;
            d.posts.add(new FeedDataset.Post(id, author, D0.plusDays(10).plusHours(i), null, "PUBLIC", false, null, 50, false, null));
        }
        // người xem có lịch sử cũ để có ca; "other" thích bài đích rất muộn (sau mọi thời điểm cắt có thể)
        d.events.add(new FeedDataset.Event(viewer, d.posts.get(0).id(), 1, D0.plusDays(11)));
        d.events.add(new FeedDataset.Event(viewer, target, 2, D0.plusDays(30)));
        d.events.add(new FeedDataset.Event(other, target, 1, D0.plusDays(40)));
        d.events.sort(java.util.Comparator.comparing(FeedDataset.Event::at));

        List<Case> cases = FeedReplay.build(d, 3, 7, 5);
        assertFalse(cases.isEmpty());
        for (Case c : cases) {
            assertTrue(c.grades().containsKey(target) || !c.grades().isEmpty());
            for (FeedReplay.Cand cand : c.cands()) {
                assertTrue(cand.signals().ageHours() >= 0, "chỉ có bài đã đăng trước thời điểm cắt");
                if (cand.postId().equals(target)) {
                    assertEquals(0, cand.signals().likes(), "lượt thích của người khác ở tương lai không được lọt vào đặc trưng");
                }
            }
            assertFalse(c.cands().stream().anyMatch(x -> x.author().equals(viewer)), "không đưa bài của chính người xem");
        }
    }

    @Test
    void bootstrapIntervalOfIdenticalRankersContainsZero() {
        UUID u1 = UUID.randomUUID(), u2 = UUID.randomUUID();
        List<Case> cases = List.of(
                new Case(u1, D0, true, List.of(), java.util.Map.of()), new Case(u1, D0.plusDays(3), true, List.of(), java.util.Map.of()),
                new Case(u2, D0, true, List.of(), java.util.Map.of()), new Case(u2, D0.plusDays(3), true, List.of(), java.util.Map.of()));
        double[] v = {0.4, 0.5, 0.6, 0.3};
        Interval same = FeedExperiment.pairedDiff(cases, v, v, 500, 1);
        assertEquals(0.0, same.mean(), 1e-12);
        assertFalse(same.significant());
        double[] better = {0.5, 0.6, 0.7, 0.4};
        assertTrue(FeedExperiment.pairedDiff(cases, v, better, 500, 1).significant(), "tăng đều 0.1 ở mọi người phải có ý nghĩa");
    }

    @Test
    void tunerRecoversAStrongSignalOnSyntheticCases() {
        // Mỗi ca: bài "đáp án" mới hơn nhiều so với các bài còn lại; trọng số mặc định đã xếp nó lên đầu nên điểm không thể xấu đi.
        UUID viewer = UUID.randomUUID();
        List<Case> cases = new java.util.ArrayList<>();
        java.util.Random rnd = new java.util.Random(5);
        for (int k = 0; k < 20; k++) {
            List<FeedReplay.Cand> cands = new java.util.ArrayList<>();
            UUID good = UUID.randomUUID();
            cands.add(new FeedReplay.Cand(good, UUID.randomUUID(),
                    new Signals(2, 1, 0, 0, false, 10, false, false, false, false, 0, false), null));
            for (int i = 0; i < 30; i++) {
                cands.add(new FeedReplay.Cand(UUID.randomUUID(), UUID.randomUUID(),
                        new Signals(40 + rnd.nextInt(100), rnd.nextInt(4), 0, 0, false, 10, false, false, false, false, 0, false), null));
            }
            cases.add(new Case(viewer, D0.plusDays(k), true, cands, java.util.Map.of(good, 1)));
        }
        double before = FeedExperiment.mean(FeedExperiment.column(FeedExperiment.evaluate(cases, FeedExperiment.scoreOnly(FeedWeights.DEFAULT)), 0));
        FeedWeights tuned = FeedExperiment.tune(cases, FeedWeights.DEFAULT, 0.01);
        double after = FeedExperiment.mean(FeedExperiment.column(FeedExperiment.evaluate(cases, FeedExperiment.scoreOnly(tuned)), 0));
        assertTrue(after >= before - 1e-9, "bộ tìm kiếm không được làm kết quả huấn luyện xấu đi");
        assertTrue(before > 0.9, "bài mới nhất phải được xếp lên đầu");
    }
}
