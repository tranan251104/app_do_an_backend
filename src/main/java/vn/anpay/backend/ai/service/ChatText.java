package vn.anpay.backend.ai.service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Word offsets refer to cleaned text so a verified name can be removed before transmission. */
final class ChatText {
    private record Word(String raw, String folded, int start, int end) {}
    private final List<Word> words = new ArrayList<>();
    final String text;

    ChatText(String message) {
        var clean = new StringBuilder();
        Normalizer.normalize(message, Normalizer.Form.NFKC).codePoints()
                .filter(c -> Character.getType(c) != Character.FORMAT)
                .forEach(c -> clean.appendCodePoint(Character.isDigit(c) ? '0' + Character.digit(c, 10) : c));
        text = clean.toString().strip();
        for (int i = 0; i < text.length();) {
            if (!Character.isLetterOrDigit(text.charAt(i))) {
                i++;
                continue;
            }
            int start = i++;
            while (i < text.length() && Character.isLetterOrDigit(text.charAt(i))) i++;
            String raw = text.substring(start, i);
            var folded = new StringBuilder();
            Normalizer.normalize(raw.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).codePoints()
                    .filter(Character::isLetterOrDigit).forEach(c -> folded.appendCodePoint(c == 'đ' ? 'd' : c));
            words.add(new Word(raw, folded.toString(), start, i));
        }
    }

    int size() { return words.size(); }
    String word(int i) { return i >= 0 && i < size() ? words.get(i).folded() : ""; }
    String raw(int i) { return words.get(i).raw(); }
    int start(int i) { return words.get(i).start(); }
    int end(int i) { return words.get(i).end(); }
    boolean capitalized(int i) { return i < size() && Character.isUpperCase(raw(i).charAt(0)); }
    boolean currencyAfter(int i) {
        if (word(i + 1).equals("vnd") || word(i + 1).equals("dong") || word(i + 1).equals("d")) {
            return text.substring(end(i), start(i + 1)).isBlank();
        }
        int j = end(i);
        while (j < text.length() && Character.isWhitespace(text.charAt(j))) j++;
        return j < text.length() && text.charAt(j) == '₫';
    }

    // Return the last group only for a complete, consistently grouped nonzero amount.
    int lastThousandsGroup(int first) {
        String lead = word(first);
        if (lead.startsWith("0") || lead.length() > 3 || !digits(lead)) return first;
        int last = first;
        while (last + 1 < size() && word(last + 1).length() == 3 && digits(word(last + 1))
                && start(last + 1) == end(last) + 1 && text.charAt(end(last)) == '.') last++;
        return last;
    }

    // Permit compact VND notation only when the entire message is a well-formed amount.
    boolean groupedCurrency() {
        String value = text.toLowerCase(Locale.ROOT);
        for (String unit : List.of("vnd", "đ", "đồng", "₫")) {
            if (!value.endsWith(unit)) continue;
            var amount = new ChatText(value.substring(0, value.length() - unit.length()));
            int last = amount.size() - 1;
            return last > 0 && !amount.word(0).startsWith("84") && amount.start(0) == 0
                    && amount.end(last) == amount.text.length() && amount.lastThousandsGroup(0) == last;
        }
        return false;
    }

    boolean year(int i) {
        String value = word(i);
        if (value.length() != 4 || !digits(value)) return false;
        int year = Integer.parseInt(value);
        return year >= 1900 && year <= 2099;
    }

    boolean ambiguousNumber() {
        if (size() == 1 && digits(text) && year(0)) return true;
        return size() >= 2 && size() <= 3 && start(0) == 0 && end(size() - 1) == text.length()
                && lastThousandsGroup(0) == size() - 1 && text.length() - size() + 1 <= 8;
    }
    static boolean digits(String value) { return !value.isEmpty() && value.chars().allMatch(Character::isDigit); }
}
