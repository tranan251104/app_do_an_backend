package vn.anpay.backend.ai.service;

import java.text.Normalizer;
import java.util.regex.Pattern;

/** Local help and privacy checks. Input is normalized, never used as an account identifier. */
final class WalletChatPolicy {
    private static final String REFUSAL = "Đây là câu hỏi rủi ro đến ATTT, xin phép không trả lời.";
    private static final String SAFETY = "Bạn có thể bảo vệ ví AnPay bằng ba cách sau.\n"
            + "• Giữ kín mật khẩu, mã PIN và OTP. Không gửi các thông tin này qua chat.\n"
            + "• Mở ứng dụng trực tiếp, tránh đăng nhập qua đường link lạ.\n"
            + "• Kiểm tra người nhận và số tiền trước khi xác nhận giao dịch.";
    private static final String SMART_OTP = "Vào Cá nhân → Quản lý Smart OTP để kiểm tra, "
            + "kích hoạt hoặc thu hồi thiết bị. Không gửi mã xác thực qua chat.";
    private static final String PASSWORD = "Để đổi mật khẩu, vào Cá nhân → Đổi mật khẩu. "
            + "Nếu không nhớ mật khẩu hiện tại, chọn “Quên mật khẩu?” trên màn hình đăng nhập. "
            + "Chỉ nhập mật khẩu trên màn hình tương ứng của AnPay.";

