package vn.anpay.backend.ai.service;

import org.springframework.stereotype.Service;
import vn.anpay.backend.common.security.CurrentUser;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class FinancialAiService {
    private static final Pattern MARKS_AND_FORMATTING = Pattern.compile("[\\p{M}\\p{Cf}]+");
    private static final Pattern WORD_SEPARATOR = Pattern.compile("[^a-z0-9]+");
    private static final Pattern POLITE_START = Pattern.compile(
            "^(?:(?:ban oi|xin chao|nho ban|ban co the|vui long|lam on|ban hay|ban giup) ){1,3}");
    private static final Pattern POLITE_END = Pattern.compile(
            "(?: (?:duoc khong|giup (?:toi|minh|em)|nhe|voi|a|vay|cam on|cam on ban)){1,3}$");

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

    private final AccountChatService accounts;
    private final MonthlyActivityChat activity;
    private final OpenAiClient openAi;

    public FinancialAiService(AccountChatService accounts, MonthlyActivityChat activity, OpenAiClient openAi) {
        this.accounts = accounts;
        this.activity = activity;
        this.openAi = openAi;
    }

    public String chat(CurrentUser user, String userMessage) {
        String question = normalize(userMessage);
        String guidance = WalletChatPolicy.localReply(userMessage, question);
        if (guidance != null) return guidance;
        // Check the full message for private values before removing conversational phrases.
        String request = POLITE_END.matcher(POLITE_START.matcher(question).replaceFirst("")).replaceFirst("");
        String personal = accounts.reply(user.userId(), request);
        if (personal != null) {
            activity.clear(user);
            return personal;
        }
        String report = activity.reply(user, request);
        if (report != null) return report;
        activity.clear(user);
        String navigation = WalletChatPolicy.navigationHelp(question);
        if (navigation != null) return navigation;
        if (WALLET_QUESTIONS.contains(question)) {
            return "Ví AnPay giúp bạn quản lý số tiền trong ví và xem số dư khả dụng.";
        }
        if (AVAILABLE_BALANCE_QUESTIONS.contains(question)) {
            return "Số dư khả dụng là số tiền hiện có thể sử dụng trong ví.";
        }
        // Send only the current screened question, never a principal, query result or chat history.
        String answer = openAi.generateContent(WalletChatPolicy.providerQuestion(userMessage));
        return WalletChatPolicy.unsafeProviderReply(answer, normalize(answer))
                ? "Mình chưa thể đưa ra hướng dẫn phù hợp. Bạn thử hỏi theo cách khác nhé." : answer;
    }

    private static String normalize(String message) {
        String decomposed = Normalizer.normalize(message, Normalizer.Form.NFKD)
                .toLowerCase(Locale.ROOT).replace('đ', 'd');
        String withoutDiacritics = MARKS_AND_FORMATTING.matcher(decomposed).replaceAll("");
        return WORD_SEPARATOR.matcher(withoutDiacritics).replaceAll(" ").trim();
    }
}
