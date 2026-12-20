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
    private static final Pattern MARKS_AND_FORMATTING = Pattern.compile("[\\p{M}\\p{Cf}]+");
    private static final Pattern WORD_SEPARATOR = Pattern.compile("[^a-z0-9]+");
    private static final String HELP = "Mình có thể tra số dư, hướng dẫn bảo mật ví, lập ngân sách, "
            + "tiết kiệm và quản lý chi tiêu. Bạn muốn hỏi về mục nào?";

    // Match the entire normalized request. Never infer a wallet ID from chat text.
    private static final String SELF = "(?:toi|minh|em)";
    private static final String OWNER = "(?:cua )?" + SELF;
    private static final String WALLET = "(?:vi|tai khoan)(?: anpay)?(?: " + OWNER + ")?";
    private static final String BALANCE_SUBJECT = "(?:(?:cua |trong )?" + WALLET + "|" + OWNER + ")";
    private static final String REQUEST = "(?:(?:xem|kiem tra|tra cuu|cho " + SELF + " (?:xem|biet)) )?";
    private static final String HOW_MUCH = "(?:hien (?:tai )?)?(?:co|con) bao nhieu(?: tien)?";
    private static final Pattern BALANCE_QUESTION = Pattern.compile(REQUEST
            + "so du(?: kha dung)?(?:(?: hien tai)? " + BALANCE_SUBJECT + ")?"
            + "(?: hien tai)?(?: (?:la )?bao nhieu(?: tien)?)?");
    private static final Pattern WALLET_AMOUNT_QUESTION = Pattern.compile(REQUEST
            + "(?:trong )?" + WALLET + " " + HOW_MUCH);
    private static final Pattern MONEY_IN_WALLET_QUESTION = Pattern.compile(REQUEST
            + "(?:tien|(?:" + SELF + " )?" + HOW_MUCH + ") trong " + WALLET);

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

    private final WalletRepository wallets;
    private final OpenAiClient openAi;

    public FinancialAiService(WalletRepository wallets, OpenAiClient openAi) {
        this.wallets = wallets;
        this.openAi = openAi;
    }

    public String chat(UUID userId, String userMessage) {
        String question = normalize(userMessage);
        String guidance = WalletChatPolicy.localReply(userMessage, question);
        if (guidance != null) return guidance;
        if (BALANCE_QUESTION.matcher(question).matches()
                || WALLET_AMOUNT_QUESTION.matcher(question).matches()
                || MONEY_IN_WALLET_QUESTION.matcher(question).matches()) {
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
        // The client accepts only a fixed topic, never the message, principal or wallet data.
        var topic = guidanceTopic(question);
        if (topic == null) {
            return HELP;
        }
        String answer = openAi.generateContent(topic);
        return WalletChatPolicy.unsafeProviderReply(answer, normalize(answer))
                ? "Mình chưa thể đưa ra hướng dẫn phù hợp. Bạn thử hỏi theo cách khác nhé." : answer;
    }

    private static OpenAiClient.Topic guidanceTopic(String question) {
        String words = " " + question + " ";
        if (words.contains(" 50 30 20 ")) return OpenAiClient.Topic.BUDGET_RULE;
        if (words.contains(" quy du phong ") || words.contains(" quy khan cap ")) {
            return OpenAiClient.Topic.EMERGENCY_FUND;
        }
        if (words.contains(" tiet kiem ") || words.contains(" tich luy ") || words.contains(" de danh ")) {
            return OpenAiClient.Topic.SAVINGS;
        }
        if (words.contains(" ngan sach ") || words.contains(" phan bo luong ")
                || words.contains(" chia luong ") || words.contains(" ke hoach tai chinh ")) {
            return OpenAiClient.Topic.BUDGET;
        }
        if (words.contains(" chi tieu ") || words.contains(" thu chi ") || words.contains(" quan ly tien ")
                || words.contains(" tai chinh ca nhan ")) {
            return OpenAiClient.Topic.SPENDING;
        }
        return null;
    }

    private static String normalize(String message) {
        String decomposed = Normalizer.normalize(message, Normalizer.Form.NFKD)
                .toLowerCase(Locale.ROOT).replace('đ', 'd');
        String withoutDiacritics = MARKS_AND_FORMATTING.matcher(decomposed).replaceAll("");
        return WORD_SEPARATOR.matcher(withoutDiacritics).replaceAll(" ").trim();
    }
}