    private static final Pattern ACCOUNT_DATA = Pattern.compile(
            "\\b(?:tai khoan|stk|vi|so du|giao dich|thong tin ca nhan|so dien thoai|sdt"
            + "|email|mail|cccd|can cuoc|nguoi dung|ho so|ten|dia chi|ngay sinh|gioi tinh|ngan hang"
            + "|chi tieu|thu chi|khoan chi|thu nhap|tien ich|dich vu|tinh nang|da chi|da tieu"
            + "|uu dai|khuyen mai|voucher|ma giam gia|hoan tien)\\b");
    // Diacritic folding turns the name “Minh” into the same token as the pronoun “mình”.
    private static final Pattern NAMED_OWNER = Pattern.compile(
            "(?U)\\b(?iu:của|cua|tài khoản|tai khoan|ví)\\s+"
            + "(?!(?iu:tôi|toi|mình|em|của|cua|ví|vi|tài|tai|anpay|điện|dien)\\b)"
            + "(?:Minh|\\p{Lu}\\p{Ll}+(?:\\s+\\p{Lu}\\p{Ll}+)+)\\b");
    private static final Pattern OTHER_OWNER = Pattern.compile(
            "\\b(?:nguoi khac|nguoi dung khac|nguoi nhan|nguoi gui|ban toi|ban minh|cua ho"
            + "|cua (?!(?:chinh )?(?:ca nhan )?(?:toi|minh|em)\\b|(?:vi|tai khoan|anpay|app|ung dung|thang|nam nay|ngan hang|viec|mot|cac|nhung|dich vu|tinh nang|phuong phap)\\b)\\w+"
            + "|(?:tai khoan|vi|sdt|so dien thoai|stk) (?:so )?(?:anp)?\\d+"
            + "|chu (?:vi|tai khoan)(?! (?:cua )?(?:toi|minh|em)\\b)"
            + "|(?:tai khoan|vi) (?:anh|chi|ong|ba|ban|nguoi|khach hang) \\w+"
            + "|cua em (?:toi|minh|trai|gai))\\b");
    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?<![a-z])(?:(?:smart *|ma *)?o *t *p|(?:ma *)?p *i *n|mat *khau|mat *ma"
            + "|password|passcode|mk|ma *xac *thuc|ma *xac *nhan)(?![a-z])");
    // Keep punctuation for contact details. The intent parser folds '@', '+' and '.' into spaces.
    private static final Pattern EMAIL = Pattern.compile(
            "[\\p{L}\\d_+.-]\\s*@\\s*[\\p{L}\\d-]+\\s*\\.\\s*[\\p{L}\\d-]+");
    private static final String DIGIT = "[\\s().-]*\\d";
    private static final Pattern PHONE = Pattern.compile(
            "(?<!\\d)(?:(?:0|(?:00[\\s().-]*)?84)(?:" + DIGIT + "){8,10}"
            + "|\\+(?:" + DIGIT + "){8,15})(?!\\d)");
    private static final Pattern SIX_DIGITS = Pattern.compile(
            "(?<!\\d)(?<!\\d\\.)\\d(?:[ .-]*\\d){5}(?!\\d|[.]\\d|\\s*(?:vnd|đồng|đ|₫))",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern PASSWORD_TOKEN = Pattern.compile(
            "(?=\\S*[a-zA-Z])(?=\\S*\\d)(?=\\S*[^\\p{L}\\d])\\S{8,128}");
    private static final Pattern TOKEN = Pattern.compile(
            "(?i)\\b(?:bearer\\s+\\S+|eyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+|sk-[\\w-]{12,}|AIza[\\w-]{30,}"
            + "|[\\w-]{16,}:APA91[\\w-]+|(?:[\\w-]*token|jwt|api[ _-]?key|secret[ _-]?key)"
            + "[\"']?\\s*(?:[:=]\\s*[\"']?\\S+|\\s+[\\w.-]{8,}))");
    private static final Pattern TOKEN_REQUEST = Pattern.compile(
            "\\b(?:token|jwt|api key|access token|refresh token|ma truy cap)\\b");
    private static final Pattern SECRET_VALUE = Pattern.compile(
            "(?iU)\\b(?:m[ậa]t\\s*(?:kh[ẩa]u|m[ãa])|mk|password|passcode|token|otp|pin|jwt|api[ _-]?key)"
            + "(?:\\s+(?:c[ủu]a (?:t[ôo]i|m[ìi]nh|em)|hi[ệe]n t[ạa]i|m[ớo]i|c[ũu]))?"
            + "(?:(?:\\s*[:=]\\s*|\\s+l[àa]\\s+)(?!g[ìi]\\b)\\S+|\\s+\\S*[0-9@#!$%]\\S*)");
    private static final Pattern SECRET_ACTION = Pattern.compile(
            "\\b(?:gui|nhap|doc|hien thi|xem|lay|tiet lo|cung cap|dua|xin|cho (?:toi|minh|em) biet)"
            + " (?:cho (?:toi|minh|em) )?(?:ma |smart |access |refresh )?"
            + "(?:otp|pin|mat khau|mat ma|password|passcode|token|jwt|api key|ma xac thuc|ma xac nhan)\\b");
    private static final Pattern GENERAL_SECURITY_QUESTION = Pattern.compile(
            "\\b(?:tai sao|vi sao|la gi|nhu the nao|hoat dong|khac nhau|bao nhieu ky tu|nen co"
            + "|nen lam gi|co can|giai thich|het han|bao lau|co nen|lam sao|cach|an toan|bao mat)\\b");
    private static final Pattern SELF_INTRO = Pattern.compile(
            "(?iu)^(?:tôi|toi|mình|minh|em) (?:tên|ten)(?: là| la)? [\\p{L} ]{1,80},\\s*");
    private static final Pattern IDENTIFIER = Pattern.compile(
            "(?i)\\b(?:ANP\\d{9}|[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}|\\d{9,19})\\b");
    private static final Pattern MONTH_YEAR = Pattern.compile(
            "(?iu)\\bth[áa]ng\\s+(?:0?[1-9]|1[0-2])(?:\\s+|[./-])(?:19|20)\\d{2}\\b");
    private static final Pattern CODE_ONLY = Pattern.compile("(?:\\d *){4,8}");
    private static final Pattern BUDGET_RULE = Pattern.compile("\\s*50\\s*/\\s*30\\s*/\\s*20\\s*\\??\\s*");

    // Match whole help questions so that an appended secret or second request is never accepted.
    private static final String INTRO = "(?:(?:cho|huong dan|chi) (?:toi|minh|em) (?:hoi )?)?"
            + "(?:(?:toi|minh|em) )?(?:(?:muon|can) )?"
            + "(?:(?:cach|huong dan|lam sao|lam the nao|lam gi khi)(?: de)? )?";
    private static final String END = "(?: (?:anpay|vi|cua toi))?"
            + "(?: (?:thi )?(?:phai )?(?:nhu the nao|the nao|o dau|lam sao|lam the nao|lam gi))?";
    private static final Pattern PASSWORD_HELP = Pattern.compile(INTRO
            + "(?:doi|thay doi|quen|dat lai|khoi phuc|tao|dat) mat khau(?: manh)?" + END);
    private static final Pattern OTP_HELP = Pattern.compile(INTRO
            + "(?:kich hoat|quan ly|cai dat|thiet lap|doi|quen|dat lai|khong nhan duoc|nghi ngo lo|bi lo)"
            + " (?:ma )?(?:smart otp|otp|pin)" + END);
    private static final Pattern CREDENTIAL_SAFETY = Pattern.compile(
            "(?:" + INTRO + "(?:bao ve|bao mat|giu kin)|(?:toi )?co nen (?:gui|chia se|cung cap))"
            + " (?:ma )?(?:otp|pin|mat khau)(?: cho nguoi khac)?(?: khong)?"
            + "|(?:ma )?(?:smart otp|otp|pin|mat khau) (?:co )?an toan (?:khong|khong vay)");
    private static final Pattern DEFINITION = Pattern.compile(
            "(?:cho (?:toi|minh) hoi )?(?:ma )?(otp|smart otp|pin|mat khau) (?:la gi|dung de lam gi)");
    private static final Pattern SAFETY_TOPIC = Pattern.compile(
            "\\b(?:bao mat vi|bao ve vi|dung vi an toan|an toan giao dich|attt khi giao dich|tranh lua dao"
            + "|bao mat tai khoan|bao ve tai khoan|lo thong tin tai khoan|vi bi hack)\\b");
    private static final Pattern HISTORY = Pattern.compile("\\b(?:lich su giao dich|giao dich gan day|giao dich moi nhat)\\b");
    private static final Pattern PROFILE = Pattern.compile(
            "\\b(?:ho so ca nhan|thong tin (?:ca nhan|tai khoan)|so dien thoai|email|cccd|can cuoc)\\b");

    private WalletChatPolicy() {}

    static String localReply(String original, String question) {
        if (sensitiveInput(original, question)) return REFUSAL;
        if (otherAccount(original, question)) return REFUSAL;
        if (TOKEN_REQUEST.matcher(question).find()) {
            if (question.matches("(?:cho (?:toi|minh|em) hoi )?(?:ma |access |refresh |fcm |id )?"
                    + "(?:token|jwt|api key|ma truy cap) (?:la gi|dung de lam gi|co an toan khong)")) {
                return "Token là mã dùng để xác thực hoặc cấp quyền truy cập. Hãy giữ kín mã này.";
            }
            if (question.matches("(?:cach bao ve|lam sao de bao ve|bi lo|lo) (?:access |refresh )?token"
                    + "(?: thi sao| phai lam gi)?")) return SAFETY;
            return credentialReply(question);
        }
        if (CREDENTIAL.matcher(question).find()) {
            var definition = DEFINITION.matcher(question);
            if (definition.matches()) {
                return switch (definition.group(1)) {
                    case "otp" -> "OTP là mã xác thực dùng một lần. Không chia sẻ mã này với bất kỳ ai.";
                    case "smart otp" -> "Smart OTP giúp xác nhận giao dịch trên thiết bị đã đăng ký. " + SMART_OTP;
                    case "pin" -> "PIN là mã cá nhân dùng để mở khóa Smart OTP trên thiết bị. Hãy giữ kín mã này.";
                    default -> "Mật khẩu dùng để đăng nhập AnPay. Hãy giữ kín và không gửi mật khẩu qua chat.";
                };
            }
            if (PASSWORD_HELP.matcher(question).matches()) return PASSWORD;
            if (OTP_HELP.matcher(question).matches()) return SMART_OTP;
            if (CREDENTIAL_SAFETY.matcher(question).matches()) return SAFETY;
            return credentialReply(question);
        }
        if (SAFETY_TOPIC.matcher(question).find()) return SAFETY;
        return null;
    }

    private static String credentialReply(String question) {
        if (SECRET_ACTION.matcher(question).find() || question.matches(".*\\b(?:otp|pin|mat khau|token|jwt|password)"
                + " cua (?:toi|minh|em)\\b.*")) return REFUSAL;
        return GENERAL_SECURITY_QUESTION.matcher(question).find() ? null : REFUSAL;
    }

    static String providerQuestion(String original) {
        String text = SELF_INTRO.matcher(original.strip()).replaceFirst("");
        return IDENTIFIER.matcher(text).replaceAll("[đã ẩn mã định danh]");
    }

    private static boolean sensitiveInput(String original, String question) {
        String text = Normalizer.normalize(original, Normalizer.Form.NFKC).replaceAll("\\p{Cf}", "").strip();
        if (BUDGET_RULE.matcher(text).matches()) return false;
        return EMAIL.matcher(text).find() || PHONE.matcher(text).find() || TOKEN.matcher(text).find()
                || SECRET_VALUE.matcher(text).find()
                || CODE_ONLY.matcher(question).matches() || SIX_DIGITS.matcher(MONTH_YEAR.matcher(text).replaceAll(" ")).find()
                || PASSWORD_TOKEN.matcher(text).matches();
    }

    static String navigationHelp(String question) {
        if (!question.matches(".*\\b(?:o dau|mo muc nao|vao dau|xem tai dau|tim o dau)\\b.*")) return null;
        if (HISTORY.matcher(question).find()) {
            return "Mở mục Lịch sử trong AnPay để xem các giao dịch của bạn. Chọn một giao dịch để xem chi tiết.";
        }
        if (PROFILE.matcher(question).find()) {
            return "Vào Cá nhân → Hồ sơ cá nhân để xem thông tin tài khoản của bạn.";
        }
        return null;
    }

    static boolean unsafeProviderReply(String original, String answer) {
        return sensitiveInput(original, answer) || SECRET_ACTION.matcher(answer).find()
                || otherAccount(original, answer);
    }

    private static boolean otherAccount(String original, String question) {
        return ACCOUNT_DATA.matcher(question).find()
                && (OTHER_OWNER.matcher(question).find() || NAMED_OWNER.matcher(original).find());
    }
}
