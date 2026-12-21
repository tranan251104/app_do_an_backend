package vn.anpay.backend.ai.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringTokenizer;

/** Greedy averaged perceptron. Only learned weights are packaged, never training messages. */
final class LocalPrivacyModel {
    enum Tag {
        TEXT, PERSON, SECRET, POSSESSIVE, INTRODUCTION, AMOUNT,
        PASSWORD, OTP, PIN, TOKEN, EMAIL, PHONE, ACCOUNT_NUMBER, DATE;

        boolean sensitive() {
            return switch (this) {
                case SECRET, PASSWORD, OTP, PIN, TOKEN, EMAIL, PHONE, ACCOUNT_NUMBER -> true;
                default -> false;
            };
        }
    }
    static final String VERSION = "anpay-privacy-v1";
    // Margins use the trainer's fixed-point score scale (x100), not probabilities.
    private static final int FINAL_SECRET_MARGIN = 1500;
    private static final int INLINE_SECRET_MARGIN = 500;
    private static final int NAME_MARGIN = 1000;
    private static final int EXTRA_ACCENT_WEIGHT = 2;
    // Keep the six original output columns stable when adding specialist labels.
    private static final Tag[] TAGS = {Tag.TEXT, Tag.PERSON, Tag.SECRET, Tag.POSSESSIVE, Tag.INTRODUCTION, Tag.AMOUNT};
    static final int BASE_WIDTH = TAGS.length;
    private final SensitiveValueModel values;
    private final Map<String, int[]> weights;

    private LocalPrivacyModel(Map<String, int[]> weights, SensitiveValueModel values) {
        this.values = values;
        this.weights = weights;
    }

    static LocalPrivacyModel load(InputStream resource) throws IOException {
        var base = readWeights(resource, VERSION, BASE_WIDTH);
        return new LocalPrivacyModel(base, SensitiveValueModel.load(
                LocalPrivacyModel.class.getResourceAsStream("/privacy-values.tsv")));
    }

    static Map<String, int[]> readWeights(InputStream resource, String version, int width) throws IOException {
        if (resource == null) throw new IOException("Missing privacy model");
        try (var reader = new BufferedReader(new InputStreamReader(resource, StandardCharsets.UTF_8))) {
            if (!version.equals(reader.readLine())) throw new IOException("Unsupported privacy model");
            int count = Integer.parseInt(reader.readLine());
            var weights = new HashMap<String, int[]>();
            for (String line; (line = reader.readLine()) != null;) {
                var fields = new StringTokenizer(line, "\t");
                var key = fields.nextToken();
                int[] row = new int[width];
                for (int i = 0; i < row.length; i++) row[i] = Integer.parseInt(fields.nextToken());
                if (fields.hasMoreTokens() || weights.put(key, row) != null) throw new IOException("Invalid model row");
            }
            if (count <= 0 || count != weights.size()) throw new IOException("Incomplete privacy model");
            return Map.copyOf(weights);
        } catch (RuntimeException e) {
            throw new IOException("Invalid privacy model", e);
        }
    }

    Tag[] predict(ChatText text) {
        Tag[] tags = new Tag[text.size()];
        Tag previous = Tag.TEXT;
        for (int i = 0; i < tags.length; i++) {
            // Bias close decisions toward privacy for unfamiliar values in context.
            boolean unknown = i > 0 && !weights.containsKey("w=" + text.word(i))
                    && text.text.substring(text.end(i - 1), text.start(i)).chars().noneMatch(c -> ".!?".indexOf(c) >= 0)
                    && text.raw(i).chars().allMatch(Character::isLetter);
            int margin = i == tags.length - 1 ? FINAL_SECRET_MARGIN : INLINE_SECRET_MARGIN;
            boolean properName = text.capitalized(i) && text.raw(i).chars().allMatch(Character::isLetter)
                    && (i > 0 && text.capitalized(i - 1) || text.capitalized(i + 1));
            var features = features(text, i, previous);
            // Preserve accent evidence when folding would conflate different Vietnamese words.
            if (!text.capitalized(i) && !text.raw(i).equals(text.word(i))) {
                features.addAll(Collections.nCopies(EXTRA_ACCENT_WEIGHT, "raw=" + text.raw(i)));
            }
            tags[i] = previous = classify(weights, features, unknown ? margin : 0, properName);
        }
        values.refine(text, tags);
        return tags;
    }

