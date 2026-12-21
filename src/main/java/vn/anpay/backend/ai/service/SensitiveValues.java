package vn.anpay.backend.ai.service;

import java.util.Locale;
import java.util.StringTokenizer;

/** Local checks for contact details and authentication data. Never log a matched value. */
final class SensitiveValues {
    private SensitiveValues() {}

    static boolean contains(ChatText t) {
        String text = t.text.toLowerCase(Locale.ROOT);
        var joined = new StringBuilder();
        text.codePoints().filter(c -> !Character.isWhitespace(c)).forEach(joined::appendCodePoint);
        String compact = joined.toString();
        // The whole message must be a grouped amount with a unit. Mixed input still gets every check.
        if (t.groupedCurrency()) return false;
        if (email(compact) || phone(t) || token(text)) return true;
        String code = compact.replace("-", "").replace(".", "");
        if (code.length() >= 4 && code.length() <= 8 && ChatText.digits(code)) return true;
        if (text.length() >= 8 && text.length() <= 128 && text.chars().noneMatch(Character::isWhitespace)
                && text.chars().anyMatch(Character::isDigit) && text.chars().anyMatch(Character::isLetter)
                && text.chars().anyMatch(c -> !Character.isLetterOrDigit(c))
                && !(t.size() == 2 && t.word(0).startsWith("t") && t.word(0).length() <= 3
                && ChatText.digits(t.word(0).substring(1)) && t.word(1).length() == 4 && ChatText.digits(t.word(1)))) {
            return true;
        }
        for (int i = 0; i < t.size(); i++) {
            String word = t.word(i);
            if (i + 1 < t.size() && (word.endsWith("token") || word.equals("jwt")
                    || word.equals("key") || word.equals("password") || word.equals("passcode"))) {
                String gap = t.text.substring(t.end(i), t.start(i + 1));
                if (gap.contains("=") || gap.contains(":")) return true;
            }
            if (word.length() >= 7 && (word.startsWith("otp") || word.startsWith("pin"))
                    && ChatText.digits(word.substring(3))) return true;
            if (ChatText.digits(word)) {
                if (word.length() >= 8 && !t.currencyAfter(i)) return true;
                if (numericCode(t, i)) return true;
                i = t.lastThousandsGroup(i);
            }
            // Alphanumeric values pasted into a longer sentence.
            if (word.length() >= 6 && word.chars().anyMatch(Character::isDigit)
                    && word.chars().anyMatch(Character::isLetter)
                    && !word.startsWith("anp") && !amountWithUnit(word)) return true;
        }
        return false;
    }

    static boolean amountWithUnit(String word) {
        int end = 0;
        while (end < word.length() && Character.isDigit(word.charAt(end))) end++;
        String unit = word.substring(end);
        return end > 0 && (unit.equals("vnd") || unit.equals("d") || unit.equals("dong"));
    }

    // A field label may be separated into initials by punctuation or spaces.
    private static boolean codeLabel(ChatText t, int end) {
        String word = t.word(end);
        if (word.equals("otp") || word.equals("pin") || word.equals("smartotp")) return true;
        if (word.length() != 1 || t.word(end - 1).length() != 1 || t.word(end - 2).length() != 1) return false;
        String initials = t.word(end - 2) + t.word(end - 1) + word;
        return initials.equals("otp") || initials.equals("pin");
    }

    private static boolean numericCode(ChatText t, int i) {
        int last = i;
        int length = t.word(i).length();
        while (length < 4 && ChatText.digits(t.word(last + 1))) length += t.word(++last).length();
        if (length < 4 || length > 8) return false;
        // Technical labels have priority over an ambiguous year or unit.
        if (codeLabel(t, i - 1)) return true;
        if (last == i + 1 && t.year(last)) return false;
        if (t.currencyAfter(t.lastThousandsGroup(i))) {
            // A nearby code label followed by an assigned number can still contain a secret.
            return i >= 2 && codeLabel(t, i - 2) && t.word(i).length() >= 4;
        }
        if (last != i) {
            for (int j = i; j < last; j++) {
                if (t.word(j).length() > 3 || t.word(j + 1).length() > 3) return false;
                String gap = t.text.substring(t.end(j), t.start(j + 1));
                if (!gap.isBlank() && !gap.equals("-") && !gap.equals(".")) return false;
            }
            if (t.lastThousandsGroup(i) > i) {
                for (int j = Math.max(0, i - 6); j < i; j++) {
                    if (codeLabel(t, j)) return true;
                }
                return false;
            }
            return true;
        }
        return false;
    }

    // Do not forward a possible code unless the model recognizes an amount or
    // the input uses a date/currency format. Explicit technical codes win above.
    static boolean ambiguousCode(ChatText t, int i) {
        String word = t.word(i);
        return word.length() >= 4 && word.length() <= 8 && ChatText.digits(word)
                && !t.year(i) && !t.currencyAfter(t.lastThousandsGroup(i));
    }

    private static boolean email(String s) {
        for (int at = s.indexOf('@', 1); at > 0; at = s.indexOf('@', at + 1)) {
            int i = at + 1;
            while (i < s.length() && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '-')) i++;
            if (i > at + 1 && i + 1 < s.length() && s.charAt(i) == '.' && Character.isLetterOrDigit(s.charAt(i + 1))) return true;
        }
        return false;
    }

    private static boolean phone(ChatText t) {
        String s = t.text;
        int word = 0;
        for (int i = 0; i < s.length(); i++) {
            boolean plus = s.charAt(i) == '+';
            if (!plus && !Character.isDigit(s.charAt(i))) continue;
            while (word < t.size() && t.start(word) < i) word++;
            if (!plus && word < t.size() && t.start(word) == i) {
                int last = t.lastThousandsGroup(word);
                if (last > word && t.currencyAfter(last) && !t.word(word).startsWith("84")) {
                    i = t.end(last) - 1;
                    continue;
                }
            }
            int count = 0;
            var digits = new StringBuilder();
            for (int j = plus ? i + 1 : i; j < s.length() && count < 16; j++) {
                char c = s.charAt(j);
                if (Character.isDigit(c)) {
                    digits.append(c);
                    count++;
                } else if (!Character.isWhitespace(c) && "().-".indexOf(c) < 0) break;
            }
            String number = digits.toString();
            if (plus && count >= 8 && count <= 15 || number.startsWith("0") && count >= 9 && count <= 11
                    || number.startsWith("84") && count >= 10 && count <= 12
                    || number.startsWith("0084") && count >= 12 && count <= 14) return true;
            while (i + 1 < s.length() && Character.isDigit(s.charAt(i + 1))) i++;
        }
        return false;
    }

    private static boolean token(String text) {
        var tokens = new StringTokenizer(text);
        String prev = "";
        while (tokens.hasMoreTokens()) {
            String part = tokens.nextToken();
            int jwt = part.indexOf("eyj");
            int dot = part.indexOf('.', Math.max(0, jwt));
            if (jwt >= 0 && dot > jwt && part.indexOf('.', dot + 1) > dot + 1
                    || part.contains("sk-") && part.length() - part.indexOf("sk-") >= 15
                    || part.contains("aiza") && part.length() >= 34 || part.contains(":apa91")
                    || prev.equals("bearer") && !part.startsWith("token")
                    || (prev.endsWith("token") || prev.equals("jwt") || prev.equals("api_key"))
                    && part.length() >= 8 && part.chars().allMatch(c -> c < 128
                    && (Character.isLetterOrDigit(c) || "._-".indexOf(c) >= 0))) return true;
            prev = part;
        }
        return false;
    }
}
