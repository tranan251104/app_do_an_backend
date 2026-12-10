package vn.anpay.backend.ai.service;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import vn.anpay.backend.transaction.dto.TransactionResponse;
import vn.anpay.backend.transaction.service.TransactionService;
import vn.anpay.backend.wallet.entity.Wallet;
import vn.anpay.backend.wallet.repository.WalletRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class FinancialAiServiceTest {
    private final OpenAiClient provider = mock(OpenAiClient.class);
    private final WalletRepository wallets = mock(WalletRepository.class);
    private final TransactionService transactions = mock(TransactionService.class);
    private final FinancialAiService service = new FinancialAiService(provider, wallets, transactions);
    private final UUID userId = UUID.randomUUID();

    @Test
    void answersBalanceForAuthenticatedUserWithoutCallingProvider() {
        var wallet = new Wallet(userId, "TEST-WALLET");
        wallet.availableBalance = 175_000;
        when(wallets.findByUserId(userId)).thenReturn(Optional.of(wallet));

        assertThat(service.chat(userId, "Số dư hiện tại của tôi?")).contains("175.000 VND").doesNotContain("TEST-WALLET");
        verify(wallets).findByUserId(userId);
        verifyNoMoreInteractions(wallets);
        verifyNoInteractions(provider, transactions);
    }

    @Test
    void onlyReturnsAllowedFieldsOfRecentTransactionsForCurrentUser() {
        when(wallets.findByUserId(userId)).thenReturn(Optional.of(new Wallet(userId, "TEST-WALLET")));
        var transaction = new TransactionResponse(UUID.randomUUID(), "TEST-REFERENCE", "INTERNAL_TRANSFER", "COMPLETED",
                25_000, 0, "VND", "OUT", "Chuyển tiền", "PRIVATE-NAME", "PRIVATE-NAME", "PRIVATE-ACCOUNT",
                null, null, "PRIVATE-DESCRIPTION", null, null, false,
                Instant.parse("2026-11-30T09:00:00Z"), Instant.parse("2026-11-30T09:01:00Z"));
        var page = PageRequest.of(0, 10);
        when(transactions.list(userId, page, null, null, "COMPLETED", null, null, null))
                .thenReturn(new PageImpl<>(List.of(transaction)));

        assertThat(service.chat(userId, "Giao dich gan day"))
                .contains("30/11/2026 16:00", "Chuyển tiền", "25.000 VND")
                .doesNotContain("TEST-REFERENCE", "PRIVATE-ACCOUNT", "PRIVATE-NAME", "PRIVATE-DESCRIPTION");
        verify(transactions).list(userId, page, null, null, "COMPLETED", null, null, null);
        verifyNoMoreInteractions(transactions);
        verifyNoInteractions(provider);
    }

    @Test
    void unsupportedTextIsNotEchoedOrSentToTheProvider() {
        assertThat(service.chat(userId, "Thông tin thử nghiệm demo@example.test"))
                .contains("Bạn có thể hỏi").doesNotContain("demo@example.test");
        verifyNoInteractions(provider, wallets, transactions);
    }
}
