package vn.anpay.backend.ai.service;

import org.springframework.stereotype.Service;
import vn.anpay.backend.wallet.repository.WalletRepository;

import java.text.Normalizer;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class FinancialAiService {
    private static final Locale VIETNAMESE = Locale.forLanguageTag("vi-VN");
    private static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");
    private static final Pattern WORD_SEPARATOR = Pattern.compile("[^a-z0-9]+");
    private static final String REFUSAL = "Đây là câu hỏi rủi ro đến ATTT, xin phép không trả lời.";

    private static final Set<String> BALANCE_QUESTIONS = Set.of(
            "so du", "so du kha dung", "so du hien tai", "so du hien tai cua toi",
            "so du hien tai cua toi la bao nhieu", "vi con bao nhieu", "vi cua toi con bao nhieu tien",
            "tien trong vi", "xem so du", "kiem tra so du",
            "cho toi xem so du", "so du vi cua toi la bao nhieu", "so du vi", "so du vi anpay",
            "so du cua toi", "so du kha dung cua toi", "so du kha dung hien tai",
            "so du kha dung cua vi", "so du kha dung cua toi la bao nhieu",
            "xem so du vi", "kiem tra so du vi", "kiem tra so du kha dung", "tra cuu so du",
            "tra cuu so du vi", "xem tien trong vi", "vi con bao nhieu tien",
            "vi toi con bao nhieu tien", "vi anpay con bao nhieu tien", "trong vi con bao nhieu tien",
            "vi cua toi con bao nhieu", "so du hien tai la bao nhieu"
    );
    private static final Set<String> WALLET_QUESTIONS = Set.of(
            "vi la gi", "vi anpay la gi", "vi dien tu la gi", "vi dung de lam gi", "vi anpay dung de lam gi",
            "vi dien tu dung de lam gi", "vi co chuc nang gi", "vi anpay co chuc nang gi",
            "cong dung cua vi", "cong dung cua vi anpay", "gioi thieu ve vi anpay",
            "cho toi biet vi anpay la gi", "the nao la vi dien tu", "vi dien tu anpay la gi"
    );
    private static final Set<String> AVAILABLE_BALANCE_QUESTIONS = Set.of(
            "so du kha dung la gi", "so du kha dung nghia la gi", "the nao la so du kha dung",
            "so du vi la gi", "so du trong vi la gi", "so du kha dung trong vi la gi",
            "so du kha dung cua vi la gi", "giai thich so du kha dung", "y nghia cua so du kha dung",
            "dinh nghia so du kha dung"
    );
    private static final Set<String> WALLET_SAFETY_QUESTIONS = Set.of(
            "bao mat vi", "bao ve vi", "cach bao mat vi", "cach bao ve vi",
            "lam sao de bao ve vi", "lam sao de bao mat vi", "giu an toan cho vi",
            "cach giu an toan cho vi", "lam gi khi nghi ngo lo ma pin vi",
            "bao mat vi anpay", "bao ve vi anpay", "giu an toan cho vi anpay", "bao mat vi the nao",
            "bao ve vi the nao", "giu vi an toan the nao", "lam the nao de bao mat vi",
            "lam the nao de bao ve vi", "meo bao mat vi", "meo bao ve vi",
            "luu y bao mat vi", "luu y khi su dung vi anpay", "cach dung vi an toan",
            "su dung vi an toan", "an toan khi dung vi", "cach bao mat vi dien tu"
    );

    private final WalletRepository wallets;

    public FinancialAiService(WalletRepository wallets) {
        this.wallets = wallets;
    }

    public String chat(UUID userId, String userMessage) {
        String question = normalize(userMessage);
        if (BALANCE_QUESTIONS.contains(question)) {
            return wallets.findByUserId(userId)
                    .map(wallet -> "Số dư khả dụng của ví đang đăng nhập là "
                            + NumberFormat.getIntegerInstance(VIETNAMESE).format(wallet.availableBalance) + " VND.")
                    .orElse("Ví của tài khoản đang đăng nhập chưa được thiết lập.");
        }
        if (WALLET_QUESTIONS.contains(question)) {
            return "Ví AnPay giúp bạn quản lý số tiền trong ví và xem số dư khả dụng.";
        }
        if (AVAILABLE_BALANCE_QUESTIONS.contains(question)) {
            return "Số dư khả dụng là số tiền hiện có thể sử dụng trong ví.";
        }
        if (WALLET_SAFETY_QUESTIONS.contains(question)) {
            return "Giữ kín mật khẩu, mã PIN và OTP. Nếu nghi ngờ lộ mã PIN, hãy liên hệ bộ phận hỗ trợ AnPay.";
        }
        return REFUSAL;
    }

    private static String normalize(String message) {
        String decomposed = Normalizer.normalize(message.toLowerCase(Locale.ROOT).replace('đ', 'd'),
                Normalizer.Form.NFD);
        String withoutDiacritics = DIACRITICS.matcher(decomposed).replaceAll("");
        return WORD_SEPARATOR.matcher(withoutDiacritics).replaceAll(" ").trim();
    }
}
