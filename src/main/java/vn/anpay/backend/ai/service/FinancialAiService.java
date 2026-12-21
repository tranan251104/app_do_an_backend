package vn.anpay.backend.ai.service;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.anpay.backend.common.exception.BusinessException;
import vn.anpay.backend.common.security.CurrentUser;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import static vn.anpay.backend.ai.service.ChatDecision.Intent.*;

@Service
public class FinancialAiService {
    private static final int MAX_CALLS = 6;

    private static final WalletChatPolicy PRIVACY = WalletChatPolicy.bundled();
    private final AccountChatService accounts;
    private final MonthlyActivityChat activity;
    private final OpenAiClient openAi;

    public FinancialAiService(AccountChatService accounts, MonthlyActivityChat activity, OpenAiClient openAi) {
        this.accounts = accounts;
        this.activity = activity;
        this.openAi = openAi;
    }

    public String chat(CurrentUser user, String userMessage) {
        if (!PRIVACY.available()) {
            throw new BusinessException("AI_PRIVACY_UNAVAILABLE",
                    "Trợ lý tạm thời chưa thể kiểm tra an toàn dữ liệu.", HttpStatus.SERVICE_UNAVAILABLE);
        }
        var screened = PRIVACY.screen(userMessage, () -> accounts.fullName(user.userId()));
        if (screened.isEmpty()) {
            if (new ChatText(userMessage).ambiguousNumber()) {
                return "Bạn muốn hỏi về số tiền hay thời gian nào? Hãy ghi thêm đơn vị hoặc câu hỏi, và giữ kín OTP, PIN.";
            }
            return WalletChatPolicy.REFUSAL;
        }
        String providerQuestion = screened.get();
        var context = activity.context(user);
        var security = openAi.guard(providerQuestion, context);
        if (security == SecurityDecision.DENY) return WalletChatPolicy.REFUSAL;
        if (security != SecurityDecision.ALLOW) throw OpenAiClient.invalidResponse("guard_decision");
        var turn = openAi.interpret(providerQuestion, context);
        if (turn instanceof OpenAiClient.Lookup batch) {
            if (WalletChatPolicy.hasMaskedIdentifier(providerQuestion)) return WalletChatPolicy.REFUSAL;
            return runTools(user, context.currentMonth(), batch, providerQuestion);
        }
        var decision = (ChatDecision) turn;
        var intent = decision.intent();
        if (intent == ChatDecision.Intent.REFUSE) return WalletChatPolicy.REFUSAL;
        if (intent.hasAnswer() && !safeReply(decision.answer())) {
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

    // Check only model prose. Tool results, user details and Redis state never enter this review.
    private boolean safeReply(String draft) {
        var text = new ChatText(draft);
        if (!PRIVACY.safeDraft(text)) return false;
        var masked = new StringBuilder();
        text.text.codePoints().forEach(c -> masked.appendCodePoint(Character.isDigit(c) ? '#' : c));
        return openAi.guardReply(masked.toString()) == SecurityDecision.ALLOW;
    }

    private record LookupKey(ChatDecision.Intent intent, YearMonth month) {}

    private String runTools(CurrentUser user, YearMonth now, OpenAiClient.Lookup batch, String question) {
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
        var figures = new ArrayList<OpenAiClient.Figure>();
        boolean missingData = false;
        for (var call : batch.calls()) {
            var request = call.request();
            if (call.advice() && request.intent() == BALANCE) {
                var balance = accounts.availableBalance(user.userId());
                results.add(AccountChatService.balanceReply(balance));
                if (balance.isEmpty()) missingData = true;
                else figures.add(new OpenAiClient.Figure(BALANCE, null, BigDecimal.valueOf(balance.get())));
            } else if (request.intent().monthly()) {
                var report = activity.lookup(user, request, now);
                reports.add(report);
                results.add(report.text());
                if (call.advice()) {
                    var month = report.selection().month();
                    if (month == null) missingData = true;
                    if (report.income() != null) figures.add(new OpenAiClient.Figure(INCOME, month, report.income()));
                    if (report.expense() != null) figures.add(new OpenAiClient.Figure(SPENDING, month, report.expense()));
                }
            } else {
                results.add(accounts.reply(user.userId(), request.intent()));
            }
        }
        String comparison = MonthlyActivityChat.compare(reports, now);
        if (!comparison.isBlank()) results.add(comparison);
        if (!missingData && !figures.isEmpty()) {
            try {
                var advice = openAi.advise(question, List.copyOf(figures));
                if (advice.intent() == REFUSE) return WalletChatPolicy.REFUSAL;
                if (advice.intent().hasAnswer() && safeReply(advice.answer())) {
                    results.add(advice.answer());
                } else {
                    results.add("Mình chưa thể đưa ra gợi ý an toàn cho yêu cầu này.");
                }
            } catch (BusinessException e) {
                // An unavailable advice service must not discard the verified local figures.
                results.add("Mình đã tra cứu được số liệu nhưng chưa thể đưa ra gợi ý lúc này.");
            }
        }
        activity.remember(user, reports);
        return String.join("\n\n", results);
    }
}
