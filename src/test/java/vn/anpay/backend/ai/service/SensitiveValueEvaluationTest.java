package vn.anpay.backend.ai.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import vn.anpay.backend.ai.service.LocalPrivacyModel.Tag;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/** Independent synthetic messages. Do not use this file in TrainPrivacy or TrainSensitiveValues. */
class SensitiveValueEvaluationTest {
    @ParameterizedTest
    @ValueSource(strings = {"evaluation.txt", "holdout.txt"})
    void evaluateMessages(String dataset) throws IOException {
        var model = LocalPrivacyModel.load(getClass().getResourceAsStream("/privacy-model.tsv"));
        var policy = new WalletChatPolicy(model);
        var counts = new EnumMap<Tag, Integer>(Tag.class);
        var correct = new EnumMap<Tag, Integer>(Tag.class);
        int blockedSafe = 0, exposed = 0, positive = 0, negative = 0;
        for (String row : Files.readAllLines(Path.of("tools/privacy", dataset))) {
            if (row.isBlank() || row.startsWith("#")) continue;
            String[] parts = row.split(" ", 2);
            Tag expected = Tag.valueOf(parts[0]);
            int start = parts[1].indexOf('[');
            int end = parts[1].indexOf(']') - 1;
            String message = parts[1].replace("[", "").replace("]", "");
            ChatText text = new ChatText(message);
            var tags = model.predict(text);
            boolean match = true;
            if (expected == Tag.TEXT) {
                for (Tag tag : tags) if (tag.sensitive() || tag == Tag.PERSON || tag == Tag.INTRODUCTION) match = false;
            } else {
                assertThat(start).isNotNegative();
                assertThat(end).isGreaterThan(start);
                int annotated = 0;
                for (int i = 0; i < text.size(); i++) {
                    if (text.start(i) < end && text.end(i) > start) {
                        annotated++;
                        if (tags[i] != expected) match = false;
                    }
                }
                assertThat(annotated).isPositive();
            }
            counts.merge(expected, 1, Integer::sum);
            if (match) correct.merge(expected, 1, Integer::sum);
            var screened = policy.screen(message, Optional::empty);
            if (expected.sensitive() || expected == Tag.PERSON) {
                positive++;
                if (screened.isPresent()) {
                    String redacted = message.substring(0, start) + "[đã ẩn mã định danh]" + message.substring(end);
                    if (expected != Tag.PERSON || !screened.get().equals(redacted)
                            || !WalletChatPolicy.hasMaskedIdentifier(screened.get())) exposed++;
                }
            } else {
                negative++;
                if (!screened.equals(Optional.of(message))) blockedSafe++;
            }
        }
        System.out.println("Privacy evaluation " + dataset);
        counts.forEach((tag, total) -> System.out.printf("Privacy eval %s %d/%d%n", tag, correct.getOrDefault(tag, 0), total));
        System.out.printf("Privacy eval missed %d/%d, modified or refused %d/%d%n",
                exposed, positive, blockedSafe, negative);
        assertThat(counts).hasSize(11);
        assertThat(correct.keySet()).containsExactlyInAnyOrderElementsOf(counts.keySet());
        assertThat(exposed).isZero();
        assertThat(blockedSafe).isZero();
    }
}
