package vn.anpay.backend.ai.service;

import java.io.IOException;
import java.util.Optional;
import java.util.function.Supplier;

import static vn.anpay.backend.ai.service.LocalPrivacyModel.Tag.*;

/** Protect authentication data and ownership locally. The model chooses the topic and wording. */
final class WalletChatPolicy {
    static final String REFUSAL = "Đây là câu hỏi rủi ro đến ATTT, xin phép không trả lời.";
    private static final String MASKED_ID = "[đã ẩn mã định danh]";

    private final LocalPrivacyModel model;

    WalletChatPolicy(LocalPrivacyModel model) {
        this.model = model;
    }

    static WalletChatPolicy bundled() {
        try {
            return new WalletChatPolicy(LocalPrivacyModel.load(
                    WalletChatPolicy.class.getResourceAsStream("/privacy-model.tsv")));
        } catch (IOException e) {
            // Leave the rest of the wallet available, but never forward unchecked text.
            return new WalletChatPolicy(null);
        }
    }

    boolean available() {
        return model != null;
    }

    boolean safeDraft(ChatText text) {
        if (!available() || SensitiveValues.contains(text)) return false;
        var tags = model.predict(text);
        for (int i = 0; i < tags.length; i++) {
            if (tags[i] == PERSON || tags[i] == INTRODUCTION || sensitive(text, i, tags[i])) return false;
        }
        return true;
    }

    private static boolean sensitive(ChatText text, int i, LocalPrivacyModel.Tag tag) {
        return tag.sensitive() || tag != AMOUNT && SensitiveValues.ambiguousCode(text, i);
    }

    Optional<String> screen(String original, Supplier<Optional<String>> signedInName) {
        var t = new ChatText(original);
        if (!available() || t.text.isBlank() || SensitiveValues.contains(t)) return Optional.empty();
        var tags = model.predict(t);
        // Reject secrets before fetching even the signed-in user's name.
        for (int i = 0; i < tags.length; i++) {
            int end = identifierEnd(t, i);
            if (end >= i) i = end; // Entire identifier will be masked and tools disabled.
            else if (sensitive(t, i, tags[i])) return Optional.empty();
        }

        var question = new StringBuilder();
        int from = 0;
        boolean sawName = false;
        for (int i = 0; i < t.size(); i++) {
            int last = identifierEnd(t, i);
            String replacement = MASKED_ID;
            if (last < 0) {
                if (tags[i] != PERSON && tags[i] != INTRODUCTION) continue;
                if (sawName) return Optional.empty();
                sawName = true;
                last = i;
                // Avoid sending a fragment if the model splits a contiguous proper name.
                while (last + 1 < tags.length && t.text.substring(t.end(last), t.start(last + 1)).isBlank()
                        && (tags[last + 1] == PERSON || t.capitalized(last) && t.capitalized(last + 1))) last++;
                if (tags[i] == INTRODUCTION) {
                    replacement = "[đã ẩn tên]";
                } else if (last > i) {
                    var profile = new ChatText(signedInName.get().orElse(""));
                    if (last - i + 1 == profile.size() && matchesProfile(t, i, profile)) {
                        replacement = i > 0 && tags[i - 1] == POSSESSIVE ? "tôi" : "của tôi";
                    } else if (t.text.substring(t.start(i), t.end(last)).chars().anyMatch(Character::isUpperCase)) {
                        return Optional.empty();
                    }
                }
            }
            question.append(t.text, from, t.start(i)).append(replacement);
            from = t.end(last);
            i = last;
        }
        return Optional.of(question.append(t.text.substring(from)).toString().strip());
    }

    private static boolean matchesProfile(ChatText t, int first, ChatText profile) {
        if (profile.size() < 2 || first + profile.size() > t.size()) return false;
        int end = first + profile.size() - 1;
        boolean plain = t.text.substring(t.start(first), t.end(end)).chars().allMatch(c -> c < 128);
        for (int i = 0; i < profile.size(); i++) {
            if (i > 0 && !t.text.substring(t.end(first + i - 1), t.start(first + i)).isBlank()) return false;
            if (plain ? !t.word(first + i).equals(profile.word(i))
                    : !t.raw(first + i).equalsIgnoreCase(profile.raw(i))) return false;
        }
        return true;
    }

    static boolean hasMaskedIdentifier(String question) {
        return question.contains(MASKED_ID);
    }

    private static int identifierEnd(ChatText t, int i) {
        String w = t.word(i);
        if (w.startsWith("anp")) w = w.substring(3);
        else if (t.currencyAfter(i) && !w.startsWith("0")) return -1;
        if (w.length() >= 9 && w.length() <= 19 && ChatText.digits(w)) return i;
        if (w.length() == 8 && i + 4 < t.size() && t.end(i + 4) - t.start(i) == 36) {
            String candidate = t.text.substring(t.start(i), t.end(i + 4));
            try {
                if (java.util.UUID.fromString(candidate).toString().equalsIgnoreCase(candidate)) return i + 4;
            } catch (IllegalArgumentException ignored) {
                // Ordinary words separated by punctuation.
            }
        }
        return -1;
    }
}
