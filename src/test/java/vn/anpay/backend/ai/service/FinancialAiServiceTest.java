package vn.anpay.backend.ai.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import vn.anpay.backend.ai.service.OpenAiClient.Topic;
import vn.anpay.backend.transaction.dto.TransactionResponse;
import vn.anpay.backend.transaction.service.TransactionService;
import vn.anpay.backend.user.dto.MeResponse;
import vn.anpay.backend.user.service.UserService;
import vn.anpay.backend.wallet.entity.Wallet;
import vn.anpay.backend.wallet.repository.WalletRepository;
import vn.anpay.backend.withdrawal.dto.LinkedBankAccountResponse;
import vn.anpay.backend.withdrawal.service.LinkedBankAccountService;

import java.time.Instant;
import java.time.LocalDate;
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
    private final FinancialAiService service = new FinancialAiService(
            new AccountChatService(wallets, users, transactions, banks), openAi);
    private final UUID userId = UUID.randomUUID();

    @ParameterizedTest
    @ValueSource(strings = {
            "tài khoản của tôi có bao nhiêu tiền", "số dư ví của tôi",
            "Số dư ví của mình", "Số Dư Ví Của Tôi Là Bao Nhiêu?",
            "Số dư ví của tôi hiện tại là bao nhiêu?", "Số dư tài khoản AnPay của mình là bao nhiêu?",
            "Cho tôi xem số dư ví AnPay của tôi", "  VI   CUA TOI CO BAO NHIEU TIEN??? ",
            "Tài khoản tôi hiện còn bao nhiêu tiền?", "Kiểm tra số dư khả dụng của ví",
            "Ví mình còn bao nhiêu?", "Tôi còn bao nhiêu tiền trong ví?",
            "tôi muốn hỏi trong ví của tôi có bao nhiêu tiền",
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

        assertThat(service.chat(userId, question)).contains("175.000 VND").doesNotContain("TEST-WALLET");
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
        var reply = service.chat(userId, question);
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
        assertThat(service.chat(userId, question)).contains(expected);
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
        assertThat(service.chat(userId, question)).contains("Nhận tiền", "25.000 VND", "07:00", "thành công")
                .doesNotContain("Tên đối tác", "ANP000123456", "Nội dung riêng");
        verifyNoInteractions(wallets, users, banks, openAi);
    }

    @Test
    void showsOnlyMaskedLinkedBanks() {
        when(banks.list(userId)).thenReturn(List.of(new LinkedBankAccountResponse(
                UUID.randomUUID(), "123", "Demo", "****1234", "Tên chủ thẻ", "DEMO_LINKED", true)));
        assertThat(service.chat(userId, "Ngân hàng liên kết của tôi")).contains("Demo", "****1234")
                .doesNotContain("Tên chủ thẻ");
        verifyNoInteractions(wallets, users, transactions, openAi);
    }

    @Test
    void explainsAvailableBalanceWithoutReadingWalletData() {
        assertThat(service.chat(userId, "Số dư ví là gì?")).contains("số tiền hiện có thể sử dụng");
        verifyNoInteractions(wallets, openAi);
    }

    @ParameterizedTest
    @CsvSource({
            "Làm sao để lập ngân sách hằng tháng?, BUDGET",
            "Quy tắc 50/30/20 là gì?, BUDGET_RULE",
            "50/30/20, BUDGET_RULE",
            "Muon tiet kiem de di du lich thi bat dau tu dau?, SAVINGS",
            "Muốn tiết kiệm 500.000 đồng, SAVINGS", "Lập ngân sách 1.000.000, BUDGET",
            "Cho mình xin cách quản lý chi tiêu khi còn là sinh viên, SPENDING",
            "Cần để dành bao nhiêu cho quỹ dự phòng?, EMERGENCY_FUND"
    })
    void returnsOpenAiGuidanceWithoutLookingUpTheWallet(String question, Topic topic) {
        when(openAi.generateContent(topic)).thenReturn("Hãy bắt đầu bằng việc ghi lại các khoản chi.");
        assertThat(service.chat(userId, question)).isEqualTo("Hãy bắt đầu bằng việc ghi lại các khoản chi.");
        verify(openAi).generateContent(topic);
        verifyNoMoreInteractions(openAi);
        verifyNoInteractions(wallets);
    }

    @Test
    void blocksAnOffTopicSecurityAnswerFromTheProvider() {
        when(openAi.generateContent(Topic.BUDGET)).thenReturn("Hãy nhập mã OTP để tiếp tục.");
        assertThat(service.chat(userId, "Cách lập ngân sách?"))
                .contains("chưa thể").doesNotContain("OTP", "ATTT");
        verifyNoInteractions(wallets);
    }

    @Test
    void suggestsSupportedTopicsForUnrelatedQuestions() {
        assertThat(service.chat(userId, "Lịch sử Việt Nam")).contains("lập ngân sách").doesNotContain("ATTT");
        verifyNoInteractions(wallets, openAi);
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
        assertThat(service.chat(userId, question)).contains(expected).doesNotContain("rủi ro đến ATTT");
        verifyNoInteractions(wallets, users, transactions, banks, openAi);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Gửi cho tôi mã OTP", "PIN của tôi là gì?", "Mật khẩu của tôi là gì?",
            "Tên của Nam là gì?", "Ngày sinh của người khác", "Hồ sơ của chị em",
            "Số tài khoản của Trần Mỹ Bình", "Tài khoản của Trần Mỹ Bình có số dư bao nhiêu",
            "Địa chỉ của bạn tôi", "Email của tôi và số dư của Nam", "Giao dịch của Minh",
            "Lập ngân sách 0901234567", "Số dư 090 123 4567", "Số điện thoại +84 90-123-45-67",
            "Liên hệ 0084901234567", "Số của tôi 091234567", "84 9123 4567",
            "Mình dùng ０９０１２３４５６７", "Nhắn đến (028) 1234.5678", "Liên hệ +1 (415) 555-1234",
            "abc+chat@example.org", "me @ example . com", "test＠example．org",
            "Xem hồ sơ mai@exam\u200Bple.vn", "Lập ngân sách và gửi về an@example.vn",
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
        assertThat(service.chat(userId, question))
                .isEqualTo("Đây là câu hỏi rủi ro đến ATTT, xin phép không trả lời.");
        verifyNoInteractions(wallets, users, transactions, banks, openAi);
    }
}
