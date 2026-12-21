package vn.anpay.backend.ai.service;

import vn.anpay.backend.ai.service.LocalPrivacyModel.Tag;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.StringJoiner;
import java.util.TreeMap;

/** Train only from the annotated synthetic corpus. Evaluation is in a separate test. */
public final class TrainSensitiveValues {
    private final Random random = new Random(2511);
    private final Map<String, int[]> weights = new HashMap<>();
    private final Map<String, long[]> totals = new TreeMap<>();
    private long step;

    private record Example(ChatText text, int start, int end, Tag label) {}

    public static void main(String[] args) throws IOException {
        new TrainSensitiveValues().train(Path.of("tools/privacy/values.txt"),
                Path.of("src/main/resources/privacy-values.tsv"));
    }

    private void train(Path corpus, Path output) throws IOException {
        var examples = new ArrayList<Example>();
        Map<String, String[]> pools = new HashMap<>();
        for (String line : Files.readAllLines(corpus)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            if (line.startsWith("@")) {
                String[] parts = line.substring(1).split("=", 2);
                pools.put(parts[0], parts[1].split("[|]"));
                continue;
            }
            String[] fields = line.split(" ", 2);
            Tag label = Tag.valueOf(fields[0]);
            for (int j = 0; j < 48; j++) {
                String template = fields[1];
                while (template.contains("{")) {
                    int from = template.indexOf('{'), to = template.indexOf('}', from);
                    String[] options = pools.get(template.substring(from + 1, to));
                    template = template.substring(0, from) + options[random.nextInt(options.length)] + template.substring(to + 1);
                }
                if (j % 3 == 1) template = template.toLowerCase(Locale.ROOT);
                if (j % 3 == 2) template = java.text.Normalizer.normalize(template, java.text.Normalizer.Form.NFD)
                        .replaceAll("\\p{M}+", "").replace('đ', 'd').replace('Đ', 'D');
                int start = template.indexOf('[');
                int end = template.indexOf(']') - 1;
                if (label != Tag.TEXT && (start < 0 || end <= start)) throw new IllegalArgumentException(line);
                examples.add(new Example(new ChatText(template.replace("[", "").replace("]", "")), start, end, label));
            }
        }
        for (int epoch = 0; epoch < 8; epoch++) {
            Collections.shuffle(examples, random);
            for (Example e : examples) learn(e);
        }
        var lines = new ArrayList<String>();
        totals.forEach((key, total) -> {
            var row = new StringJoiner("\t").add(key);
            int[] current = weights.get(key);
            for (int i = 0; i < current.length; i++) {
                row.add(Long.toString(Math.round(100 * (current[i] - total[i] / (double) step))));
            }
            lines.add(row.toString());
        });
        Files.writeString(output, SensitiveValueModel.VERSION + "\n" + lines.size() + "\n"
                + String.join("\n", lines) + "\n");
        System.out.println("Value classifier: " + examples.size() + " samples, " + lines.size() + " features");
    }

    private void learn(Example e) {
        var t = e.text;
        boolean found = false;
        for (int i = 0; i < t.size();) {
            int last = SensitiveValueModel.endOfValue(t, i);
            boolean annotated = t.start(i) < e.end && t.end(last) > e.start;
            found |= annotated;
            int actual = SensitiveValueModel.index(annotated ? e.label : Tag.TEXT);
            var features = SensitiveValueModel.features(t, i, last);
            // Prevent a classifier from memorizing a sample secret as the prediction.
            if (annotated) features.removeIf(key -> key.startsWith("word="));
            step++;
            int guess = SensitiveValueModel.classify(weights, features);
            if (actual != guess) {
                for (String key : features) {
                    int[] w = weights.computeIfAbsent(key, k -> new int[SensitiveValueModel.WIDTH]);
                    long[] sum = totals.computeIfAbsent(key, k -> new long[SensitiveValueModel.WIDTH]);
                    w[actual]++;
                    w[guess]--;
                    sum[actual] += step;
                    sum[guess] -= step;
                }
            }
            i = last + 1;
        }
        if (!found && e.label != Tag.TEXT) throw new IllegalStateException("No annotated value in sample");
    }
}
