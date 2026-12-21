package vn.anpay.backend.ai.service;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import vn.anpay.backend.common.exception.BusinessException;
import vn.anpay.backend.transaction.service.TransactionService;
import vn.anpay.backend.user.dto.MeResponse;
import vn.anpay.backend.user.service.UserService;
import vn.anpay.backend.wallet.entity.Wallet;
import vn.anpay.backend.wallet.repository.WalletRepository;
import vn.anpay.backend.withdrawal.service.LinkedBankAccountService;

import java.text.NumberFormat;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
class AccountChatService {
    private static final Locale VIETNAMESE = Locale.forLanguageTag("vi-VN");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
            .withZone(ZoneId.of("Asia/Ho_Chi_Minh"));
    private static final String NO_WALLET = "Ví của tài khoản đang đăng nhập chưa được thiết lập.";

    private final WalletRepository wallets;
    private final UserService users;
    private final TransactionService transactions;
    private final LinkedBankAccountService banks;

    AccountChatService(WalletRepository wallets, UserService users, TransactionService transactions,
                       LinkedBankAccountService banks) {
        this.wallets = wallets;
        this.users = users;
        this.transactions = transactions;
        this.banks = banks;
    }

    Optional<String> fullName(UUID userId) {
        return users.fullName(userId);
    }

    Optional<Long> availableBalance(UUID userId) {
        return wallets.findByUserId(userId).map(w -> w.availableBalance);
    }

    static String balanceReply(Optional<Long> balance) {
        return balance.map(value -> "Số dư khả dụng của ví đang đăng nhập là " + money(value) + ".")
                .orElse(NO_WALLET);
    }

    String reply(UUID userId, ChatDecision.Intent intent) {
        return switch (intent) {
            case BALANCE -> balanceReply(availableBalance(userId));
            case WALLET_CODE -> wallet(userId, w -> "Số tài khoản AnPay của bạn là " + w.walletCode + ".");
            case WALLET_STATUS -> wallet(userId, w -> "Ví của bạn " + status(w.status) + ".");
            case HELD_BALANCE -> wallet(userId, w -> "Số tiền tạm giữ trong ví là " + money(w.heldBalance) + ".");
            case WALLET_OVERVIEW -> wallet(userId, w -> "Ví " + w.walletCode + " " + status(w.status)
                    + ".\nSố dư khả dụng là " + money(w.availableBalance) + ".\nSố tiền tạm giữ là " + money(w.heldBalance) + ".");
            case LINKED_BANKS -> linkedBanks(userId);
            case LAST_TRANSACTION -> recent(userId, 1);
            case RECENT_TRANSACTIONS -> recent(userId, 5);
            case PHONE_VERIFIED -> users.me(userId).phoneVerified()
                    ? "Số điện thoại của bạn đã được xác minh." : "Số điện thoại của bạn chưa được xác minh.";
            case FULL_NAME, EMAIL, PHONE, CONTACTS, BIRTH_DATE, GENDER, ADDRESS, ACCOUNT_STATUS, PROFILE ->
                    profile(users.me(userId), intent);
            default -> throw new IllegalArgumentException("Expected account lookup");
        };
    }

    private String wallet(UUID userId, Function<Wallet, String> answer) {
        return wallets.findByUserId(userId).map(answer).orElse(NO_WALLET);
    }

    private static String profile(MeResponse me, ChatDecision.Intent intent) {
        return switch (intent) {
            case FULL_NAME -> detail("Họ tên", me.fullName());
            case EMAIL -> detail("Email", me.email());
            case PHONE -> detail("Số điện thoại", me.phone());
            case CONTACTS -> detail("Email", me.email()) + "\n" + detail("Số điện thoại", me.phone());
            case BIRTH_DATE -> detail("Ngày sinh", me.dateOfBirth() == null ? null : DATE.format(me.dateOfBirth()));
            case GENDER -> detail("Giới tính", me.gender());
            case ADDRESS -> detail("Địa chỉ", me.address());
            case ACCOUNT_STATUS -> "Tài khoản của bạn " + status(me.status()) + ".";
            case PROFILE -> String.join("\n", detail("Họ tên", me.fullName()), detail("Email", me.email()),
                    detail("Số điện thoại", me.phone()), "Tài khoản của bạn " + status(me.status()) + ".");
            default -> throw new IllegalArgumentException("Expected profile field");
        };
    }

    private static String detail(String label, String value) {
        return label + (value == null || value.isBlank() ? " của bạn chưa được cập nhật." : " của bạn là " + value + ".");
    }

    private static String status(String status) {
        return "ACTIVE".equals(status) ? "đang hoạt động" : "có trạng thái " + status;
    }

    private String linkedBanks(UUID userId) {
        var linked = banks.list(userId);
        if (linked.isEmpty()) return "Bạn chưa liên kết tài khoản ngân hàng nào.";
        return linked.stream().map(b -> "• " + b.bankName() + " " + b.accountNumberMasked())
                .collect(Collectors.joining("\n", "Ngân hàng đã liên kết\n", ""));
    }

    private String recent(UUID userId, int limit) {
        try {
            var page = transactions.list(userId, PageRequest.of(0, limit), null, null, null, null, null, null);
            if (page.isEmpty()) return "Không có giao dịch gần đây trong khoảng thời gian tra cứu.";
            // Only include the service-generated title, time, amount and status. Omit counterparties and free text.
            return page.stream().map(tx -> "• " + TIME.format(tx.createdAt()) + " · " + tx.title()
                    + " " + money(tx.amount()) + ("FAILED".equals(tx.status()) ? " (thất bại)" : " (thành công)"))
                    .collect(Collectors.joining("\n", "Giao dịch gần đây của bạn\n", ""));
        } catch (BusinessException e) {
            if ("WALLET_NOT_FOUND".equals(e.code())) return NO_WALLET;
            throw e;
        }
    }

    private static String money(long amount) {
        return NumberFormat.getIntegerInstance(VIETNAMESE).format(amount) + " VND";
    }
}
