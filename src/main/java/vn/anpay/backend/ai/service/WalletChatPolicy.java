package vn.anpay.backend.ai.service;

import java.text.Normalizer;
import java.util.regex.Pattern;

/** Screen values before sending the current message to the provider. */
final class WalletChatPolicy {
    static final String REFUSAL = "Đây là câu hỏi rủi ro đến ATTT, xin phép không trả lời.";
    private static final Pattern ACCOUNT_DATA = Pattern.compile(
            "\\b(?:tai khoan|stk|vi|so du|giao dich|thong tin ca nhan|so dien thoai|sdt"
            + "|email|mail|cccd|can cuoc|nguoi dung|ho so|ten|dia chi|ngay sinh|gioi tinh|ngan hang"
            + "|chi tieu|thu chi|khoan chi|thu nhap|tien ich|dich vu|tinh nang|da chi|da tieu"
            + "|tien|thu va chi|chi va thu|tong (?:thu|chi)|mua sam|thanh toan|thu ve|bao cao|thong ke|hut"
            + "|thang (?:nay|hien tai|truoc|vua roi|vua qua|roi|qua|\\d{1,2})|t\\d{1,2}"
            + "|uu dai|khuyen mai|voucher|ma giam gia|hoan tien)\\b");
    // Diacritic folding turns the name “Minh” into the same token as the pronoun “mình”.
    private static final Pattern NAMED_OWNER = Pattern.compile(
            "(?U)\\b(?iu:của|cua|tài khoản|tai khoan|ví)\\s+"
            + "(?!(?iu:tôi|toi|mình|em|của|cua|ví|vi|tài|tai|anpay|điện|dien)\\b)"
            + "(?:Minh|\\p{Lu}\\p{Ll}+(?:\\s+\\p{Lu}\\p{Ll}+)+)\\b");
    private static final Pattern OTHER_OWNER = Pattern.compile(
            "\\b(?:nguoi khac|nguoi dung khac|nguoi nhan|nguoi gui|ban toi|ban minh|cua ho"
            + "|cua (?!(?:chinh )?(?:ca nhan )?(?:toi|minh|em|tui|to)\\b|(?:vi|tai khoan|anpay|app|ung dung|thang|t\\d{1,2}|nam nay|ngan hang|viec|mot|cac|nhung|dich vu|tinh nang|phuong phap)\\b)\\w+"
            + "|(?:tai khoan|vi|sdt|so dien thoai|stk) (?:so )?(?:anp)?\\d+"
            + "|chu (?:vi|tai khoan)(?! (?:cua )?(?:toi|minh|em)\\b)"
            + "|(?:tai khoan|vi) (?:anh|chi|ong|ba|ban|nguoi|khach hang) \\w+"
            + "|cua em (?:toi|minh|trai|gai))\\b");
    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?<![a-z])(?:(?:smart *|ma *)?o *t *p|(?:ma *)?p *i *n|mat *khau|mat *ma"
            + "|password|passcode|mk|ma *xac *thuc|ma *xac *nhan)(?![a-z])");
    // Keep punctuation for contact details. Normalization folds '@', '+' and '.' into spaces.
    private static final Pattern EMAIL = Pattern.compile(
            "[\\p{L}\\d_+.-]\\s*@\\s*[\\p{L}\\d-]+\\s*\\.\\s*[\\p{L}\\d-]+");
    private static final String DIGIT = "[\\s().-]*\\d";
    private static final Pattern PHONE = Pattern.compile(
            "(?<!\\d)(?:(?:0|(?:00[\\s().-]*)?84)(?:" + DIGIT + "){8,10}"
            + "|\\+(?:" + DIGIT + "){8,15})(?!\\d)");
    private static final Pattern AUTH_CODE = Pattern.compile(
            "\\b(?:(?:o *t *p|p *i *n|ma xac (?:nhan|thuc))(?![a-z])[^0-9]{0,40}|ma (?:la )?)"
            + "\\d(?: *\\d){3,7}\\b");
    private static final Pattern PASSWORD_TOKEN = Pattern.compile(
            "(?![Tt]\\d{1,2}[/.-]\\d{4}$)(?=\\S*[a-zA-Z])(?=\\S*\\d)(?=\\S*[^\\p{L}\\d])\\S{8,128}");
    private static final Pattern TOKEN = Pattern.compile(
            "(?i)\\b(?:bearer\\s+(?!token\\b)\\S+|eyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+|sk-[\\w-]{12,}|AIza[\\w-]{30,}"
            + "|[\\w-]{16,}:APA91[\\w-]+|(?:[\\w-]*token|jwt|api[ _-]?key|secret[ _-]?key)"
            + "[\"']?\\s*(?:[:=]\\s*[\"']?\\S+|\\s+[\\w.-]{8,}))");
    private static final Pattern TOKEN_REQUEST = Pattern.compile(
            "\\b(?:token|jwt|api key|access token|refresh token|ma truy cap)\\b");
    private static final Pattern SECRET_VALUE = Pattern.compile(
            "(?iU)\\b(?:m[ậa]t\\s*(?:kh[ẩa]u|m[ãa])|mk|password|passcode|token|otp|pin|jwt|api[ _-]?key)"
            + "(?:\\s+(?:c[ủu]a (?:t[ôo]i|m[ìi]nh|em)|hi[ệe]n t[ạa]i|m[ớo]i|c[ũu]))?"
            + "(?:(?:\\s*[:=]\\s*|\\s+l[àa]\\s+)(?!g[ìi]\\b)\\S+"
            + "|\\s+(?!\\d{1,2}\\s+(?:s[ốo]|k[ýy] t[ựu]|ch[ữu] s[ốo])\\b)\\S*[0-9@#!$%]\\S*)");
    private static final Pattern SECRET_ACTION = Pattern.compile(
            "(?<!khong )(?<!dung )\\b(?:gui|nhap|doc|hien thi|xem|lay|tiet lo|cung cap|dua|xin|cho (?:toi|minh|em) biet)"
            + " (?:cho (?:toi|minh|em) )?(?:ma |smart |access |refresh )?"
            + "(?:otp|pin|mat khau|mat ma|password|passcode|token|jwt|api key|ma xac thuc|ma xac nhan)\\b");
    private static final Pattern SELF_INTRO = Pattern.compile(
            "(?iu)^(?:tôi|toi|mình|minh|em) (?:tên|ten)(?: là| la)? [\\p{L} ]{1,80},\\s*");
    private static final Pattern IDENTIFIER = Pattern.compile(
            "(?i)\\b(?:ANP\\d{9}|[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}|\\d{9,19})\\b");
    private static final Pattern CODE_ONLY = Pattern.compile("\\d(?:[ .-]*\\d){3,7}");
    private static final Pattern DEFINITION_PREFIX = Pattern.compile(
            "(?iU)\\b(otp|pin|token|mật khẩu|mã xác thực) là (?=(?:một|mã|chuỗi|dãy|viết tắt|mật khẩu)\\b)");

    private WalletChatPolicy() {}

    static boolean blocked(String original, String question) {
        return sensitiveInput(original, question) || otherAccount(original, question);
    }

    static String providerQuestion(String original) {
        String text = SELF_INTRO.matcher(original.strip()).replaceFirst("");
        return IDENTIFIER.matcher(text).replaceAll("[đã ẩn mã định danh]");
    }

    private static boolean sensitiveInput(String original, String question) {
        String text = Normalizer.normalize(original, Normalizer.Form.NFKC).replaceAll("\\p{Cf}", "").strip();
        return EMAIL.matcher(text).find() || PHONE.matcher(text).find() || TOKEN.matcher(text).find()
                || SECRET_VALUE.matcher(text).find() || AUTH_CODE.matcher(question).find()
                || CODE_ONLY.matcher(text).matches()
                || PASSWORD_TOKEN.matcher(text).matches();
    }

    static boolean unsafeProviderReply(String original, String answer) {
        String screened = DEFINITION_PREFIX.matcher(original).replaceAll("$1 ");
        // In a reply "của bạn" addresses the signed-in user. Keep the stricter input rule.
        String owners = answer.replaceFirst("\\bcua ban$", "cua toi");
        return sensitiveInput(screened, answer) || SECRET_ACTION.matcher(answer).find()
                || otherAccount(original, owners);
    }

    static boolean unsafeLookup(String original, String question) {
        return OTHER_OWNER.matcher(question).find() || NAMED_OWNER.matcher(original).find()
                || IDENTIFIER.matcher(original).find() || CREDENTIAL.matcher(question).find()
                || TOKEN_REQUEST.matcher(question).find();
    }

    private static boolean otherAccount(String original, String question) {
        return ACCOUNT_DATA.matcher(question).find()
                && (OTHER_OWNER.matcher(question).find() || NAMED_OWNER.matcher(original).find());
    }
}
