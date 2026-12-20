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
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
class AccountChatService {
    private static final Locale VIETNAMESE = Locale.forLanguageTag("vi-VN");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
            .withZone(ZoneId.of("Asia/Ho_Chi_Minh"));
    private static final String NO_WALLET = "Ví của tài khoản đang đăng nhập chưa được thiết lập.";

    // Match the entire normalized request. Never infer a wallet ID from chat text.
    private static final String SELF = "(?:toi|minh|em)";
    private static final String OWNER = "(?:cua )?(?:chinh )?(?:ca nhan )?" + SELF;
    private static final String WALLET = "(?:vi|tai khoan)(?: anpay)?(?: " + OWNER + ")?";
    private static final String BALANCE_SUBJECT = "(?:(?:cua |trong )?" + WALLET + "|" + OWNER + ")";
    private static final String REQUEST = "(?:(?:xem|kiem tra|tra cuu"
            + "|(?:cho " + SELF + "|" + SELF + " muon) (?:hoi(?: ve)?|xem|biet|kiem tra)) )?";
    private static final String HOW_MUCH = "(?:hien (?:tai )?)?(?:co|con) bao nhieu(?: tien)?";
    private static final Pattern BALANCE_QUESTION = Pattern.compile(REQUEST
            + "so du(?: kha dung)?(?:(?: hien tai)? " + BALANCE_SUBJECT + ")?"
            + "(?: hien tai)?(?: (?:la )?bao nhieu(?: tien)?)?");
    private static final Pattern WALLET_AMOUNT_QUESTION = Pattern.compile(REQUEST
            + "(?:trong )?" + WALLET + " (?:co so du (?:la )?bao nhieu(?: tien)?|" + HOW_MUCH + ")");
    private static final Pattern MONEY_IN_WALLET_QUESTION = Pattern.compile(REQUEST
            + "(?:(?:tien|(?:" + SELF + " )?" + HOW_MUCH + ") trong " + WALLET
            + "|" + SELF + " " + HOW_MUCH + ")");

    private static final Pattern FIELD = Pattern.compile(REQUEST
            + "(?:(?<self>" + SELF + ") )?"
            + "(?<field>ho ten|ho va ten|ten|ten that|ten chu tai khoan|ten chu vi|ten tai khoan"
            + "|so dien thoai|sdt|email|dia chi email|mail|ngay sinh|ngay thang nam sinh|sinh ngay|gioi tinh|dia chi"
            + "|thong tin ca nhan|thong tin tai khoan|ho so ca nhan|ho so|thong tin|tai khoan|trang thai tai khoan"
            + "|so tai khoan|stk|ma vi|so vi|thong tin vi|trang thai vi|so du tam giu|so du bi giu|tien tam giu"
            + "|ngan hang lien ket|tai khoan ngan hang lien ket)"
            + "(?: anpay| dang ky(?: tai khoan)?)?(?: (?<owner>" + OWNER + "))?"
            + "(?: (?:la )?(?:gi|ai|bao nhieu|so may|the nao|nhu the nao|ngay nao|nao))?");
    private static final Pattern HISTORY = Pattern.compile(REQUEST
            + "(?:lich su )?giao dich(?: " + OWNER + ")?"
            + "(?: (?<when>gan day nhat|gan nhat|moi nhat|gan day|vua qua)(?: " + OWNER + ")?)?");
    private static final Pattern CONTACTS = Pattern.compile(REQUEST
            + "(?:email va (?:so dien thoai|sdt)|(?:so dien thoai|sdt) va email)"
            + "(?: " + OWNER + ")?(?: la gi)?");
    private static final Pattern IDENTITY = Pattern.compile(REQUEST + SELF + " la ai");
    private static final Pattern VERIFIED = Pattern.compile(REQUEST
            + "(?:so dien thoai|sdt)(?: " + OWNER + ")? (?:da )?(?:duoc )?xac minh (?:hay )?chua");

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

    String reply(UUID userId, String question) {
        if (BALANCE_QUESTION.matcher(question).matches()
                || WALLET_AMOUNT_QUESTION.matcher(question).matches()
                || MONEY_IN_WALLET_QUESTION.matcher(question).matches()) {
            return wallet(userId, w -> "Số dư khả dụng của ví đang đăng nhập là " + money(w.availableBalance) + ".");
        }
        if (IDENTITY.matcher(question).matches()) return profile(users.me(userId), "ten");
        if (CONTACTS.matcher(question).matches()) {
            var me = users.me(userId);
            return detail("Email", me.email()) + "\n" + detail("Số điện thoại", me.phone());
        }
        var history = HISTORY.matcher(question);
        if (history.matches()) {
            String when = history.group("when");
            return recent(userId, when != null && when.endsWith("nhat") ? 1 : 5);
        }
        if (VERIFIED.matcher(question).matches()) {
            return users.me(userId).phoneVerified() ? "Số điện thoại của bạn đã được xác minh."
                    : "Số điện thoại của bạn chưa được xác minh.";
        }
        var match = FIELD.matcher(question);
        if (!match.matches()) return null;
        String field = match.group("field");
        if (match.group("self") == null && match.group("owner") == null
                && (question.endsWith(" la gi") || field.equals("tai khoan") || field.equals("thong tin"))) {
            return null;
        }
        return switch (field) {
            case "so tai khoan", "stk", "ma vi", "so vi" ->
                    wallet(userId, w -> "Số tài khoản AnPay của bạn là " + w.walletCode + ".");
            case "trang thai vi" -> wallet(userId, w -> "Ví của bạn " + status(w.status) + ".");
            case "so du tam giu", "so du bi giu", "tien tam giu" ->
                    wallet(userId, w -> "Số tiền tạm giữ trong ví là " + money(w.heldBalance) + ".");
            case "thong tin vi" -> wallet(userId, w -> "Ví " + w.walletCode + " " + status(w.status)
                    + ".\nSố dư khả dụng là " + money(w.availableBalance) + ".\nSố tiền tạm giữ là " + money(w.heldBalance) + ".");
            case "ngan hang lien ket", "tai khoan ngan hang lien ket" -> linkedBanks(userId);
            default -> profile(users.me(userId), field);
        };
    }

    private String wallet(UUID userId, Function<Wallet, String> answer) {
        return wallets.findByUserId(userId).map(answer).orElse(NO_WALLET);
    }

    private static String profile(MeResponse me, String field) {
        return switch (field) {
            case "ten", "ten that", "ho ten", "ho va ten", "ten chu vi", "ten chu tai khoan", "ten tai khoan" ->
                    detail("Họ tên", me.fullName());
            case "email", "dia chi email", "mail" -> detail("Email", me.email());
            case "sdt", "so dien thoai" -> detail("Số điện thoại", me.phone());
            case "ngay sinh", "ngay thang nam sinh", "sinh ngay" ->
                    detail("Ngày sinh", me.dateOfBirth() == null ? null : DATE.format(me.dateOfBirth()));
            case "gioi tinh" -> detail("Giới tính", me.gender());
            case "dia chi" -> detail("Địa chỉ", me.address());
            case "trang thai tai khoan" -> "Tài khoản của bạn " + status(me.status()) + ".";
            case "thong tin", "tai khoan", "thong tin ca nhan", "thong tin tai khoan", "ho so", "ho so ca nhan" ->
                    String.join("\n", detail("Họ tên", me.fullName()), detail("Email", me.email()),
                            detail("Số điện thoại", me.phone()), "Tài khoản của bạn " + status(me.status()) + ".");
            default -> null;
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
