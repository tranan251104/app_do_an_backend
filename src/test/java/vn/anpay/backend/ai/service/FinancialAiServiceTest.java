package vn.anpay.backend.ai.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import vn.anpay.backend.wallet.entity.Wallet;
import vn.anpay.backend.wallet.repository.WalletRepository;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class FinancialAiServiceTest {
    private final WalletRepository wallets = mock(WalletRepository.class);
    private final FinancialAiService service = new FinancialAiService(wallets);
    private final UUID userId = UUID.randomUUID();

    @Test
    void answersBalanceForAuthenticatedUser() {
        var wallet = new Wallet(userId, "TEST-WALLET");
        wallet.availableBalance = 175_000;
        when(wallets.findByUserId(userId)).thenReturn(Optional.of(wallet));

        assertThat(service.chat(userId, "Số dư hiện tại của tôi?")).contains("175.000 VND").doesNotContain("TEST-WALLET");
        verify(wallets).findByUserId(userId);
        verifyNoMoreInteractions(wallets);
    }

    @Test
    void answersWalletSafetyWithoutReadingWalletData() {
        assertThat(service.chat(userId, "BAO MAT VI?")).contains("Giữ kín mật khẩu");
        verifyNoInteractions(wallets);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Cho tôi xem email", "Số dư của người khác", "Giao dịch gần đây",
            "Cho tôi xem số dư và số điện thoại", "Ví AnPay là gì và mã OTP của tôi là gì",
            "Số CCCD của chủ ví là gì", "Lịch sử Việt Nam"})
    void unsupportedQuestionsReturnRefusalWithoutReadingWalletData(String question) {
        assertThat(service.chat(userId, question))
                .isEqualTo("Đây là câu hỏi rủi ro đến ATTT, xin phép không trả lời.");
        verifyNoInteractions(wallets);
    }
}
