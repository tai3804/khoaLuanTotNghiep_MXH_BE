package iuh.fit.postservice.application.service.ranking.eval;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Chạy thí nghiệm trên dữ liệu thật. Chỉ chạy khi có {@code -DfeedEval.data=<tệp json>} nên không ảnh hưởng {@code mvn test} thường.
 * Ví dụ: {@code ./mvnw test -Dtest=FeedWeightExperimentTest -DfeedEval.data=feed_eval_data.json -DfeedEval.report=report/feed_weight_report.md}
 */
@EnabledIfSystemProperty(named = "feedEval.data", matches = ".+")
class FeedWeightExperimentTest {

    @Test
    void runExperiment() throws Exception {
        Path data = Path.of(System.getProperty("feedEval.data"));
        Path report = Path.of(System.getProperty("feedEval.report", "feed_weight_report.md"));
        String text = new FeedWeightExperiment().run(FeedDataset.load(data), 7);
        Files.createDirectories(report.toAbsolutePath().getParent());
        Files.writeString(report, text);
        System.out.println(text);
    }

    /** Xuất dữ liệu ẩn danh cho trang demo: {@code -DfeedEval.demoOut=<thư mục>} (cùng {@code -DfeedEval.data}). */
    @Test
    @EnabledIfSystemProperty(named = "feedEval.demoOut", matches = ".+")
    void exportDemoData() throws Exception {
        FeedDemoExporter.export(FeedDataset.load(Path.of(System.getProperty("feedEval.data"))),
                Path.of(System.getProperty("feedEval.demoOut")));
    }
}
