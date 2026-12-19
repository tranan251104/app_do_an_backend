package vn.anpay.backend.transfer.service;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.anpay.backend.common.exception.BusinessException;
import vn.anpay.backend.transfer.dto.PrepareTransferRequest;
import vn.anpay.backend.wallet.entity.Wallet;
import vn.anpay.backend.wallet.repository.WalletRepository;

import java.util.Locale;

/** Resolves a local recipient to a wallet ID. External-bank transfers are NOT routed here. */
@Service
public class TransferRecipientResolver {
    private final WalletRepository wallets;

    public TransferRecipientResolver(WalletRepository wallets) {
        this.wallets = wallets;
    }

    public Wallet resolve(PrepareTransferRequest request) {
        if (request.recipientPhone() != null) {
            throw bad("RECIPIENT_INVALID", "Chỉ hỗ trợ chuyển tiền bằng mã ví AnPay");
        }
        String account = request.recipientWalletCode();
        if (account == null || account.isBlank()) {
            throw bad("RECIPIENT_REQUIRED", "Vui lòng nhập mã ví AnPay");
        }
        String code = account.trim().toUpperCase(Locale.ROOT);
        if (code.matches("[0-9]{9}")) code = "ANP" + code;
        if (!code.matches("ANP[0-9]{9}")) {
            throw bad("RECIPIENT_INVALID", "Mã ví AnPay không hợp lệ");
        }
        return wallets.findByWalletCode(code)
                .orElseThrow(() -> bad("RECIPIENT_NOT_FOUND", "Không tìm thấy tài khoản nhận"));
    }

    private BusinessException bad(String code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }
}
