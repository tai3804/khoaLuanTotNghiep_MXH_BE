package iuh.fit.aiservice.application.engine;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MentionStrippingTest {

    private final VietnameseTextNormalizer normalizer = new VietnameseTextNormalizer();

    @Test
    void removesMarkdownAndPlainMentionsButKeepsTheRest() {
        String stripped = normalizer.stripMentions(
                "Chào @[Nguyễn Văn A](d5b6f15b-d11f-4b07-8d7e-3047e87eaea8), xem cái này nhé @bao_tran và @d5b6f15b-d11f-4b07-8d7e-3047e87eaea8!");
        assertThat(stripped).doesNotContain("Nguyễn").doesNotContain("bao_tran").doesNotContain("d5b6f15b");
        assertThat(stripped).contains("Chào").contains("xem cái này nhé").contains("và");
    }

    @Test
    void mentionedNameThatEqualsABannedWordDoesNotBlockTheWriter() {
        AdminBlacklistMatcher matcher = new AdminBlacklistMatcher(null, normalizer);
        matcher.replaceForTest(List.of("scam", "123"));

        // Tên bạn trùng từ cấm nằm trong mention: không phải lời của người viết
        assertThat(matcher.findMatches(normalizer.stripMentions("Cảm ơn @[Scam](11111111-2222-3333-4444-555555555555) nhé"))).isEmpty();
        // Từ cấm do chính người viết gõ thì vẫn bị bắt, kể cả khi có mention bên cạnh
        assertThat(matcher.findMatches(normalizer.stripMentions("@[Lan](11111111-2222-3333-4444-555555555555) trang này scam đấy")))
                .containsExactly("scam");
    }

    @Test
    void nullAndPlainTextAreSafe() {
        assertThat(normalizer.stripMentions(null)).isEmpty();
        assertThat(normalizer.stripMentions("email a@b.com")).contains("email");
        assertThat(normalizer.stripMentions("không có mention")).isEqualTo("không có mention");
    }
}
