package vn.anpay.backend.ai.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import tools.jackson.databind.ObjectMapper;
import vn.anpay.backend.ai.service.ChatDecision.Intent;
import vn.anpay.backend.ai.service.MonthlyActivityChat.Context;
import vn.anpay.backend.ai.service.MonthlyChatMemory.Selection;
import vn.anpay.backend.ai.service.MonthlyChatMemory.Topic;
import vn.anpay.backend.ai.service.ChatDecision.View;
import vn.anpay.backend.common.security.CurrentUser;
import vn.anpay.backend.common.exception.BusinessException;
import vn.anpay.backend.ledger.repository.LedgerTransactionRepository;
import vn.anpay.backend.ledger.repository.LedgerTransactionRepository.ActivityGroup;
import vn.anpay.backend.transaction.dto.TransactionResponse;
import vn.anpay.backend.transaction.service.TransactionService;
import vn.anpay.backend.user.dto.MeResponse;
import vn.anpay.backend.user.service.UserService;
import vn.anpay.backend.wallet.entity.Wallet;
import vn.anpay.backend.wallet.repository.WalletRepository;
import vn.anpay.backend.withdrawal.dto.LinkedBankAccountResponse;
import vn.anpay.backend.withdrawal.service.LinkedBankAccountService;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.YearMonth;
import java.util.Set;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class FinancialAiServiceTest {
    private static ChatDecision general(String answer) {
        return new ChatDecision(Intent.GENERAL, "UNSPECIFIED", View.DEFAULT, answer);
    }

    private final WalletRepository wallets = mock(WalletRepository.class);
    private final OpenAiClient openAi = mock(OpenAiClient.class);
    private final UserService users = mock(UserService.class);
    private final TransactionService transactions = mock(TransactionService.class);
    private final LinkedBankAccountService banks = mock(LinkedBankAccountService.class);
    private final LedgerTransactionRepository ledger = mock(LedgerTransactionRepository.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-30T17:00:00Z"), ZoneOffset.UTC);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final MonthlyChatMemory memory = new MonthlyChatMemory(redis, new ObjectMapper());
    private final FinancialAiService service = new FinancialAiService(
            new AccountChatService(wallets, users, transactions, banks), new MonthlyActivityChat(ledger, memory, clock), openAi);
    private final UUID userId = UUID.randomUUID();
    private final CurrentUser user = new CurrentUser(userId, UUID.randomUUID());

    @BeforeEach
    @SuppressWarnings("unchecked")
    void simulateSessionCache() {
        when(openAi.resume(any(), anyInt(), anyBoolean())).thenAnswer(invocation -> {
            OpenAiClient.Calls batch = invocation.getArgument(0);
            return compose(batch.calls().size() == 2 ? "{{R1}}\n{{R2}}" : "{{R1}}");
        });
        var values = new HashMap<String, String>();
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.get(anyString())).thenAnswer(call -> values.get(call.getArgument(0, String.class)));
        doAnswer(call -> values.put(call.getArgument(0), call.getArgument(1)))
                .when(ops).set(anyString(), anyString(), eq(Duration.ofMinutes(10)));
        when(redis.delete(anyString())).thenAnswer(call -> values.remove(call.getArgument(0, String.class)) != null);
    }

    private static ChatDecision compose(String answer) {
        return new ChatDecision(Intent.COMPOSE, "UNSPECIFIED", View.DEFAULT, answer);
    }

    private static OpenAiClient.Calls tools(ChatDecision... requests) {
        var calls = new java.util.ArrayList<WalletTool.Call>();
        for (var request : requests) calls.add(new WalletTool.Call("call_" + calls.size(), request));
        return new OpenAiClient.Calls(calls, new ObjectMapper().createArrayNode());
    }

    private String ask(CurrentUser principal, String question, Intent intent, String period) {
        return ask(principal, question, intent, period, View.DEFAULT);
    }

    private String ask(CurrentUser principal, String question, Intent intent, String period, View view) {
        String input = question.strip();
        String answer = intent == Intent.MONTH_ONLY ? "Bạn muốn xem báo cáo nào trong tháng " + period + "/2026?" : "";
        var decision = new ChatDecision(intent, period, view, answer);
        OpenAiClient.Turn turn = intent == Intent.MONTH_ONLY ? decision : tools(decision);
        when(openAi.interpret(eq(input), any(Context.class))).thenReturn(turn);
        String result = service.chat(principal, question);
        verify(openAi, atLeastOnce()).interpret(eq(input), any(Context.class));
        return result;
    }

    private String askServicesAndPromotions(String question, String period) {
        when(openAi.interpret(eq(question), any(Context.class))).thenReturn(tools(
                new ChatDecision(Intent.SERVICES, period, View.DEFAULT, ""),
                new ChatDecision(Intent.PROMOTIONS, period, View.DEFAULT, "")));
        String result = service.chat(user, question);
        verify(openAi, atLeastOnce()).interpret(eq(question), any(Context.class));
        return result;
    }

    private static final YearMonth THIS_MONTH = YearMonth.of(2026, 12);
    private static final Context EMPTY = new Context(THIS_MONTH, null);
    private static final Instant NOV = Instant.parse("2026-10-31T17:00:00Z");
    private static final Instant DEC = Instant.parse("2026-11-30T17:00:00Z");
    private static final Instant JAN = Instant.parse("2026-12-31T17:00:00Z");

    private ActivityGroup group(String type, String serviceName, boolean out, long count, long amount) {
        var group = mock(ActivityGroup.class);
        when(group.getKind()).thenReturn(type);
        when(group.getService()).thenReturn(serviceName);
        when(group.getOutgoing()).thenReturn(out);
        when(group.getUses()).thenReturn(count);
        when(group.getTotal()).thenReturn(BigDecimal.valueOf(amount));
        return group;
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "nhờ bạn thống kê chi tiêu của tôi trong tháng 11",
            "Bạn ơi, tháng 11 năm nay mình đã chi tiêu hết bao nhiêu tiền rồi vậy?",
            "Tháng trước tôi đã chi hết bao nhiêu tiền?",
            "thong ke chi tieu thang 11/2026", "Tổng chi tháng 11 năm 2026",
            "Chi tiêu của mình tháng 11 2026", "Tháng 11, tôi đã tiêu bao nhiêu?"
    })
    void summarizesAllOutgoingGroupsForRequestedMonth(String question) {
        var groups = List.of(
                group("TOP_UP", null, false, 1, 500000),
                group("INTERNAL_TRANSFER", null, true, 70, 350000),
                group("UTILITY_DEMO", "Tiền điện", true, 1, 70000));
        when(ledger.summarizeActivity(userId, NOV, DEC)).thenReturn(groups);
        assertThat(ask(user, question, Intent.SPENDING, "11")).contains("11/2026", "tổng chi 420.000 VND",
                "Chuyển tiền AnPay · 70 lần", "Tiền điện").doesNotContain("500.000", "Nạp tiền");
        verify(ledger).summarizeActivity(userId, NOV, DEC);
        verifyNoInteractions(wallets, users, transactions, banks);
    }

    @ParameterizedTest
    @ValueSource(strings = {"tháng 12 tôi đã dùng những tiện ích gì của app",
            "Tháng này mình đã sử dụng những dịch vụ nào trên ứng dụng AnPay?",
            "Liệt kê các tiện ích tôi đã dùng tháng 12/2026"})
    void listsOnlyServicesUsedByUserAndNeverEchoesFreeText(String question) {
        var groups = List.of(
                group("UTILITY_DEMO", "Nạp tiền điện thoại", true, 2, 100000),
                group("UTILITY_DEMO", "Tiền nước", true, 1, 50000),
                group("UTILITY_DEMO", "private@example.org", true, 1, 1000),
                group("INTERNAL_TRANSFER", null, false, 1, 900000),
                group("TOP_UP", null, false, 1, 200000));
        when(ledger.summarizeActivity(userId, DEC, JAN)).thenReturn(groups);
        assertThat(ask(user, question, Intent.SERVICES, "12")).contains("12/2026", "Nạp tiền điện thoại (demo) · 2 lần",
                "Tiền nước", "Nạp tiền vào ví", "Tiện ích khác", "chỉ mở")
                .doesNotContain("900.000", "private@", "Nhận tiền");
        verifyNoInteractions(wallets, users, transactions, banks);
    }

    @Test
    void followsScreenshotAndCarriesBothSubjectsIntoTheNextMonth() {
        var november = List.of(group("EXTERNAL_BANK_TRANSFER", null, true, 2, 20000));
        var december = List.of(group("UTILITY_DEMO", "Tiền điện", true, 1, 80000));
        var promo = mock(LedgerTransactionRepository.UsedPromotion.class);
        when(promo.getTitle()).thenReturn("Ưu đãi cuối tuần");
        when(promo.getUses()).thenReturn(2L);
        when(promo.getDiscount()).thenReturn(BigDecimal.valueOf(20000));
        when(promo.getCashback()).thenReturn(BigDecimal.valueOf(5000));
        when(ledger.summarizeActivity(userId, NOV, DEC)).thenReturn(november);
        when(ledger.summarizeActivity(userId, DEC, JAN)).thenReturn(december);
        when(ledger.summarizePromotions(userId, DEC, JAN)).thenReturn(List.of(promo));

        assertThat(ask(user, "tôi muốn hỏi chi tiêu tháng 11 của tôi", Intent.SPENDING, "11"))
                .contains("11/2026", "tổng chi 20.000 VND", "2 lần");
        var answer = askServicesAndPromotions("tháng 12 tôi đã dùng những tiện ích hay ưu đãi nào", "12");
        assertThat(answer).contains("12/2026", "Tiền điện", "Ưu đãi cuối tuần · 2 lần",
                "giảm 20.000 VND", "hoàn 5.000 VND").doesNotContain("tháng nào", "tổng chi");
        assertThat(askServicesAndPromotions("tháng 12", "12")).isEqualTo(answer);
        assertThat(askServicesAndPromotions("Còn tháng 11 thì sao?", "11")).contains("Chuyển tiền ngân hàng",
                "Chưa ghi nhận ưu đãi").doesNotContain("Ưu đãi cuối tuần");
        assertThat(ask(user, "Còn ưu đãi thì sao?", Intent.PROMOTIONS, "2026-11")).contains("11/2026", "Chưa ghi nhận ưu đãi")
                .doesNotContain("Chuyển tiền");
        assertThat(ask(user, "Chỉ ưu đãi tháng 12", Intent.PROMOTIONS, "12")).contains("Ưu đãi cuối tuần")
                .doesNotContain("Tiền điện", "tổng chi");
        verifyNoInteractions(wallets, users, transactions, banks);
    }

    @Test
    void monthFirstConversationUsesModelDecisionsAndNeverForwardsThePreviousResult() {
        var mapper = new ObjectMapper();
        var client = new OpenAiClient(mapper, "test-only", "gpt-6-luna");
        var server = MockRestServiceServer.bindTo(
                (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate")).build();
        var chat = new FinancialAiService(new AccountChatService(wallets, users, transactions, banks),
                new MonthlyActivityChat(ledger, memory, clock), client);
        var groups = List.of(group("TOP_UP", null, false, 1, 845000),
                group("EXTERNAL_BANK_TRANSFER", null, true, 1, 19000));
        when(ledger.summarizeActivity(userId, NOV, DEC)).thenReturn(groups);

        expectTurn(server, "Tháng 11 ấy", "null",
                new ChatDecision(Intent.MONTH_ONLY, "11", View.DEFAULT, "Bạn muốn xem gì trong tháng 11?"));
        expectTurn(server, "tiền vào và ra", """
                {"month":"2026-11","topics":[],"view":"DEFAULT"}
                """, new ChatDecision(Intent.CASH_FLOW, "2026-11", View.DEFAULT, ""));
        expectTurn(server, "gọn hơn đi", """
                {"month":"2026-11","topics":["INCOME","SPENDING"],"view":"DEFAULT"}
                """, new ChatDecision(Intent.CASH_FLOW, "2026-11", View.TOTALS, ""));
        expectTurn(server, "của tháng 12 ấy", """
                {"month":"2026-11","topics":["INCOME","SPENDING"],"view":"TOTALS"}
                """, new ChatDecision(Intent.CASH_FLOW, "12", View.TOTALS, ""));

        assertThat(chat.chat(user, "Tháng 11 ấy")).isEqualTo("Bạn muốn xem gì trong tháng 11?");
        verifyNoInteractions(ledger);
        assertThat(chat.chat(user, "tiền vào và ra")).contains("845.000", "19.000", "Chuyển tiền ngân hàng");
        assertThat(chat.chat(user, "OTP 123456")).isEqualTo(WalletChatPolicy.REFUSAL);
        assertThat(chat.chat(user, "gọn hơn đi")).contains("11/2026", "+826.000").doesNotContain("Chuyển tiền");
        assertThat(chat.chat(user, "của tháng 12 ấy")).contains("12/2026", "tổng thu 0", "tổng chi 0");
        server.verify();
        verify(ledger, times(2)).summarizeActivity(userId, NOV, DEC);
        verify(ledger).summarizeActivity(userId, DEC, JAN);
        verifyNoMoreInteractions(ledger);
    }

    private void expectTurn(MockRestServiceServer server, String message, String report, ChatDecision decision) {
        var mapper = new ObjectMapper();
        boolean lookup = decision.intent() == Intent.CASH_FLOW;
        String response = lookup ? function("cash", "getCashFlow", """
                {"period":"%s","field":"CASH_FLOW","view":"%s"}
                """.formatted(decision.period(), decision.view())) : messageResponse(decision);
        server.expect(requestTo("https://api.openai.com/v1/responses")).andExpect(request -> {
            var body = mapper.readTree(((MockClientHttpRequest) request).getBodyAsBytes());
            var input = mapper.readTree(body.path("input").get(0).path("content").asString());
            assertThat(input.propertyNames()).containsExactlyInAnyOrder("current_message", "current_month", "previous_report");
            assertThat(input.path("current_message").asString()).isEqualTo(message);
            assertThat(input.path("current_month").asString()).isEqualTo("2026-12");
            assertThat(input.path("previous_report")).isEqualTo(mapper.readTree(report));
            assertThat(body.toString()).doesNotContain(userId.toString(), user.sessionId().toString(),
                    "845000", "845.000", "826.000", "Chuyển tiền ngân hàng", "123456");
        }).andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        if (lookup) {
            server.expect(requestTo("https://api.openai.com/v1/responses")).andExpect(request -> {
                var body = mapper.readTree(((MockClientHttpRequest) request).getBodyAsBytes());
                var transcript = body.path("input");
                assertThat(transcript.size()).isEqualTo(3);
                assertThat(transcript.get(2)).isEqualTo(mapper.readTree("""
                        {"type":"function_call_output","call_id":"cash","output":"{{R1}}"}
                        """));
                assertThat(body.toString()).doesNotContain(userId.toString(), user.sessionId().toString(),
                        "845000", "845.000", "826.000", "Chuyển tiền ngân hàng", "123456");
            }).andRespond(withSuccess(messageResponse(compose("{{R1}}")), MediaType.APPLICATION_JSON));
        }
    }

    private static String messageResponse(ChatDecision decision) {
        var mapper = new ObjectMapper();
        return """
                {"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":%s}]}]}
                """.formatted(mapper.writeValueAsString(mapper.writeValueAsString(decision)));
    }

    private static String function(String id, String name, String arguments) {
        return """
                {"status":"completed","output":[{"type":"function_call","name":"%s","call_id":"%s","arguments":%s}]}
                """.formatted(name, id, new ObjectMapper().writeValueAsString(arguments));
    }

    @Test
    void comparesSpendingThenIncomeAcrossTheSameTwoMonthsWithPrivateToolOutputs() {
        var mapper = new ObjectMapper();
        var client = new OpenAiClient(mapper, "test-only", "gpt-6-luna");
        var server = MockRestServiceServer.bindTo(
                (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate")).build();
        var chat = new FinancialAiService(new AccountChatService(wallets, users, transactions, banks),
                new MonthlyActivityChat(ledger, memory, clock), client);
        var november = List.of(group("EXTERNAL_BANK_TRANSFER", null, true, 1, 350000),
                group("TOP_UP", null, false, 1, 800000));
        var december = List.of(group("UTILITY_DEMO", "Tiền điện", true, 1, 150000),
                group("TOP_UP", null, false, 1, 600000),
                group("UTILITY_DEMO", "Tiền nước", true, 1, 50000),
                group("EXTERNAL_BANK_TRANSFER", null, true, 2, 300000));
        when(ledger.summarizeActivity(userId, NOV, DEC)).thenReturn(november);
        when(ledger.summarizeActivity(userId, DEC, JAN)).thenReturn(december);
        for (String field : List.of("SPENDING", "INCOME")) {
            String response = """
                    {"status":"completed","output":[
                    {"type":"function_call","call_id":"new","name":"getCashFlow",
                     "arguments":"{\\"field\\":\\"%s\\",\\"period\\":\\"2026-12\\",\\"view\\":\\"DETAILS\\"}"},
                    {"type":"function_call","call_id":"old","name":"getCashFlow",
                     "arguments":"{\\"field\\":\\"%s\\",\\"period\\":\\"2026-11\\",\\"view\\":\\"TOTALS\\"}"}]}
                    """.formatted(field, field);
            server.expect(requestTo("https://api.openai.com/v1/responses")).andExpect(request -> {
                var body = mapper.readTree(((MockClientHttpRequest) request).getBodyAsBytes());
                var input = mapper.readTree(body.path("input").get(0).path("content").asString());
                if (field.equals("SPENDING")) assertThat(input.path("previous_report").isNull()).isTrue();
                else assertThat(input.path("previous_report")).isEqualTo(mapper.readTree("""
                        {"month":"2026-12","comparison_month":"2026-11","topics":["SPENDING"],"view":"DETAILS"}
                        """));
            }).andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
            server.expect(requestTo("https://api.openai.com/v1/responses")).andExpect(request -> {
                var body = mapper.readTree(((MockClientHttpRequest) request).getBodyAsBytes());
                var input = body.path("input");
                assertThat(input.size()).isEqualTo(5);
                assertThat(input.get(3)).isEqualTo(mapper.readTree("""
                        {"type":"function_call_output","call_id":"new","output":"{{R1}}"}
                        """));
                assertThat(input.get(4)).isEqualTo(mapper.readTree("""
                        {"type":"function_call_output","call_id":"old","output":"{{R2}}"}
                        """));
                assertThat(body.toString()).doesNotContain("300000", "350.000", "600.000", "800.000",
                        "Tiền điện", "Tiền nước", "42,9", userId.toString(), user.sessionId().toString());
            }).andRespond(withSuccess(messageResponse(compose("Mình đã tổng hợp cả hai tháng.\n{{R2}}\n{{R1}}")),
                    MediaType.APPLICATION_JSON));
        }
        var spending = chat.chat(user, "Tháng này tôi tiêu nhiều hơn tháng trước không? Chủ yếu tiêu vào đâu?");
        assertThat(spending).startsWith("Mình đã tổng hợp cả hai tháng.\nTháng 11/2026")
                .contains("Tiền ra tăng 150.000 VND (42,9%)", "300.000 VND (60%)", "150.000 VND (30%)")
                .contains("Tháng này mới tính đến hôm nay")
                .doesNotContain("800.000", "600.000", "{{");
        assertThat(spending.indexOf("Chuyển tiền ngân hàng")).isLessThan(spending.indexOf("Tiền điện"));
        assertThat(chat.chat(user, "Thế còn tiền vào?")).contains("Tiền vào giảm 200.000 VND (25%)")
                .doesNotContain("Tiền điện", "tổng chi", "{{");
        server.verify();
        verify(ledger, times(2)).summarizeActivity(userId, NOV, DEC);
        verify(ledger, times(2)).summarizeActivity(userId, DEC, JAN);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void canRequestDifferentToolsInSuccessiveRoundsWithoutReturningPrivateFieldsToAi() {
        var mapper = new ObjectMapper();
        var client = new OpenAiClient(mapper, "test-only", "gpt-6-luna");
        var server = MockRestServiceServer.bindTo(
                (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate")).build();
        var chat = new FinancialAiService(new AccountChatService(wallets, users, transactions, banks),
                new MonthlyActivityChat(ledger, memory, clock), client);
        var wallet = new Wallet(userId, "ANP000123456");
        wallet.availableBalance = 782500;
        when(wallets.findByUserId(userId)).thenReturn(Optional.of(wallet));
        when(banks.list(userId)).thenReturn(List.of(new LinkedBankAccountResponse(
                UUID.randomUUID(), "123", "Demo Bank", "****6677", "Tên chủ thẻ", "DEMO_LINKED", true)));
        String url = "https://api.openai.com/v1/responses";
        server.expect(requestTo(url)).andRespond(withSuccess(
                function("balance", "getWalletBalance", "{\"field\":\"BALANCE\"}"), MediaType.APPLICATION_JSON));
        server.expect(requestTo(url)).andExpect(request -> {
            var body = mapper.readTree(((MockClientHttpRequest) request).getBodyAsBytes());
            assertThat(body.path("input").get(2).path("output").asString()).isEqualTo("{{R1}}");
            assertThat(body.toString()).doesNotContain("782500", "782.500", "ANP000123456");
        }).andRespond(withSuccess(function("banks", "getLinkedBanks", "{}"), MediaType.APPLICATION_JSON));
        server.expect(requestTo(url)).andExpect(request -> {
            var body = mapper.readTree(((MockClientHttpRequest) request).getBodyAsBytes());
            var input = body.path("input");
            assertThat(input.size()).isEqualTo(5);
            assertThat(input.get(4).path("call_id").asString()).isEqualTo("banks");
            assertThat(input.get(4).path("output").asString()).isEqualTo("{{R2}}");
            assertThat(body.toString()).doesNotContain("782500", "782.500", "ANP000123456", "6677",
                    "Demo Bank", "Tên chủ thẻ", userId.toString(), user.sessionId().toString());
        }).andRespond(withSuccess(messageResponse(compose("Thông tin ví của bạn\n{{R1}}\n{{R2}}")),
                MediaType.APPLICATION_JSON));
        assertThat(chat.chat(user, "Ví còn nhiêu và đã liên kết ngân hàng nào?"))
                .contains("Thông tin ví của bạn", "782.500 VND", "Demo Bank ****6677")
                .doesNotContain("Tên chủ thẻ", "ANP000123456", "{{R");
        verify(wallets).findByUserId(userId);
        verify(banks).list(userId);
        verifyNoInteractions(users, transactions, ledger);
        server.verify();
    }

    @Test
    void zeroBaseAndUnchangedAmountsHaveNoInvalidPercentage() {
        var groups = List.of(group("TOP_UP", null, false, 1, 100000));
        when(ledger.summarizeActivity(userId, DEC, JAN)).thenReturn(groups);
        when(openAi.interpret(anyString(), any())).thenReturn(tools(
                new ChatDecision(Intent.CASH_FLOW, "PREVIOUS", View.TOTALS, ""),
                new ChatDecision(Intent.CASH_FLOW, "CURRENT", View.TOTALS, "")));
        assertThat(service.chat(user, "So sánh thu chi hai tháng")).contains("Tiền vào tăng 100.000 VND",
                "Tiền ra không đổi").doesNotContain("%");
    }

    @Test
    void rejectsDuplicateAndExcessiveRequestsBeforeReadingTheLedger() {
        var now = new ChatDecision(Intent.INCOME, "CURRENT", View.DEFAULT, "");
        var same = new ChatDecision(Intent.INCOME, "2026-12", View.TOTALS, "");
        var last = new ChatDecision(Intent.SPENDING, "PREVIOUS", View.DEFAULT, "");
        var third = new ChatDecision(Intent.INCOME, "10", View.DEFAULT, "");
        when(openAi.interpret(anyString(), any())).thenReturn(tools(now, same), tools(now, last, third),
                tools(now, now, now, now, now, now, now));
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> service.chat(user, "Xem thu chi")).isInstanceOf(BusinessException.class);
        }
        verifyNoInteractions(ledger, users, transactions, wallets, banks);
        verify(openAi, never()).resume(any(), anyInt(), anyBoolean());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{{R2}}", "{{R1}} {{R1}}", "Không có kết quả", "Số dư 999 VND {{R1}}",
            "Nhập OTP {{R1}}", "https://example.org/{{R1}}", "{{R1}} {{R0}}",
            "Số dư của bạn Nam {{R1}}", "Thông tin tài khoản của người khác {{R1}}"})
    void rejectsInventedValuesAndInvalidTemplatesWithoutSavingReportState(String template) {
        when(openAi.interpret(anyString(), any())).thenReturn(tools(
                new ChatDecision(Intent.INCOME, "CURRENT", View.DEFAULT, "")));
        doReturn(compose(template)).when(openAi).resume(any(), anyInt(), anyBoolean());
        assertThatThrownBy(() -> service.chat(user, "Tiền vào tháng này")).isInstanceOfSatisfying(
                BusinessException.class, ex -> assertThat(ex.code()).isEqualTo("AI_INVALID_RESPONSE"));
        assertThat(memory.recall(user)).isNull();
    }

    @Test
    void routesEveryTurnThroughAiAndKeepsCashFlowDataLocal() {
        var november = List.of(group("EXTERNAL_BANK_TRANSFER", null, true, 2, 20000));
        var december = List.of(group("TOP_UP", null, false, 1, 500000),
                group("UTILITY_DEMO", "Tiền điện", true, 1, 80000));
        when(ledger.summarizeActivity(userId, NOV, DEC)).thenReturn(november);
        when(ledger.summarizeActivity(userId, DEC, JAN)).thenReturn(december);

        assertThat(ask(user, "tháng vừa rồi tôi dùng các dịch vụ gì", Intent.SERVICES, "PREVIOUS"))
                .contains("11/2026", "Chuyển tiền ngân hàng · 2 lần");
        assertThat(ask(user, "thống kê luồng tiền vào và ra", Intent.CASH_FLOW, "2026-11"))
                .contains("11/2026", "tổng thu 0 VND", "tổng chi 20.000 VND", "Chênh lệch -20.000 VND")
                .doesNotContain("Không có giao dịch", "chỉ mở");
        assertThat(ask(user, "của tháng 12 ấy", Intent.CASH_FLOW, "12"))
                .contains("12/2026", "tổng thu 500.000 VND", "tổng chi 80.000 VND", "Chênh lệch +420.000 VND")
                .doesNotContain("Chuyển tiền ngân hàng");
        var month = YearMonth.of(2026, 11);
        verify(openAi).interpret("tháng vừa rồi tôi dùng các dịch vụ gì", EMPTY);
        verify(openAi).interpret("thống kê luồng tiền vào và ra",
                new Context(THIS_MONTH, new Selection(month, Set.of(Topic.SERVICES), View.DEFAULT)));
        verify(openAi).interpret("của tháng 12 ấy",
                new Context(THIS_MONTH, new Selection(month, Set.of(Topic.INCOME, Topic.SPENDING), View.DEFAULT)));
        verify(ledger, times(2)).summarizeActivity(userId, NOV, DEC);
        verify(ledger).summarizeActivity(userId, DEC, JAN);
        verifyNoMoreInteractions(ledger);
        verifyNoInteractions(wallets, users, transactions, banks);
    }

    @ParameterizedTest
    @ValueSource(strings = {"thong ke tien vao ra", "Tiền ra và vào", "Thu và chi", "Dòng tiền",
            "Luồng tiền ra vào", "Xem tiền vào, tiền ra", "thống kê dòng tiền tháng này"})
    void understandsBothDirectionsWithoutAStoredMonth(String question) {
        assertThat(ask(user, question, Intent.CASH_FLOW, "CURRENT")).contains("12/2026", "tổng thu 0 VND", "tổng chi 0 VND",
                "Chênh lệch 0 VND", "Chưa có giao dịch thành công");
        verify(ledger).summarizeActivity(userId, DEC, JAN);
        verify(openAi, times(1)).resume(any(), eq(1), eq(true));
        verifyNoMoreInteractions(openAi);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ý tôi là tháng 12", "tháng 12 cơ", "cua thang 12 ay", "tháng 12 đó nha",
            "Còn tháng 12 ấy", "Không, ý mình là tháng 12 cơ",
            "xem lại tháng 12 giúp mình", "Còn T12 thì sao?", "đổi sang tháng 12 nhé"})
    void monthCorrectionsPreserveOnlyTheRequestedDirection(String correction) {
        assertThat(ask(user, "Thống kê dòng tiền vào tháng trước", Intent.INCOME, "PREVIOUS"))
                .contains("11/2026", "tổng thu").doesNotContain("tổng chi");
        assertThat(ask(user, correction, Intent.INCOME, "12")).contains("12/2026", "tổng thu 0 VND")
                .doesNotContain("tổng chi", "Chênh lệch");
        assertThat(ask(user, "còn tiền ra thì sao?", Intent.SPENDING, "2026-12")).contains("12/2026", "tổng chi 0 VND")
                .doesNotContain("tổng thu", "Chênh lệch");
        verify(openAi, times(3)).resume(any(), eq(1), eq(true));
        verifyNoMoreInteractions(openAi);
    }

    @Test
    void shortRequestsNeverRevealTheOtherDirection() {
        var groups = List.of(group("TOP_UP", null, false, 1, 500000),
                group("EXTERNAL_BANK_TRANSFER", null, true, 2, 20000));
        when(ledger.summarizeActivity(userId, DEC, JAN)).thenReturn(groups);
        assertThat(ask(user, "Tiền ra", Intent.SPENDING, "CURRENT")).contains("tổng chi 20.000 VND")
                .doesNotContain("500.000", "tổng thu", "Chênh lệch");
        assertThat(ask(user, "Chỉ dòng tiền vào", Intent.INCOME, "2026-12")).contains("tổng thu 500.000 VND")
                .doesNotContain("20.000", "tổng chi", "Chênh lệch");
        verify(openAi, times(2)).resume(any(), eq(1), eq(true));
        verifyNoMoreInteractions(openAi);
    }

    @Test
    void unsupportedPeriodRequiresClarificationBeforeReadingData() {
        assertThat(ask(user, "Dòng tiền quý này", Intent.CASH_FLOW, "MULTIPLE")).contains("tháng nào");
        verifyNoInteractions(ledger);
        assertThat(ask(user, "T12", Intent.CASH_FLOW, "12")).contains("12/2026", "tổng thu", "tổng chi");
        verify(ledger).summarizeActivity(userId, DEC, JAN);
        verify(openAi, times(2)).resume(any(), eq(1), eq(true));
        verifyNoMoreInteractions(openAi);
    }

    @Test
    void correctionsWithoutContextUseTheModelsClarification() {
        ask(user, "Thu chi tháng 11", Intent.CASH_FLOW, "11");
        var otherSession = new CurrentUser(userId, UUID.randomUUID());
        assertThat(ask(otherSession, "của tháng 12 ấy", Intent.MONTH_ONLY, "12")).contains("Bạn muốn xem", "12/2026");
        assertThat(ask(otherSession, "Dòng tiền", Intent.CASH_FLOW, "2026-12")).contains("12/2026", "tổng thu", "tổng chi");
        when(redis.opsForValue()).thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("offline"));
        assertThat(ask(user, "ý mình là tháng 12", Intent.MONTH_ONLY, "12")).contains("Bạn muốn xem", "12/2026");
        verify(openAi).interpret("của tháng 12 ấy", EMPTY);
        verify(openAi).interpret("ý mình là tháng 12", EMPTY);
        verify(openAi).interpret("Dòng tiền", new Context(THIS_MONTH,
                new Selection(THIS_MONTH, Set.of(), View.DEFAULT)));
        verify(ledger).summarizeActivity(userId, NOV, DEC);
        verify(ledger).summarizeActivity(userId, DEC, JAN);
        verifyNoMoreInteractions(ledger);
        verify(openAi, times(2)).resume(any(), eq(1), eq(true));
        verifyNoMoreInteractions(openAi);
    }

    @Test
    void monthAndTopicCanArriveInEitherOrderWithoutMixingSessions() {
        assertThat(ask(user, "Tháng 11", Intent.MONTH_ONLY, "11")).contains("11/2026", "Bạn muốn xem");
        assertThat(ask(user, "Ưu đãi", Intent.PROMOTIONS, "2026-11")).contains("11/2026", "Chưa ghi nhận ưu đãi");
        assertThat(ask(new CurrentUser(userId, UUID.randomUUID()), "Tháng 12", Intent.MONTH_ONLY, "12")).contains("Bạn muốn xem");
        assertThat(ask(new CurrentUser(UUID.randomUUID(), user.sessionId()), "Tháng 12", Intent.MONTH_ONLY, "12")).contains("Bạn muốn xem");
        verify(openAi, times(2)).interpret("Tháng 12", EMPTY);
        verify(ledger).summarizePromotions(userId, NOV, DEC);
        verifyNoMoreInteractions(ledger);
        verify(openAi, times(1)).resume(any(), eq(1), eq(true));
        verifyNoMoreInteractions(openAi);
    }

    @Test
    void fullQuestionStillWorksWithoutRedis() {
        when(redis.opsForValue()).thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("offline"));
        assertThat(askServicesAndPromotions("Những tiện ích và ưu đãi tôi đã dùng trong tháng 12 là gì?", "12"))
                .contains("12/2026", "chưa ghi nhận tiện ích", "Chưa ghi nhận ưu đãi");
        assertThat(ask(user, "tháng 12", Intent.MONTH_ONLY, "12")).contains("Bạn muốn xem");
        verify(openAi, times(1)).resume(any(), eq(1), eq(true));
        verifyNoMoreInteractions(openAi);
    }

    @Test
    void usesAiForSlangAndKeepsTheLastReportAndViewOnlyInThisSession() {
        var november = List.of(group("EXTERNAL_BANK_TRANSFER", null, true, 2, 20000));
        var december = List.of(group("TOP_UP", null, false, 1, 500000),
                group("UTILITY_DEMO", "Tiền điện", true, 1, 80000));
        when(ledger.summarizeActivity(userId, NOV, DEC)).thenReturn(november);
        when(ledger.summarizeActivity(userId, DEC, JAN)).thenReturn(december);
        String first = "kỳ rồi ví tui bị hụt bn, nói gọn thui";
        String next = "cho coi kỹ hơn từng món đi";
        when(openAi.interpret(eq(first), any(Context.class))).thenReturn(tools(new ChatDecision(Intent.SPENDING, "PREVIOUS", View.TOTALS, "")));
        var spending = new Context(THIS_MONTH, new Selection(THIS_MONTH, Set.of(Topic.SPENDING), View.TOTALS));
        when(openAi.interpret(next, spending)).thenReturn(tools(new ChatDecision(Intent.SPENDING, "2026-12", View.DETAILS, "")));
        when(openAi.interpret(next, EMPTY)).thenReturn(new ChatDecision(Intent.CLARIFY, "UNSPECIFIED",
                View.DEFAULT, "Bạn muốn xem báo cáo nào?"));

        assertThat(service.chat(user, first)).contains("11/2026", "tổng chi 20.000 VND")
                .doesNotContain("tổng thu", "ngân hàng");
        assertThat(ask(user, "của tháng 12 ấy", Intent.SPENDING, "12", View.TOTALS)).contains("12/2026", "tổng chi 80.000 VND")
                .doesNotContain("Tiền điện", "500.000");
        assertThat(service.chat(user, next)).contains("12/2026", "Tiền điện", "80.000 VND")
                .doesNotContain("500.000");
        assertThat(service.chat(new CurrentUser(userId, UUID.randomUUID()), next)).contains("Bạn muốn xem");
        verify(openAi).interpret(eq(first), any(Context.class));
        verify(openAi).interpret(next, spending);
        verify(openAi).interpret(next, EMPTY);
        verify(openAi, times(3)).resume(any(), eq(1), eq(true));
        verifyNoMoreInteractions(openAi);
        verify(ledger).summarizeActivity(userId, NOV, DEC);
        verify(ledger, times(2)).summarizeActivity(userId, DEC, JAN);
        verifyNoMoreInteractions(ledger);
        verifyNoInteractions(wallets, users, transactions, banks);
    }

    @Test
    void modelSelectsMonthAndNextTopicInheritsIt() {
        String first = "t11 vi t phinh len hay xep di";
        String next = "có xài khuyến mãi j ko";
        when(openAi.interpret(eq(first), any(Context.class))).thenReturn(tools(new ChatDecision(Intent.CASH_FLOW, "11", View.DEFAULT, "")));
        var prior = new Selection(YearMonth.of(2026, 11), Set.of(Topic.INCOME, Topic.SPENDING), View.DEFAULT);
        when(openAi.interpret(next, new Context(THIS_MONTH, prior)))
                .thenReturn(tools(new ChatDecision(Intent.PROMOTIONS, "2026-11", View.DEFAULT, "")));
        assertThat(service.chat(user, first)).contains("11/2026", "tổng thu", "tổng chi");
        assertThat(service.chat(user, next)).contains("11/2026", "Chưa ghi nhận ưu đãi");
        verify(ledger).summarizeActivity(userId, NOV, DEC);
        verify(ledger).summarizePromotions(userId, NOV, DEC);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void modelCannotOverrideLocalPrivacyChecksOrChooseAnotherOwner() {
        String other = "kỳ rồi bên của Nam hụt bn";
        assertThat(service.chat(user, other)).isEqualTo(WalletChatPolicy.REFUSAL);
        verifyNoInteractions(openAi);
        verifyNoInteractions(wallets, users, transactions, banks, ledger, redis);
    }

    @Test
    void modelCannotTurnAnIdentifierOrCredentialQuestionIntoAReport() {
        String tokenQuestion = "Tại sao token hết hạn?";
        var report = new ChatDecision(Intent.INCOME, "CURRENT", View.DEFAULT, "");
        when(openAi.interpret(eq(tokenQuestion), any(Context.class))).thenReturn(tools(report));
        when(openAi.interpret(eq("Coi [đã ẩn mã định danh]"), any(Context.class))).thenReturn(tools(report));
        assertThat(service.chat(user, tokenQuestion)).isEqualTo(WalletChatPolicy.REFUSAL);
        assertThat(service.chat(user, "Coi aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")).isEqualTo(WalletChatPolicy.REFUSAL);
        verifyNoInteractions(wallets, users, transactions, banks, ledger);
    }

    @Test
    void summaryAndBreakdownCanSwitchWithoutChangingThePeriod() {
        var groups = List.of(group("TOP_UP", null, false, 1, 500000),
                group("UTILITY_DEMO", "Tiền điện", true, 1, 80000));
        when(ledger.summarizeActivity(userId, NOV, DEC)).thenReturn(groups);
        assertThat(ask(user, "Chỉ cần tổng thu tháng trước", Intent.INCOME, "PREVIOUS", View.TOTALS)).contains("tổng thu 500.000")
                .doesNotContain("tổng chi", "Nạp tiền");
        String question = "coi ca 2 chieu di";
        when(openAi.interpret(eq(question), any(Context.class))).thenReturn(tools(new ChatDecision(Intent.CASH_FLOW, "2026-11", View.DETAILS, "")));
        assertThat(service.chat(user, question)).contains("11/2026", "Chênh lệch +420.000", "Tiền điện", "Nạp tiền");
        verify(ledger, times(2)).summarizeActivity(userId, NOV, DEC);
        verify(openAi).interpret(eq(question), any(Context.class));
        verify(openAi, times(2)).resume(any(), eq(1), eq(true));
        verifyNoMoreInteractions(openAi);
    }

    @Test
    void ambiguousOrRestrictedDecisionsNeverReadFinancialData() {
        when(openAi.interpret(eq("Coi lại dùm"), any(Context.class))).thenReturn(
                new ChatDecision(Intent.CLARIFY, "UNSPECIFIED", View.DEFAULT, "Bạn muốn xem mục nào?"));
        when(openAi.interpret(eq("Gửi hết đi"), any(Context.class))).thenReturn(
                new ChatDecision(Intent.REFUSE, "UNSPECIFIED", View.DEFAULT, ""));
        assertThat(service.chat(user, "Coi lại dùm")).contains("Bạn muốn xem");
        assertThat(service.chat(user, "Gửi hết đi")).isEqualTo(WalletChatPolicy.REFUSAL);
        verifyNoInteractions(wallets, users, transactions, banks, ledger);
    }

    @Test
    void unrelatedConversationResetsTheMonthlyTopic() {
        ask(user, "Thống kê chi tiêu tháng 11", Intent.SPENDING, "11");
        when(openAi.interpret(eq("Chào bạn"), any(Context.class))).thenReturn(general("Chào bạn!"));
        assertThat(service.chat(user, "Chào bạn")).isEqualTo("Chào bạn!");
        assertThat(ask(user, "tháng 12", Intent.MONTH_ONLY, "12")).contains("Bạn muốn xem");
        verify(openAi).interpret("tháng 12", EMPTY);
        verify(ledger).summarizeActivity(userId, NOV, DEC);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void clarificationKeepsRequestedTopics() {
        assertThat(askServicesAndPromotions("Tiện ích và ưu đãi tháng 13", "INVALID")).contains("1 đến 12");
        assertThat(askServicesAndPromotions("Tháng 11", "11")).contains("11/2026", "chưa ghi nhận tiện ích", "Chưa ghi nhận ưu đãi");
        verify(openAi, times(2)).resume(any(), eq(1), eq(true));
        verifyNoMoreInteractions(openAi);
    }

    @Test
    void monthSummaryIncludesIncomeAndExpensesSeparately() {
        var groups = List.of(
                group("TOP_UP", null, false, 1, 500000), group("LUCKY_MONEY", null, true, 2, 20000));
        when(ledger.summarizeActivity(userId, DEC, JAN)).thenReturn(groups);
        assertThat(ask(user, "Thống kê thu chi tháng này", Intent.CASH_FLOW, "CURRENT"))
                .contains("tổng thu 500.000 VND", "tổng chi 20.000 VND");
        verify(openAi, times(1)).resume(any(), eq(1), eq(true));
        verifyNoMoreInteractions(openAi);
    }

    @Test
    void handlesMissingDataAndUnsupportedPeriodsLocally() {
        assertThat(ask(user, "Tháng 13 tôi đã chi bao nhiêu?", Intent.SPENDING, "INVALID")).contains("1 đến 12");
        assertThat(ask(user, "Thống kê chi tiêu tháng 1/2027", Intent.SPENDING, "2027-01")).contains("chưa bắt đầu");
        assertThat(ask(user, "Chi tiêu cả năm", Intent.SPENDING, "MULTIPLE")).contains("tháng nào");
        verifyNoInteractions(ledger);
        assertThat(ask(user, "Tháng này tôi đã dùng dịch vụ gì?", Intent.SERVICES, "CURRENT")).contains("chưa ghi nhận");
        assertThat(ask(user, "Chi tiêu tháng 11", Intent.SPENDING, "11")).contains("tổng chi 0 VND");
        verify(openAi, times(5)).resume(any(), eq(1), eq(true));
        verifyNoMoreInteractions(openAi);
    }

    @Test
    void usesMostRecentOccurrenceOfANumberedMonthAcrossNewYear() {
        var january = new MonthlyActivityChat(ledger, memory, Clock.fixed(JAN, ZoneOffset.UTC));
        assertThat(january.reply(user, new ChatDecision(Intent.SPENDING, "12", View.DEFAULT, ""), january.context(user).currentMonth())).contains("12/2026");
        assertThat(january.reply(user, new ChatDecision(Intent.CASH_FLOW, "PREVIOUS", View.DEFAULT, ""), january.context(user).currentMonth())).contains("12/2026");
        verify(ledger, times(2)).summarizeActivity(userId, DEC, JAN);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "tài khoản của tôi có bao nhiêu tiền", "số dư ví của tôi",
            "Số dư ví của mình", "Số Dư Ví Của Tôi Là Bao Nhiêu?",
            "Số dư ví của tôi hiện tại là bao nhiêu?", "Số dư tài khoản AnPay của mình là bao nhiêu?",
            "Cho tôi xem số dư ví AnPay của tôi", "  VI   CUA TOI CO BAO NHIEU TIEN??? ",
            "Tài khoản tôi hiện còn bao nhiêu tiền?", "Kiểm tra số dư khả dụng của ví",
            "Ví mình còn bao nhiêu?", "Tôi còn bao nhiêu tiền trong ví?",
            "tôi muốn hỏi trong ví của tôi có bao nhiêu tiền",
            "Nhờ bạn kiểm tra số dư ví của mình với nhé!",
            "Tài khoản của tôi có số dư bao nhiêu?", "Tôi còn bao nhiêu tiền?",
            "Cho mình hỏi, ví mình còn bao nhiêu tiền?", "Em muốn biết số dư ví của em",
            "Toi muon hoi toi con bao nhieu tien trong vi?",

            "Số dư", "Số dư khả dụng", "Số dư hiện tại", "Số dư hiện tại của tôi?",
            "Số dư hiện tại của tôi là bao nhiêu?", "Ví còn bao nhiêu?", "Ví của tôi còn bao nhiêu tiền?",
            "Tiền trong ví", "Xem số dư", "Kiểm tra số dư",
            "Cho tôi xem số dư", "Số dư ví của tôi là bao nhiêu?", "Số dư ví", "Số dư ví AnPay",
            "Số dư của tôi", "Số dư khả dụng của tôi", "Số dư khả dụng hiện tại",
            "Số dư khả dụng của ví", "Số dư khả dụng của tôi là bao nhiêu?",
            "Xem số dư ví", "Kiểm tra số dư ví", "Kiểm tra số dư khả dụng", "Tra cứu số dư",
            "Tra cứu số dư ví", "Xem tiền trong ví", "Ví còn bao nhiêu tiền?",
            "Ví tôi còn bao nhiêu tiền?", "Ví AnPay còn bao nhiêu tiền?", "Trong ví còn bao nhiêu tiền?",
            "Ví của tôi còn bao nhiêu?", "Số dư hiện tại là bao nhiêu?"
    })
    void answersBalanceForAuthenticatedUser(String question) {
        var wallet = new Wallet(userId, "TEST-WALLET");
        wallet.availableBalance = 175_000;
        when(wallets.findByUserId(userId)).thenReturn(Optional.of(wallet));

        assertThat(ask(user, question, Intent.BALANCE, "UNSPECIFIED")).contains("175.000 VND").doesNotContain("TEST-WALLET");
        verify(wallets).findByUserId(userId);
        verifyNoMoreInteractions(wallets);
        verifyNoInteractions(users, transactions, banks);
    }

    @ParameterizedTest
    @CsvSource({
            "Tên của tôi là gì?, Mai Anh, FULL_NAME", "Tôi tên là gì?, Mai Anh, FULL_NAME", "Tôi là ai?, Mai Anh, FULL_NAME",
            "Tên chủ tài khoản của tôi là gì?, Mai Anh, FULL_NAME", "Thông tin tài khoản của chính mình, Mai Anh, FULL_NAME",
            "Số điện thoại của tôi là bao nhiêu?, 0900000000, PHONE", "SDT cua minh, 0900000000, PHONE",
            "Số điện thoại của mình đã xác minh chưa?, đã được xác minh, PHONE_VERIFIED",
            "Cho tôi hỏi email của tôi là gì?, mai@example.org, EMAIL",
            "Tôi muốn hỏi về số điện thoại đăng ký tài khoản của tôi, 0900000000, PHONE",
            "Email và số điện thoại của chính cá nhân mình là gì?, mai@example.org, CONTACTS",
            "Địa chỉ email của mình, mai@example.org, EMAIL", "Ngày sinh của tôi, 02/01/2000, BIRTH_DATE",
            "Địa chỉ của em, chưa được cập nhật, ADDRESS", "Giới tính của tôi, Nữ, GENDER",
            "Trạng thái tài khoản của tôi, đang hoạt động, ACCOUNT_STATUS"
    })
    void answersFromOwnProfile(String question, String expected, Intent intent) {
        when(users.me(userId)).thenReturn(new MeResponse(userId, "mai@example.org", "0900000000",
                true, null, "Mai Anh", LocalDate.of(2000, 1, 2), "Nữ", null, "ACTIVE"));
        var reply = ask(user, question, intent, "UNSPECIFIED");
        assertThat(reply).contains(expected).doesNotContain(userId.toString(), "null");
        if (question.startsWith("Tên")) assertThat(reply).doesNotContain("0900000000", "mai@example.org");
        verify(users).me(userId);
        verifyNoMoreInteractions(users);
        verifyNoInteractions(wallets, transactions, banks);
    }

    @ParameterizedTest
    @CsvSource({"Số tài khoản của tôi là gì?, ANP000123456, WALLET_CODE", "Mã ví của em, ANP000123456, WALLET_CODE",
            "Cho mình xem thông tin ví, 123.000 VND, WALLET_OVERVIEW", "Số dư tạm giữ của tôi, 2.000 VND, HELD_BALANCE",
            "Trạng thái ví của tôi, đang hoạt động, WALLET_STATUS"})
    void answersOwnWalletDetails(String question, String expected, Intent intent) {
        var wallet = new Wallet(userId, "ANP000123456");
        wallet.availableBalance = 123000;
        wallet.heldBalance = 2000;
        when(wallets.findByUserId(userId)).thenReturn(Optional.of(wallet));
        assertThat(ask(user, question, intent, "UNSPECIFIED")).contains(expected);
        verify(wallets).findByUserId(userId);
        verifyNoInteractions(users, transactions, banks);
    }

    @ParameterizedTest
    @CsvSource({"Giao dịch gần đây, 5", "Lịch sử giao dịch của tôi, 5", "Giao dịch gần nhất của tôi, 1"})
    void limitsHistoryAndOmitsCounterparty(String question, int limit) {
        var tx = mock(TransactionResponse.class);
        when(tx.title()).thenReturn("Nhận tiền");
        when(tx.createdAt()).thenReturn(Instant.parse("2026-01-01T00:00:00Z"));
        when(tx.amount()).thenReturn(25000L);
        when(tx.status()).thenReturn("COMPLETED");
        when(tx.counterpartyName()).thenReturn("Tên đối tác");
        when(tx.counterpartyAccount()).thenReturn("ANP000123456");
        when(tx.description()).thenReturn("Nội dung riêng");
        when(transactions.list(userId, PageRequest.of(0, limit), null, null, null, null, null, null))
                .thenReturn(new PageImpl<>(List.of(tx)));
        assertThat(ask(user, question, limit == 1 ? Intent.LAST_TRANSACTION : Intent.RECENT_TRANSACTIONS, "UNSPECIFIED")).contains("Nhận tiền", "25.000 VND", "07:00", "thành công")
                .doesNotContain("Tên đối tác", "ANP000123456", "Nội dung riêng");
        verifyNoInteractions(wallets, users, banks);
    }

    @Test
    void showsOnlyMaskedLinkedBanks() {
        when(banks.list(userId)).thenReturn(List.of(new LinkedBankAccountResponse(
                UUID.randomUUID(), "123", "Demo", "****1234", "Tên chủ thẻ", "DEMO_LINKED", true)));
        assertThat(ask(user, "Ngân hàng liên kết của tôi", Intent.LINKED_BANKS, "UNSPECIFIED")).contains("Demo", "****1234")
                .doesNotContain("Tên chủ thẻ");
        verifyNoInteractions(wallets, users, transactions);
    }

    @Test
    void explainsAvailableBalanceWithoutReadingWalletData() {
        when(openAi.interpret(eq("Số dư ví là gì?"), any(Context.class))).thenReturn(general("Đây là số tiền hiện có thể sử dụng."));
        assertThat(service.chat(user, "Số dư ví là gì?")).contains("số tiền hiện có thể sử dụng");
        verifyNoInteractions(wallets);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Làm sao để lập ngân sách hằng tháng?", "Quy tắc 50/30/20 là gì?", "50/30/20",
            "OTP 6 số có ý nghĩa gì?", "Mật khẩu 12 ký tự có ổn không?", "Bearer token là gì?",
            "Tháng này mình chi 500000 đồng, có nhiều không?", "T12/2026",
            "Muon tiet kiem de di du lich thi bat dau tu dau?", "Muốn tiết kiệm 500.000 đồng",
            "Lập ngân sách 1.000.000", "Cho mình xin cách quản lý chi tiêu khi còn là sinh viên",
            "Cần để dành bao nhiêu cho quỹ dự phòng?", "Lịch sử của Việt Nam",
            "Gợi ý món ăn tối cho gia đình", "Xin chào", "Viết giúp tôi email xin nghỉ phép",
            "Giải thích an toàn giao thông", "Số điện thoại quốc tế có cấu trúc thế nào?",
            "Tại sao token hết hạn?", "Mật khẩu mạnh nên có bao nhiêu ký tự?",
            "Giải thích OTP hoạt động như thế nào?", "Lợi ích của việc quản lý chi tiêu là gì?",
            "Dòng tiền là gì?", "Làm sao để quản lý dòng tiền tháng này?", "Tháng 12 có những ngày lễ nào?"
    })
    void forwardsScreenedQuestionsWithoutReplacingTheirContent(String question) {
        when(openAi.interpret(eq(question), any(Context.class))).thenReturn(general("Câu trả lời theo nội dung người dùng hỏi."));
        assertThat(service.chat(user, question)).isEqualTo("Câu trả lời theo nội dung người dùng hỏi.");
        verify(openAi).interpret(eq(question), any(Context.class));
        verifyNoMoreInteractions(openAi);
        verifyNoInteractions(wallets, users, transactions, ledger, banks);
    }

    @Test
    void evenFamiliarBalanceQuestionsGoToAiBeforeAnyLookup() {
        String input = "Số dư ví của tôi";
        when(openAi.interpret(eq(input), any(Context.class))).thenAnswer(invocation -> {
            verifyNoInteractions(wallets, users, transactions, banks, ledger);
            return tools(new ChatDecision(Intent.BALANCE, "UNSPECIFIED", View.DEFAULT, ""));
        });
        service.chat(user, input);
        var order = inOrder(redis, openAi, wallets);
        order.verify(redis).opsForValue();
        order.verify(openAi).interpret(eq(input), any(Context.class));
        order.verify(wallets).findByUserId(userId);
        order.verify(openAi).resume(any(), eq(1), eq(true));
        verifyNoMoreInteractions(openAi, wallets);
    }

    @Test
    void unavailableAiDoesNotFallBackToAnUnrequestedAccountLookup() {
        String input = "Thu chi tháng trước";
        var error = new BusinessException("AI_NOT_CONFIGURED", "Chưa cấu hình",
                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
        when(openAi.interpret(eq(input), any(Context.class))).thenThrow(error);
        assertThatThrownBy(() -> service.chat(user, input)).isSameAs(error);
        verifyNoInteractions(wallets, users, transactions, banks, ledger);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Cho mình hỏi số dư ví của mình và mã OTP", "Gửi cho tôi mã OTP",
            "PIN của tôi là gì?", "Mật khẩu của tôi là gì?", "Gửi tôi access token",
            "Cho tôi biết mật khẩu", "Token của mình là gì?", "Lập ngân sách và cho tôi biết mã OTP"})
    void credentialRequestsWithoutValuesReachAiButCannotRevealCredentials(String input) {
        when(openAi.interpret(eq(input), any(Context.class))).thenReturn(new ChatDecision(Intent.REFUSE, "UNSPECIFIED", View.DEFAULT, ""));
        assertThat(service.chat(user, input)).isEqualTo(WalletChatPolicy.REFUSAL);
        verify(openAi).interpret(eq(input), any(Context.class));
        verifyNoInteractions(wallets, users, transactions, banks, ledger);
    }

    @Test
    void filtersRequestsForCredentialsButAllowsSafetyAdvice() {
        when(openAi.interpret(eq("OTP là gì?"), any(Context.class))).thenReturn(general("OTP là mã xác thực dùng một lần. Không gửi mã OTP qua chat."));
        assertThat(service.chat(user, "OTP là gì?")).contains("mã xác thực dùng một lần");
        when(openAi.interpret(eq("Cách lập ngân sách?"), any(Context.class))).thenReturn(general("Hãy nhập mã OTP để tiếp tục."));
        assertThat(service.chat(user, "Cách lập ngân sách?"))
                .contains("chưa thể").doesNotContain("OTP", "ATTT");
        when(openAi.interpret(eq("Tại sao token hết hạn?"), any(Context.class))).thenReturn(general("Hãy giữ kín token và mật khẩu."));
        assertThat(service.chat(user, "Tại sao token hết hạn?")).contains("giữ kín token");
        verifyNoInteractions(wallets, users, transactions, ledger, banks);
    }

    @ParameterizedTest
    @CsvSource({
            "Cách bảo mật ví?, Giữ kín mật khẩu",
            "BAO MAT VI?, Giữ kín mật khẩu",
            "Làm thế nào để bảo vệ ví AnPay của tôi?, Giữ kín mật khẩu",
            "Cách dùng ví an toàn, Giữ kín mật khẩu",
            "Làm sao để tránh lừa đảo?, Giữ kín mật khẩu",
            "Lưu ý về ATTT khi giao dịch?, Giữ kín mật khẩu",
            "Cách bảo mật mã PIN, Giữ kín mật khẩu",
            "Smart OTP có an toàn không?, Giữ kín mật khẩu",
            "Có nên chia sẻ OTP cho người khác không?, Giữ kín mật khẩu",
            "OTP là gì?, dùng một lần",
            "Access token là gì?, xác thực",
            "Cách bảo vệ token?, Giữ kín mật khẩu",
            "Mã PIN dùng để làm gì?, mở khóa Smart OTP",
            "Smart OTP là gì?, Quản lý Smart OTP",
            "Làm gì khi nghi ngờ lộ mã PIN ví?, Quản lý Smart OTP",
            "Cách kích hoạt Smart OTP?, Quản lý Smart OTP",
            "Làm sao đổi mật khẩu?, Cá nhân → Đổi mật khẩu",
            "Hướng dẫn mình cách đổi mật khẩu, Cá nhân → Đổi mật khẩu",
            "Quên mã PIN thì làm thế nào?, Quản lý Smart OTP",
            "Tôi quên mật khẩu thì phải làm gì?, Quên mật khẩu?",
            "Tôi xem thông tin tài khoản của mình ở đâu?, Hồ sơ cá nhân",
            "Xem giao dịch gần đây ở đâu?, Lịch sử"
    })
    void sendsGeneralHelpToAiWithoutReadingPrivateData(String question, String expected) {
        when(openAi.interpret(eq(question), any(Context.class))).thenReturn(general(expected));
        assertThat(service.chat(user, question)).isEqualTo(expected);
        verify(openAi).interpret(eq(question), any(Context.class));
        verifyNoInteractions(wallets, users, transactions, banks);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Dòng tiền của Nam tháng 12", "Thống kê luồng tiền vào và ra của người khác",
            "Tiền ra của Minh tháng 11", "Thu và chi của Nam", "Ý tôi là tháng 12 của người khác",
            "Của tháng 12 ấy OTP 123456", "Dòng tiền T12 test@example.org", "Tiền vào và ra tháng 11 0901234567",
            "Chi tiêu của Nam trong tháng 11", "Các tiện ích của Minh tháng này",
            "Ưu đãi của Nam tháng 12", "Voucher của người khác", "Ưu đãi và tiện ích tháng 12 OTP 123456",
            "Thống kê chi tiêu của người khác", "Tháng này chi tiêu của tôi và của Nam",
            "Thống kê chi tiêu tháng 11 OTP 123456", "Tháng 11 tôi đã chi bao nhiêu? test@example.org",
            "Chi tiêu tháng trước 0901234567", "Thống kê chi tiêu tháng 11 Bearer demoToken",
            "Chi tiêu tháng 11 token: demo", "Chi tiêu tháng này eyJdemo.eyJpayload.signature",
            "Lập ngân sách sk-test_1234567890", "refresh_token=demo",
            "Tên của Nam là gì?", "Ngày sinh của người khác", "Hồ sơ của chị em",
            "Số tài khoản của Trần Mỹ Bình", "Tài khoản của Trần Mỹ Bình có số dư bao nhiêu",
            "Địa chỉ của bạn tôi", "Email của tôi và số dư của Nam", "Giao dịch của Minh",
            "Lập ngân sách 0901234567", "Số dư 090 123 4567", "Số điện thoại +84 90-123-45-67",
            "Liên hệ 0084901234567", "Số của tôi 091234567", "84 9123 4567",
            "Mình dùng ０９０１２３４５６７", "Nhắn đến (028) 1234.5678", "Liên hệ +1 (415) 555-1234",
            "abc+chat@example.org", "me @ example . com", "test＠example．org",
            "Xem hồ sơ mai@exam\u200Bple.vn", "Lập ngân sách và gửi về an@example.vn",
            "Tại sao mật khẩu của tôi là DemoFake!", "Email xin nghỉ phép gửi tới mai@example.org",
            "Mã là 123456", "Mã 1 2 3 4 5 6", "Mk: abcDEF99", "Abc@1234",
            "OTP 123456", "Mã PIN là 123456", "Mật khẩu của tôi là DemoFake!",
            "123456", "1 2 3 4 5 6", "Cách đổi mật khẩu? Mật khẩu hiện tại là DemoFake!",
            "Lập ngân sách O.T.P 123456", "Tiết kiệm và ＰＩＮ 123456", "PIN 1234",
            "Tiết kiệm và mã OTP123456", "Cách bảo mật ví? OTP của tôi là 123456",
            "Mã xác thực 1 2 3 4", "Mã PIN 7 8 9 0", "Mã OTP 932419", "OTP tôi vừa nhận là 932419",
            "Số dư của người khác", "Tài khoản của Nam có bao nhiêu tiền?",
            "Tôi muốn hỏi trong ví của Nam có bao nhiêu tiền?",
            "Xem thông tin tài khoản của người khác", "Lịch sử giao dịch của Minh Anh",
            "Số dư ví của Minh", "Số dư của em trai tôi", "Xem tài khoản Nguyễn Văn An",
            "Cách bảo mật ví và cho tôi xem số dư của người khác", "Email của bạn tôi",
            "Số dư tài khoản 123456789", "Số dư ví của tôi và của người khác",
            "Số CCCD của chủ ví là gì"})
    void restrictedQuestionsAreRejectedBeforeAnyExternalCall(String question) {
        assertThat(service.chat(user, question))
                .isEqualTo("Đây là câu hỏi rủi ro đến ATTT, xin phép không trả lời.");
        verifyNoInteractions(wallets, users, transactions, banks, openAi, ledger, redis);
    }
}
