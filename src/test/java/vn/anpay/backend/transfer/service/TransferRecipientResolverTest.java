package vn.anpay.backend.transfer.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import vn.anpay.backend.common.exception.BusinessException;
import vn.anpay.backend.transfer.dto.PrepareTransferRequest;
import vn.anpay.backend.wallet.entity.Wallet;
import vn.anpay.backend.wallet.repository.WalletRepository;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TransferRecipientResolverTest {
    @Mock WalletRepository wallets;

    @Test
    void acceptsOnlyWalletReferences() {
        var resolver = new TransferRecipientResolver(wallets);
        var wallet = mock(Wallet.class);
        when(wallets.findByWalletCode("ANP123456789")).thenReturn(Optional.of(wallet));
        for (String code : new String[]{"ANP123456789", "123456789", " anp123456789 "}) {
            assertSame(wallet, resolver.resolve(new PrepareTransferRequest(code, 10000, null)));
        }
    }

    @Test
    void rejectsPhonesAndMixedRequestsBeforeLookup() {
        var resolver = new TransferRecipientResolver(wallets);
        for (String code : new String[]{null, "", "0912345678", "+84912345678", "84912345678", "0084912345678", "ANP123"}) {
            assertThrows(BusinessException.class, () ->
                    resolver.resolve(new PrepareTransferRequest(code, 10000, null)));
        }
        for (String code : new String[]{null, "ANP123456789"}) {
            assertThrows(BusinessException.class, () ->
                    resolver.resolve(new PrepareTransferRequest(code, "0912345678", 10000, null)));
        }
        verifyNoInteractions(wallets);
    }
}
