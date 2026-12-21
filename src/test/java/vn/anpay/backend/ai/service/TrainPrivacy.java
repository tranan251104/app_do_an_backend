package vn.anpay.backend.ai.service;

import vn.anpay.backend.ai.service.LocalPrivacyModel.Tag;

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

/** Rebuild with JDK 21 from synthetic, annotated examples only. Never train from chat logs. */
public final class TrainPrivacy {
    private static final Random RNG = new Random(437);
    private static final int SIZE = LocalPrivacyModel.BASE_WIDTH;
    private static final Map<String, int[]> weights = new HashMap<>();
    private static final Map<String, long[]> totals = new TreeMap<>();
    private static int step;
    private record Example(ChatText text, List<Tag> tags) {}

    public static void main(String[] args) throws Exception {
        RNG.setSeed(437);
        weights.clear();
        totals.clear();
        step = 0;
        var examples = new ArrayList<Example>();
        var pools = new HashMap<String, List<String>>();
        for (String line : Files.readAllLines(Path.of("tools/privacy/synthetic.txt"))) {
            if (line.isBlank() || line.startsWith("#")) continue;
            if (line.startsWith("@")) {
                String[] parts = line.substring(1).split("=", 2);
                pools.put(parts[0], List.of(parts[1].split("[|]")));
                continue;
            }
            for (int j = 0; j < (line.contains("{") ? 90 : 16); j++) {
                var parts = new ArrayList<String>();
                var tags = new ArrayList<Tag>();
                for (String piece : line.split(" ")) {
                    String key = piece.replace("{", "").replace("}", "");
                    var pool = pools.get(key.equals("intro") ? "single" : key);
                    String value = pool == null ? piece : pool.get(RNG.nextInt(pool.size()));
                    Tag label = switch (key) {
                        case "name", "single" -> Tag.PERSON;
                        case "intro" -> Tag.INTRODUCTION;
                        case "amount" -> Tag.AMOUNT;
                        case "password", "code" -> Tag.SECRET;
                        case "link" -> Tag.POSSESSIVE;
                        default -> Tag.TEXT;
                    };
                    for (String token : value.split(" ")) {
                        parts.add(switch (j % 8) {
                            case 1 -> key.equals("single") ? token : token.toLowerCase(Locale.ROOT);
                            case 2 -> key.equals("single") ? token : new ChatText(token).word(0);
                            case 6 -> label == Tag.PERSON && token.length() > 1 ? token : new ChatText(token).word(0);
                            case 3 -> token.toUpperCase(Locale.ROOT);
                            case 5 -> parts.isEmpty() ? token.substring(0, 1).toUpperCase(Locale.ROOT) + token.substring(1) : token;
                            case 4 -> token.substring(0, 1).toUpperCase(Locale.ROOT) + token.substring(1);
                            default -> token;
                        });
                        if (label == Tag.SECRET && j % 4 == 3 && parts.size() >= 2) {
                            int n = parts.size() - 2;
                            parts.set(n, parts.get(n) + (j % 8 == 3 ? ":" : "="));
                        }
                        tags.add(label);
                    }
                }
                var text = new ChatText(String.join(" ", parts));
                if (tags.size() != text.size()) throw new IllegalArgumentException(line);
                examples.add(new Example(text, tags));
            }
        }
        for (int epoch = 0; epoch < 9; epoch++) {
            Collections.shuffle(examples, RNG);
            for (var example : examples) learn(example);
        }
        List<String> lines = new ArrayList<>();
        for (var entry : totals.entrySet()) {
            var row = new StringJoiner("\t").add(entry.getKey());
            var w = weights.get(entry.getKey());
            boolean nonzero = false;
            for (int j = 0; j < SIZE; j++) {
                long avg = Math.round(100 * (w[j] - entry.getValue()[j] / (double) step));
                row.add(Long.toString(avg));
                nonzero |= avg != 0;
            }
            if (nonzero) lines.add(row.toString());
        }
        String output = LocalPrivacyModel.VERSION + "\n" + lines.size() + "\n" + String.join("\n", lines) + "\n";
        Files.writeString(Path.of("src/main/resources/privacy-model.tsv"), output);
        System.out.println(examples.size() + " examples, " + lines.size() + " features");
        TrainSensitiveValues.main(args);
    }

    private static void learn(Example example) {
        Tag previous = Tag.TEXT;
        for (int i = 0; i < example.tags.size(); i++) {
            step++;
            var f = LocalPrivacyModel.features(example.text, i, previous);
            Tag actual = example.tags.get(i);
            // Drop lexical evidence to learn shapes and context for unseen values.
            if (actual != Tag.POSSESSIVE && RNG.nextDouble() < (actual == Tag.PERSON ? 0.12 : actual == Tag.SECRET ? 0.55 : 0.24)) {
                f.removeIf(k -> k.startsWith("w=") || k.startsWith("raw=") || k.startsWith("lw=")
                        || k.startsWith("wr=") || k.startsWith("hw="));
            }
            previous = LocalPrivacyModel.classify(weights, f);
            if (actual == previous) continue;
            for (String feature : f) {
                var w = weights.computeIfAbsent(feature, k -> new int[SIZE]);
                var sum = totals.computeIfAbsent(feature, k -> new long[SIZE]);
                w[actual.ordinal()]++;
                w[previous.ordinal()]--;
                sum[actual.ordinal()] += step;
                sum[previous.ordinal()] -= step;
            }
        }
    }
}
