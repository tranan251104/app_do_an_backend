package vn.anpay.backend.transfer.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Null;
import jakarta.validation.constraints.Size;

public record PrepareTransferRequest(
        @NotBlank(message = "Vui lòng nhập mã ví AnPay") String recipientWalletCode,
        // Reject legacy phone requests, including mixed recipients.
        @Null(message = "Chỉ hỗ trợ chuyển tiền bằng mã ví AnPay") String recipientPhone,
        @Min(10000) long amount,
        @Size(max = 500) String note
) {
    public PrepareTransferRequest(String recipientWalletCode, long amount, String note) {
        this(recipientWalletCode, null, amount, note);
    }
}
