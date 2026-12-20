package vn.anpay.backend.ai.service;

import org.springframework.stereotype.Service;
import vn.anpay.backend.common.security.CurrentUser;

import java.text.Normalizer;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.regex.Pattern;

@Service
public class FinancialAiService {
    private static final Pattern MARKS_AND_FORMATTING = Pattern.compile("[\\p{M}\\p{Cf}]+");
    private static final Pattern WORD_SEPARATOR = Pattern.compile("[^a-z0-9]+");
    private static final int MAX_CALLS = 6;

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
        if (WalletChatPolicy.blocked(userMessage, question)) return WalletChatPolicy.REFUSAL;

        // Only report metadata crosses this boundary. Account lookups happen after the decision.
        var context = activity.context(user);
        var turn = openAi.interpret(WalletChatPolicy.providerQuestion(userMessage), context);
        if (turn instanceof OpenAiClient.Lookup batch) {
            if (WalletChatPolicy.unsafeLookup(userMessage, question)) return WalletChatPolicy.REFUSAL;
            return runTools(user, context.currentMonth(), batch);
        }
        var decision = (ChatDecision) turn;
        var intent = decision.intent();
        if (intent == ChatDecision.Intent.REFUSE) return WalletChatPolicy.REFUSAL;
        if (intent.hasAnswer() && WalletChatPolicy.unsafeProviderReply(decision.answer(), normalize(decision.answer()))) {
            return "Mình chưa thể đưa ra hướng dẫn phù hợp. Bạn thử hỏi theo cách khác nhé.";
        }
        if (intent == ChatDecision.Intent.GENERAL) {
            activity.clear(user);
            return decision.answer();
        }
        if (intent == ChatDecision.Intent.CLARIFY) {
            return decision.period().equals("UNSPECIFIED") ? decision.answer()
                    : activity.reply(user, decision, context.currentMonth());
        }
        throw OpenAiClient.invalidResponse("initial_intent");
    }

    private record LookupKey(ChatDecision.Intent intent, YearMonth month) {}

    private String runTools(CurrentUser user, YearMonth now, OpenAiClient.Lookup batch) {
        if (batch.calls().isEmpty() || batch.calls().size() > MAX_CALLS) {
            throw OpenAiClient.invalidResponse("batch_size");
        }
        // Validate the entire plan before reading any account data.
        var seen = new HashSet<LookupKey>();
        var months = new HashSet<YearMonth>();
        for (var call : batch.calls()) {
            var request = call.request();
            YearMonth month = request.intent().monthly()
                    ? MonthlyActivityChat.resolveMonth(request.period(), now) : null;
            if (month != null) months.add(month);
            if (!seen.add(new LookupKey(request.intent(), month)) || months.size() > 2) {
                throw OpenAiClient.invalidResponse("duplicate_or_excess_periods");
            }
        }

        var reports = new ArrayList<MonthlyActivityChat.Report>();
        var results = new ArrayList<String>();
        for (var call : batch.calls()) {
            var request = call.request();
            if (request.intent().monthly()) {
                var report = activity.lookup(user, request, now);
                reports.add(report);
                results.add(report.text());
            } else {
                results.add(accounts.reply(user.userId(), request.intent()));
            }
        }
        String comparison = MonthlyActivityChat.compare(reports, now);
        if (!comparison.isBlank()) results.add(comparison);
        activity.remember(user, reports);
        return String.join("\n\n", results);
    }

    private static String normalize(String message) {
        String decomposed = Normalizer.normalize(message, Normalizer.Form.NFKD)
                .toLowerCase(Locale.ROOT).replace('đ', 'd');
        String withoutDiacritics = MARKS_AND_FORMATTING.matcher(decomposed).replaceAll("");
        return WORD_SEPARATOR.matcher(withoutDiacritics).replaceAll(" ").trim();
    }
}
