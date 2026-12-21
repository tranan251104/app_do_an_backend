package vn.anpay.backend.ai.service;

import vn.anpay.backend.ai.service.LocalPrivacyModel.Tag;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static vn.anpay.backend.ai.service.LocalPrivacyModel.Tag.*;

/** Local second pass over whole values, including values split across several ChatText words. */
final class SensitiveValueModel {
    private static final List<Tag> LABELS = List.of(TEXT, PASSWORD, OTP, PIN, TOKEN, EMAIL, PHONE,
            ACCOUNT_NUMBER, AMOUNT, DATE);
    static final String VERSION = "anpay-values-v1 " + LABELS;
    static final int WIDTH = LABELS.size();
    private final Map<String, int[]> weights;

    private SensitiveValueModel(Map<String, int[]> weights) {
        this.weights = weights;
    }

    static SensitiveValueModel load(InputStream resource) throws IOException {
        var weights = LocalPrivacyModel.readWeights(resource, VERSION, WIDTH);
        // A truncated or degenerate classifier must not silently become an allow-all model.
        for (int i = 0; i < WIDTH; i++) {
            int column = i;
            if (weights.values().stream().noneMatch(row -> row[column] > 0)) {
                throw new IOException("Missing value class");
            }
        }
        return new SensitiveValueModel(weights);
    }

    void refine(ChatText text, Tag[] tags) {
        for (int i = 0; i < tags.length;) {
            int end = endOfValue(text, i);
            Tag prediction = LABELS.get(classify(weights, features(text, i, end)));
            // A mention of email without an address must still reach the semantic guard.
            if (prediction == EMAIL && !text.text.substring(text.start(i), text.end(end)).contains("@")) {
                prediction = TEXT;
            }
            for (int j = i; j <= end; j++) {
                // Never downgrade a credential or enable access through a masked name.
                if (prediction.sensitive()) {
                    tags[j] = prediction;
                } else if (prediction == DATE && (tags[j] == TEXT || tags[j] == AMOUNT)) {
                    tags[j] = DATE;
                } else if (prediction == AMOUNT && tags[j] == TEXT
                        && (text.currencyAfter(end) || SensitiveValues.amountWithUnit(text.word(end)))) {
                    tags[j] = AMOUNT;
                }
            }
            i = end + 1;
        }
    }

    static int index(Tag tag) {
        int index = LABELS.indexOf(tag);
        if (index < 0) throw new IllegalArgumentException("Unsupported value class");
        return index;
    }

    static int classify(Map<String, int[]> weights, List<String> features) {
        long[] scores = new long[WIDTH];
        for (String key : features) {
            int[] row = weights.get(key);
            if (row != null) for (int i = 0; i < WIDTH; i++) scores[i] += row[i];
        }
        int best = 0;
        for (int i = 1; i < WIDTH; i++) if (scores[i] > scores[best]) best = i;
        return best;
    }

    // Only join adjacent components of one value. Never eat the next clause or its field label.
    static int endOfValue(ChatText t, int first) {
        int last = first;
        boolean numeric = ChatText.digits(t.word(first));
        while (last + 1 < t.size() && last - first < 15 && t.end(last + 1) - t.start(first) <= 160) {
            String gap = t.text.substring(t.end(last), t.start(last + 1));
            boolean nextNumber = ChatText.digits(t.word(last + 1));
            if (gap.isBlank()) {
                if (!numeric || !nextNumber || t.word(last).length() > 4 || t.word(last + 1).length() > 4) break;
            } else if (!(gap.strip().equals("@") || gap.strip().equals(".") && numeric && nextNumber
                    || gap.length() == 1 && ".-/_+#!$%".indexOf(gap.charAt(0)) >= 0)) break;
            numeric &= nextNumber;
            last++;
        }
        return last;
    }

    static List<String> features(ChatText t, int first, int last) {
        var f = new ArrayList<String>(32);
        String value = t.text.substring(t.start(first), t.end(last));
        int digits = 0, letters = 0;
        boolean upper = false, lower = false;
        for (int j = 0; j < value.length(); j++) {
            char c = value.charAt(j);
            if (Character.isDigit(c)) digits++;
            else if (Character.isLetter(c)) {
                letters++;
                upper |= Character.isUpperCase(c);
                lower |= Character.isLowerCase(c);
            } else if (!Character.isWhitespace(c)) f.add("punct=" + c);
        }
        String shape = letters == 0 ? "digits" : digits != 0 ? "mixed" : upper && lower ? "case" : "letters";
        String size = digits == 0 ? "none" : digits < 4 ? "short" : digits <= 8 ? "code" : "long";
        String left = context(t, first - 1);
        String right = context(t, last + 1);
        f.add("bias");
        if (digits == 0 && first == last) f.add("word=" + t.word(first));
        f.add("shape=" + shape);
        f.add("size=" + size);
        f.add("digits=" + Math.min(digits, 20));
        f.add("length=" + Math.min(value.length() / 4, 8) + "/" + shape);
        f.add("parts=" + Math.min(last - first, 4) + "/" + shape);
        f.add("before=" + left + "/" + shape);
        f.add("after=" + right + "/" + shape);
        f.add("beforeSize=" + left + "/" + size);
        f.add("afterSize=" + right + "/" + size);
        f.add("pair=" + context(t, first - 2) + "/" + left + "/" + shape);
        for (int i = first - 1; i >= 0 && first - i <= 6; i--) {
            String word = context(t, i);
            f.add("near=" + word + "/" + size);
            f.add("field=" + word + "/" + shape);
            f.add("link=" + word + "/" + left);
        }
        if (first > 0) {
            String gap = t.text.substring(t.end(first - 1), t.start(first));
            if (gap.contains("=") || gap.contains(":")) f.add("assigned=" + shape);
        }
        if (digits > 0) {
            if (value.indexOf('/') >= 0 && first != last) f.add("slashDigits=" + digits);
            if (Character.isDigit(value.charAt(0))) f.add("leadingDigit=" + shape);
            if (letters > 0 && Character.isDigit(value.charAt(value.length() - 1))) f.add("endsDigit=" + shape);
            if (value.startsWith("0")) f.add("zero=" + size);
            if (t.start(first) > 0 && t.text.charAt(t.start(first) - 1) == '+') f.add("international");
            if (t.year(last)) f.add("year");
            if (t.currencyAfter(last) || SensitiveValues.amountWithUnit(t.word(last))) f.add("unit");
            if (first != last && t.lastThousandsGroup(first) == last) f.add("grouped");
        }
        return f;
    }

    private static String context(ChatText t, int index) {
        String word = t.word(index);
        return word.length() > 16 || word.chars().anyMatch(Character::isDigit) ? "#" : word;
    }
}
