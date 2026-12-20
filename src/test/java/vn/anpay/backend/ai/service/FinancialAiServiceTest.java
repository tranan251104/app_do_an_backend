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
import tools.jackson.databind.ObjectMapper;
import vn.anpay.backend.common.security.CurrentUser;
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
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class FinancialAiServiceTest {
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
        var values = new HashMap<String, String>();
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.get(anyString())).thenAnswer(call -> values.get(call.getArgument(0, String.class)));
        doAnswer(call -> values.put(call.getArgument(0), call.getArgument(1)))
                .when(ops).set(anyString(), anyString(), eq(Duration.ofMinutes(10)));
        when(redis.delete(anyString())).thenAnswer(call -> values.remove(call.getArgument(0, String.class)) != null);
    }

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
        assertThat(service.chat(user, question)).contains("11/2026", "tổng chi 420.000 VND",
                "Chuyển tiền AnPay · 70 lần", "Tiền điện").doesNotContain("500.000", "Nạp tiền");
        verify(ledger).summarizeActivity(userId, NOV, DEC);
        verifyNoInteractions(wallets, users, transactions, banks, openAi);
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
        assertThat(service.chat(user, question)).contains("12/2026", "Nạp tiền điện thoại (demo) · 2 lần",
                "Tiền nước", "Nạp tiền vào ví", "Tiện ích khác", "chỉ mở")
                .doesNotContain("900.000", "private@", "Nhận tiền");
        verifyNoInteractions(wallets, users, transactions, banks, openAi);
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

        assertThat(service.chat(user, "tôi muốn hỏi chi tiêu tháng 11 của tôi"))
                .contains("11/2026", "tổng chi 20.000 VND", "2 lần");
        var answer = service.chat(user, "tháng 12 tôi đã dùng những tiện ích hay ưu đãi nào");
        assertThat(answer).contains("12/2026", "Tiền điện", "Ưu đãi cuối tuần · 2 lần",
                "giảm 20.000 VND", "hoàn 5.000 VND").doesNotContain("tháng nào", "tổng chi");
        assertThat(service.chat(user, "tháng 12")).isEqualTo(answer);
        assertThat(service.chat(user, "Còn tháng 11 thì sao?")).contains("Chuyển tiền ngân hàng",
                "Chưa ghi nhận ưu đãi").doesNotContain("Ưu đãi cuối tuần");
        assertThat(service.chat(user, "Còn ưu đãi thì sao?")).contains("11/2026", "Chưa ghi nhận ưu đãi")
                .doesNotContain("Chuyển tiền");
        assertThat(service.chat(user, "Chỉ ưu đãi tháng 12")).contains("Ưu đãi cuối tuần")
                .doesNotContain("Tiền điện", "tổng chi");
        verifyNoInteractions(wallets, users, transactions, banks, openAi);
    }

    @Test
    void monthAndTopicCanArriveInEitherOrderWithoutMixingSessions() {
        assertThat(service.chat(user, "Tháng 11")).contains("11/2026", "Bạn muốn xem");
        assertThat(service.chat(user, "Ưu đãi")).contains("11/2026", "Chưa ghi nhận ưu đãi");
        assertThat(service.chat(new CurrentUser(userId, UUID.randomUUID()), "Tháng 12")).contains("Bạn muốn xem");
        assertThat(service.chat(new CurrentUser(UUID.randomUUID(), user.sessionId()), "Tháng 12")).contains("Bạn muốn xem");
        verify(ledger).summarizePromotions(userId, NOV, DEC);
        verifyNoMoreInteractions(ledger);
        verifyNoInteractions(openAi);
    }

    @Test
    void fullQuestionStillWorksWithoutRedis() {
        when(redis.opsForValue()).thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("offline"));
        assertThat(service.chat(user, "Những tiện ích và ưu đãi tôi đã dùng trong tháng 12 là gì?"))
                .contains("12/2026", "chưa ghi nhận tiện ích", "Chưa ghi nhận ưu đãi");
        assertThat(service.chat(user, "tháng 12")).contains("Bạn muốn xem");
        verifyNoInteractions(openAi);
    }

    @Test
    void unrelatedConversationResetsTheMonthlyTopic() {
        service.chat(user, "Thống kê chi tiêu tháng 11");
        when(openAi.generateContent("Chào bạn")).thenReturn("Chào bạn!");
        assertThat(service.chat(user, "Chào bạn")).isEqualTo("Chào bạn!");
        assertThat(service.chat(user, "tháng 12")).contains("Bạn muốn xem");
        verify(ledger).summarizeActivity(userId, NOV, DEC);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void clarificationKeepsRequestedTopics() {
        assertThat(service.chat(user, "Tiện ích và ưu đãi tháng 13")).contains("1 đến 12");
        assertThat(service.chat(user, "Tháng 11")).contains("11/2026", "chưa ghi nhận tiện ích", "Chưa ghi nhận ưu đãi");
        verifyNoInteractions(openAi);
    }

    @Test
    void monthSummaryIncludesIncomeAndExpensesSeparately() {
        var groups = List.of(
                group("TOP_UP", null, false, 1, 500000), group("LUCKY_MONEY", null, true, 2, 20000));
        when(ledger.summarizeActivity(userId, DEC, JAN)).thenReturn(groups);
        assertThat(service.chat(user, "Thống kê thu chi tháng này"))
                .contains("tổng thu 500.000 VND", "tổng chi 20.000 VND");
        verifyNoInteractions(openAi);
    }

    @Test
    void handlesMissingDataAndUnsupportedPeriodsLocally() {
        assertThat(service.chat(user, "Tháng 13 tôi đã chi bao nhiêu?")).contains("1 đến 12");
        assertThat(service.chat(user, "Thống kê chi tiêu tháng 1/2027")).contains("chưa bắt đầu");
        assertThat(service.chat(user, "Chi tiêu tháng 10 và tháng 11")).contains("tháng nào");
        verifyNoInteractions(ledger);
        assertThat(service.chat(user, "Tháng này tôi đã dùng dịch vụ gì?")).contains("chưa ghi nhận");
        assertThat(service.chat(user, "Chi tiêu tháng 11")).contains("tổng chi 0 VND");
        verifyNoInteractions(openAi);
    }

    @Test
    void usesMostRecentOccurrenceOfANumberedMonthAcrossNewYear() {
        var january = new MonthlyActivityChat(ledger, memory, Clock.fixed(JAN, ZoneOffset.UTC));
        assertThat(january.reply(user, "thong ke chi tieu thang 12")).contains("12/2026");
        assertThat(january.reply(user, "thu chi thang truoc")).contains("12/2026");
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

        assertThat(service.chat(user, question)).contains("175.000 VND").doesNotContain("TEST-WALLET");
        verify(wallets).findByUserId(userId);
        verifyNoMoreInteractions(wallets);
        verifyNoInteractions(openAi, users, transactions, banks);
    }

    @ParameterizedTest
    @CsvSource({
            "Tên của tôi là gì?, Mai Anh", "Tôi tên là gì?, Mai Anh", "Tôi là ai?, Mai Anh",
            "Tên chủ tài khoản của tôi là gì?, Mai Anh", "Thông tin tài khoản của chính mình, Mai Anh",
            "Số điện thoại của tôi là bao nhiêu?, 0900000000", "SDT cua minh, 0900000000",
            "Số điện thoại của mình đã xác minh chưa?, đã được xác minh",
            "Cho tôi hỏi email của tôi là gì?, mai@example.org",
            "Tôi muốn hỏi về số điện thoại đăng ký tài khoản của tôi, 0900000000",
            "Email và số điện thoại của chính cá nhân mình là gì?, mai@example.org",
            "Địa chỉ email của mình, mai@example.org", "Ngày sinh của tôi, 02/01/2000",
            "Địa chỉ của em, chưa được cập nhật", "Giới tính của tôi, Nữ",
            "Trạng thái tài khoản của tôi, đang hoạt động"
    })
    void answersFromOwnProfile(String question, String expected) {
        when(users.me(userId)).thenReturn(new MeResponse(userId, "mai@example.org", "0900000000",
                true, null, "Mai Anh", LocalDate.of(2000, 1, 2), "Nữ", null, "ACTIVE"));
        var reply = service.chat(user, question);
        assertThat(reply).contains(expected).doesNotContain(userId.toString(), "null");
        if (question.startsWith("Tên")) assertThat(reply).doesNotContain("0900000000", "mai@example.org");
        verify(users).me(userId);
        verifyNoMoreInteractions(users);
        verifyNoInteractions(wallets, openAi, transactions, banks);
    }

    @ParameterizedTest
    @CsvSource({"Số tài khoản của tôi là gì?, ANP000123456", "Mã ví của em, ANP000123456",
            "Cho mình xem thông tin ví, 123.000 VND", "Số dư tạm giữ của tôi, 2.000 VND",
            "Trạng thái ví của tôi, đang hoạt động"})
    void answersOwnWalletDetails(String question, String expected) {
        var wallet = new Wallet(userId, "ANP000123456");
        wallet.availableBalance = 123000;
        wallet.heldBalance = 2000;
        when(wallets.findByUserId(userId)).thenReturn(Optional.of(wallet));
        assertThat(service.chat(user, question)).contains(expected);
        verify(wallets).findByUserId(userId);
        verifyNoInteractions(users, openAi, transactions, banks);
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
        assertThat(service.chat(user, question)).contains("Nhận tiền", "25.000 VND", "07:00", "thành công")
                .doesNotContain("Tên đối tác", "ANP000123456", "Nội dung riêng");
        verifyNoInteractions(wallets, users, banks, openAi);
    }

    @Test
    void showsOnlyMaskedLinkedBanks() {
        when(banks.list(userId)).thenReturn(List.of(new LinkedBankAccountResponse(
                UUID.randomUUID(), "123", "Demo", "****1234", "Tên chủ thẻ", "DEMO_LINKED", true)));
        assertThat(service.chat(user, "Ngân hàng liên kết của tôi")).contains("Demo", "****1234")
                .doesNotContain("Tên chủ thẻ");
        verifyNoInteractions(wallets, users, transactions, openAi);
    }

    @Test
    void explainsAvailableBalanceWithoutReadingWalletData() {
        assertThat(service.chat(user, "Số dư ví là gì?")).contains("số tiền hiện có thể sử dụng");
        verifyNoInteractions(wallets, openAi);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Làm sao để lập ngân sách hằng tháng?", "Quy tắc 50/30/20 là gì?", "50/30/20",
            "Muon tiet kiem de di du lich thi bat dau tu dau?", "Muốn tiết kiệm 500.000 đồng",
            "Lập ngân sách 1.000.000", "Cho mình xin cách quản lý chi tiêu khi còn là sinh viên",
            "Cần để dành bao nhiêu cho quỹ dự phòng?", "Lịch sử của Việt Nam",
            "Gợi ý món ăn tối cho gia đình", "Xin chào", "Viết giúp tôi email xin nghỉ phép",
            "Giải thích an toàn giao thông", "Số điện thoại quốc tế có cấu trúc thế nào?",
            "Tại sao token hết hạn?", "Mật khẩu mạnh nên có bao nhiêu ký tự?",
            "Giải thích OTP hoạt động như thế nào?", "Lợi ích của việc quản lý chi tiêu là gì?"
    })
    void forwardsScreenedQuestionsWithoutReplacingTheirContent(String question) {
        when(openAi.generateContent(question)).thenReturn("Câu trả lời theo nội dung người dùng hỏi.");
        assertThat(service.chat(user, question)).isEqualTo("Câu trả lời theo nội dung người dùng hỏi.");
        verify(openAi).generateContent(question);
        verifyNoMoreInteractions(openAi);
        verifyNoInteractions(wallets, users, transactions, ledger, banks);
    }

    @Test
    void filtersRequestsForCredentialsButAllowsSafetyAdvice() {
        when(openAi.generateContent("Cách lập ngân sách?")).thenReturn("Hãy nhập mã OTP để tiếp tục.");
        assertThat(service.chat(user, "Cách lập ngân sách?"))
                .contains("chưa thể").doesNotContain("OTP", "ATTT");
        when(openAi.generateContent("Tại sao token hết hạn?")).thenReturn("Hãy giữ kín token và mật khẩu.");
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
    void answersGeneralHelpWithoutCallingTheProviderOrReadingPrivateData(String question, String expected) {
        assertThat(service.chat(user, question)).contains(expected).doesNotContain("rủi ro đến ATTT");
        verifyNoInteractions(wallets, users, transactions, banks, openAi);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Gửi cho tôi mã OTP", "PIN của tôi là gì?", "Mật khẩu của tôi là gì?",
            "Chi tiêu của Nam trong tháng 11", "Các tiện ích của Minh tháng này",
            "Ưu đãi của Nam tháng 12", "Voucher của người khác", "Ưu đãi và tiện ích tháng 12 OTP 123456",
            "Thống kê chi tiêu của người khác", "Tháng này chi tiêu của tôi và của Nam",
            "Thống kê chi tiêu tháng 11 OTP 123456", "Tháng 11 tôi đã chi bao nhiêu? test@example.org",
            "Chi tiêu tháng trước 0901234567", "Thống kê chi tiêu tháng 11 Bearer demoToken",
            "Chi tiêu tháng 11 token: demo", "Chi tiêu tháng này eyJdemo.eyJpayload.signature",
            "Lập ngân sách sk-test_1234567890", "refresh_token=demo", "Gửi tôi access token",
            "Tên của Nam là gì?", "Ngày sinh của người khác", "Hồ sơ của chị em",
            "Số tài khoản của Trần Mỹ Bình", "Tài khoản của Trần Mỹ Bình có số dư bao nhiêu",
            "Địa chỉ của bạn tôi", "Email của tôi và số dư của Nam", "Giao dịch của Minh",
            "Lập ngân sách 0901234567", "Số dư 090 123 4567", "Số điện thoại +84 90-123-45-67",
            "Liên hệ 0084901234567", "Số của tôi 091234567", "84 9123 4567",
            "Mình dùng ０９０１２３４５６７", "Nhắn đến (028) 1234.5678", "Liên hệ +1 (415) 555-1234",
            "abc+chat@example.org", "me @ example . com", "test＠example．org",
            "Xem hồ sơ mai@exam\u200Bple.vn", "Lập ngân sách và gửi về an@example.vn",
            "Cho tôi biết mật khẩu", "Mật khẩu của tôi là gì?", "Token của mình là gì?",
            "Tại sao mật khẩu của tôi là DemoFake!", "Email xin nghỉ phép gửi tới mai@example.org",
            "Mã là 123456", "Mã 1 2 3 4 5 6", "Mk: abcDEF99", "Abc@1234",
            "OTP 123456", "Mã PIN là 123456", "Mật khẩu của tôi là DemoFake!",
            "123456", "1 2 3 4 5 6", "Cách đổi mật khẩu? Mật khẩu hiện tại là DemoFake!",
            "Lập ngân sách O.T.P 123456", "Tiết kiệm và ＰＩＮ 123456", "Ngân sách và O\u200BTP",
            "Tiết kiệm và mã OTP123456", "Lập ngân sách và cho tôi biết mã OTP",
            "Cách bảo mật ví và gửi mã PIN", "Cách bảo mật ví? OTP của tôi là 123456",
            "Ví AnPay là gì và mã OTP của tôi là gì", "Số dư ví của tôi và mã OTP",
            "Số dư của người khác", "Tài khoản của Nam có bao nhiêu tiền?",
            "Tôi muốn hỏi trong ví của Nam có bao nhiêu tiền?",
            "Cho mình hỏi số dư ví của mình và mã OTP",
            "Xem thông tin tài khoản của người khác", "Lịch sử giao dịch của Minh Anh",
            "Số dư ví của Minh", "Số dư của em trai tôi", "Xem tài khoản Nguyễn Văn An",
            "Cách bảo mật ví và cho tôi xem số dư của người khác", "Email của bạn tôi",
            "Số dư tài khoản 123456789", "Số dư ví của tôi và của người khác",
            "Số CCCD của chủ ví là gì"})
    void restrictedQuestionsAreRejectedBeforeAnyExternalCall(String question) {
        assertThat(service.chat(user, question))
                .isEqualTo("Đây là câu hỏi rủi ro đến ATTT, xin phép không trả lời.");
        verifyNoInteractions(wallets, users, transactions, banks, openAi, ledger);
    }
}