    static Tag classify(Map<String, int[]> weights, List<String> features) {
        return classify(weights, features, 0, false);
    }

    private static Tag classify(Map<String, int[]> weights, List<String> features, int privacyMargin,
                                boolean properName) {
        var scores = new long[TAGS.length];
        for (var feature : features) {
            int[] row = weights.get(feature);
            if (row != null) {
                for (int i = 0; i < scores.length; i++) scores[i] += row[i];
            }
        }
        int best = 0;
        for (int i = 1; i < scores.length; i++) if (scores[i] > scores[best]) best = i;
        if (TAGS[best] == Tag.TEXT && scores[best] - scores[Tag.SECRET.ordinal()] < privacyMargin) {
            return Tag.SECRET;
        }
        if (properName && TAGS[best] == Tag.TEXT && scores[best] - scores[Tag.PERSON.ordinal()] < NAME_MARGIN) {
            return Tag.PERSON;
        }
        return TAGS[best];
    }

    // Shared with the offline trainer. No user-specific vocabulary or mutable inference cache.
    static List<String> features(ChatText t, int i, Tag previous) {
        String word = token(t, i), left = token(t, i - 1), right = token(t, i + 1);
        String shape = shape(t, i);
        var f = new ArrayList<String>(36);
        f.add("bias");
        f.add("w=" + word);
        if (t.raw(i).chars().allMatch(Character::isLetter)) f.add("raw=" + t.raw(i).toLowerCase(Locale.ROOT));
        f.add("l=" + left);
        f.add("r=" + right);
        f.add("ll=" + token(t, i - 2) + "/" + left);
        f.add("lw=" + left + "/" + word);
        f.add("wr=" + word + "/" + right);
        f.add("s=" + shape);
        f.add("sw=" + shape + "/" + word);
        if (t.size() == 1) f.add("alone");
        f.add("ls=" + left + "/" + shape);
        f.add("sr=" + shape + "/" + right);
        f.add("ss=" + shape + "/" + shape(t, i + 1));
        f.add("h=" + previous + "/" + shape);
        f.add("hw=" + previous + "/" + word);
        f.add("hs=" + previous + "/" + shape(t, i - 1) + "/" + shape);
        f.add("hr=" + previous + "/" + word + "/" + right);
        f.add("ha=" + previous + "/" + t.raw(i).toLowerCase(Locale.ROOT));
        for (int k = 1; k <= 6 && i >= k; k++) {
            String near = token(t, i - k);
            f.add("context=" + near + "/" + left);
            f.add("type=" + near + "/" + shape);
        }
        if (t.raw(i).length() > 5) f.add("long=" + shape);
        if (i > 0) {
            String gap = t.text.substring(t.end(i - 1), t.start(i));
            if (gap.contains("=") || gap.contains(":")) f.add("assignment=" + shape);
        }
        if (t.year(i)) f.add("year");
        if (ChatText.digits(t.word(i)) && t.currencyAfter(t.lastThousandsGroup(i))) f.add("currency");
        return f;
    }

    private static String token(ChatText t, int i) {
        String word = t.word(i);
        return ChatText.digits(word) ? "#" : word.chars().anyMatch(Character::isDigit) ? "#a" : word;
    }

    private static String shape(ChatText t, int i) {
        if (i < 0 || i >= t.size()) return "boundary";
        String word = t.raw(i);
        if (ChatText.digits(word)) return word.length() < 4 ? "short" : "number";
        if (word.chars().anyMatch(Character::isDigit)) return "mixed";
        if (word.substring(1).chars().anyMatch(Character::isUpperCase)) {
            return word.chars().allMatch(Character::isUpperCase) ? "upper" : "camel";
        }
        return t.capitalized(i) ? "title" : "lower";
    }
}
