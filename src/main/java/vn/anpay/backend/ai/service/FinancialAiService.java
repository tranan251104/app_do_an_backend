package vn.anpay.backend.ai.service;

import org.springframework.stereotype.Service;
import vn.anpay.backend.common.security.CurrentUser;

import java.text.Normalizer;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class FinancialAiService {
    private static final Pattern MARKS_AND_FORMATTING = Pattern.compile("[\\p{M}\\p{Cf}]+");
    private static final Pattern WORD_SEPARATOR = Pattern.compile("[^a-z0-9]+");
    private static final Pattern REFERENCE = Pattern.compile("\\{\\{R([1-6])}}");
    private static final int MAX_CALLS = 6;
    private static final int MAX_BATCHES = 3;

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
        if (turn instanceof OpenAiClient.Calls batch) {
            if (WalletChatPolicy.unsafeLookup(userMessage, question)) return WalletChatPolicy.REFUSAL;
            return runTools(user, context.currentMonth(), batch);
        }
        var decision = (ChatDecision) turn;
        var intent = decision.intent();
        if (intent == ChatDecision.Intent.REFUSE) return WalletChatPolicy.REFUSAL;
        if (intent.hasAnswer() && WalletChatPolicy.unsafeProviderReply(decision.answer(), normalize(decision.answer()))) {
            return "Mình chưa thể đưa ra hướng dẫn phù hợp. Bạn thử hỏi theo cách khác nhé.";
        }
        if (intent == ChatDecision.Intent.GENERAL || intent == ChatDecision.Intent.CLARIFY) {
            if (intent == ChatDecision.Intent.GENERAL) activity.clear(user);
            return decision.answer();
        }
        if (intent == ChatDecision.Intent.MONTH_ONLY) return activity.reply(user, decision, context.currentMonth());
        throw OpenAiClient.invalidResponse();
    }

    private record Lookup(ChatDecision.Intent intent, YearMonth month) {}

    private String runTools(CurrentUser user, YearMonth now, OpenAiClient.Calls batch) {
        var ids = new HashSet<String>();
        var seen = new HashSet<Lookup>();
        var months = new HashSet<YearMonth>();
        var reports = new ArrayList<MonthlyActivityChat.Report>();
        var results = new ArrayList<String>();
        for (int round = 1; round <= MAX_BATCHES; round++) {
            if (batch.calls().isEmpty() || results.size() + batch.calls().size() > MAX_CALLS) {
                throw OpenAiClient.invalidResponse();
            }
            // Validate the entire batch before making any read. Never use a model-provided owner.
            for (var call : batch.calls()) {
                var request = call.request();
                YearMonth month = request.intent().monthly()
                        ? MonthlyActivityChat.resolveMonth(request.period(), now) : null;
                if (month != null) months.add(month);
                if (!ids.add(call.id()) || !seen.add(new Lookup(request.intent(), month)) || months.size() > 2) {
                    throw OpenAiClient.invalidResponse();
                }
            }
            int first = results.size() + 1;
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
            var next = openAi.resume(batch, first, round < MAX_BATCHES && results.size() < MAX_CALLS);
            if (next instanceof OpenAiClient.Calls more) {
                batch = more;
                continue;
            }
            var finalTurn = (ChatDecision) next;
            if (finalTurn.intent() == ChatDecision.Intent.REFUSE) return WalletChatPolicy.REFUSAL;
            if (finalTurn.intent() != ChatDecision.Intent.COMPOSE) throw OpenAiClient.invalidResponse();
            String answer = render(finalTurn.answer(), results);
            String comparison = MonthlyActivityChat.compare(reports, now);
            activity.remember(user, reports);
            return comparison.isBlank() ? answer : answer + "\n\n" + comparison;
        }
        throw OpenAiClient.invalidResponse();
    }

    // Replace once so that text from a profile or catalog cannot create another reference.
    private static String render(String template, List<String> results) {
        var refs = REFERENCE.matcher(template);
        String prose = refs.replaceAll(" ").strip();
        if (prose.length() > 300 || !prose.matches("[\\p{L}\\p{M}\\s.,!?:–—-]*")
                || WalletChatPolicy.unsafeProviderReply(prose, normalize(prose))) {
            throw OpenAiClient.invalidResponse();
        }
        Set<Integer> used = new HashSet<>();
        StringBuilder answer = new StringBuilder();
        refs.reset();
        while (refs.find()) {
            int index = Integer.parseInt(refs.group(1)) - 1;
            if (index >= results.size() || !used.add(index)) throw OpenAiClient.invalidResponse();
            refs.appendReplacement(answer, Matcher.quoteReplacement(results.get(index)));
        }
        if (used.size() != results.size()) throw OpenAiClient.invalidResponse();
        return refs.appendTail(answer).toString().strip();
    }

    private static String normalize(String message) {
        String decomposed = Normalizer.normalize(message, Normalizer.Form.NFKD)
                .toLowerCase(Locale.ROOT).replace('đ', 'd');
        String withoutDiacritics = MARKS_AND_FORMATTING.matcher(decomposed).replaceAll("");
        return WORD_SEPARATOR.matcher(withoutDiacritics).replaceAll(" ").trim();
    }
}
