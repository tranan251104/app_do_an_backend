package vn.anpay.backend.payment;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.Locale;
import org.springframework.scheduling.annotation.Scheduled;
import vn.anpay.backend.notification.entity.Notification;
import vn.anpay.backend.notification.repository.NotificationRepository;
import vn.anpay.backend.notification.service.NotificationPushQueue;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import vn.anpay.backend.catalog.repository.PromotionRepository;
import vn.anpay.backend.common.exception.BusinessException;
import vn.anpay.backend.ledger.entity.LedgerEntry;
import vn.anpay.backend.ledger.entity.LedgerTransaction;
import vn.anpay.backend.ledger.repository.LedgerAccountRepository;
import vn.anpay.backend.ledger.repository.LedgerEntryRepository;
import vn.anpay.backend.ledger.repository.LedgerTransactionRepository;
import vn.anpay.backend.smartotp.SmartOtpBadSignatureException;
import vn.anpay.backend.smartotp.SmartOtpService;
import vn.anpay.backend.transfer.dto.ConfirmTransferRequest;
import vn.anpay.backend.transfer.entity.TransferRequest;
import vn.anpay.backend.transfer.repository.TransferRequestRepository;
import vn.anpay.backend.transfer.service.TransferIdempotencyLock;
import vn.anpay.backend.wallet.repository.WalletRepository;

@Service
public class DemoUtilityPaymentService {
    public static final String TYPE = "UTILITY_DEMO";
    private static final String CLEARING = "SYSTEM:UTILITY_DEMO";
    private final WalletRepository wallets;
    private final LedgerTransactionRepository transactions;
    private final LedgerAccountRepository accounts;
    private final LedgerEntryRepository entries;
    private final TransferRequestRepository requests;
    private final TransferIdempotencyLock lock;
    private final SmartOtpService smartOtp;
    private final PromotionRepository promotions;
    private final ObjectMapper mapper;
    private final NotificationRepository notifications;
    private final NotificationPushQueue pushQueue;
    private final boolean enabled;

    public DemoUtilityPaymentService(WalletRepository wallets, LedgerTransactionRepository transactions,
            LedgerAccountRepository accounts, LedgerEntryRepository entries, TransferRequestRepository requests,
            TransferIdempotencyLock lock, SmartOtpService smartOtp, PromotionRepository promotions,
            NotificationRepository notifications, NotificationPushQueue pushQueue,
            ObjectMapper mapper, @Value("${UTILITY_PAYMENT_DEMO_ENABLED:false}") boolean enabled) {
        this.wallets = wallets;
        this.transactions = transactions;
        this.accounts = accounts;
        this.entries = entries;
        this.requests = requests;
        this.lock = lock;
        this.smartOtp = smartOtp;
        this.promotions = promotions;
        this.mapper = mapper;
        this.notifications = notifications;
        this.pushQueue = pushQueue;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelay = 30000)
    @Transactional
    public void expirePayments() {
        if (enabled) transactions.failExpiredUtilityPayments();
    }

    public record Order(@NotBlank @Size(max = 128) String service,
                        @NotBlank @Size(max = 128) String provider,
                        @Min(0) @Max(50_000_000) long amount, UUID promotionId) {}
    public record Quote(long subtotal, long discount, long cashback, long total) {}
    public record Result(UUID transactionId, String reference, String status, Quote quote, Long balanceAfter) {}
    private record Payment(Order order, Quote quote, Long balanceAfter) {}

    @Transactional(readOnly = true)
    public Quote quote(Order order) {
        ensureEnabled();
        if (order.promotionId() == null) {
            if (order.amount() < 1_000) throw bad("AMOUNT_INVALID", "Số tiền thanh toán không hợp lệ");
            return new Quote(order.amount(), 0, 0, order.amount());
        }
        var promotion = promotions.findById(order.promotionId())
                .orElseThrow(() -> bad("PROMOTION_UNAVAILABLE", "Ưu đãi không khả dụng"));
        var now = Instant.now();
        if (!promotion.active || (promotion.validFrom != null && now.isBefore(promotion.validFrom))
                || (promotion.validUntil != null && !now.isBefore(promotion.validUntil))) {
            throw bad("PROMOTION_UNAVAILABLE", "Ưu đãi chưa áp dụng hoặc đã hết hạn");
        }
        long subtotal = 150_000;
        long discount = switch (promotion.code) {
            case "WELCOME10", "ANPAY_DEMO_PERCENT" -> subtotal / 10;
            case "DATA5" -> 5_000;
            case "ANPAY_DEMO_FIXED" -> 20_000;
            default -> 0;
        };
        long cashback = "ANPAY_DEMO_CASHBACK".equals(promotion.code) ? 10_000 : 0;
        return new Quote(subtotal, discount, cashback, subtotal - discount);
    }

    @Transactional
    public Result prepare(UUID userId, UUID key, Order order) {
        ensureEnabled();
        lock.acquire(userId, TYPE, key);
        var prior = requests.findByUserIdAndRecipientTypeAndIdempotencyKey(userId, TYPE, key);
        if (prior.isPresent()) {
            var tx = transactions.findById(prior.get().transactionId).orElseThrow();
            var payment = read(tx);
            if (!payment.order().equals(order)) {
                throw new BusinessException("IDEMPOTENCY_CONFLICT", "Nội dung thanh toán đã thay đổi",
                        HttpStatus.CONFLICT);
            }
            return result(tx, payment);
        }

        var quote = quote(order);
        var wallet = wallets.findByUserId(userId)
                .orElseThrow(() -> bad("WALLET_NOT_FOUND", "Không tìm thấy ví"));
        checkBalance(wallet.status, wallet.availableBalance, quote.total());
        var payment = new Payment(order, quote, null);
        var tx = LedgerTransaction.create(TYPE, quote.total());
        tx.status = "AUTH_REQUIRED";
        tx.senderWalletId = wallet.id;
        tx.provider = "ANPAY_UTILITY_SIMULATOR";
        tx.description = "Thanh toán demo · " + order.service();
        tx.metadata = mapper.writeValueAsString(payment);
        transactions.save(tx);

        var request = new TransferRequest();
        request.id = UUID.randomUUID();
        request.userId = userId;
        request.transactionId = tx.id;
        request.recipientType = TYPE;
        request.recipientReference = order.promotionId() == null ? "UTILITY" : order.promotionId().toString();
        request.idempotencyKey = key;
        request.expiresAt = smartOtp.issue(userId, tx);
        request.createdAt = Instant.now();
        requests.save(request);
        return result(tx, payment);
    }

    @Transactional
    public Result renew(UUID userId, UUID id) {
        var tx = ownedTransaction(userId, id);
        var payment = read(tx);
        if ("COMPLETED".equals(tx.status)) return result(tx, payment);
        requirePending(tx);
        var request = requests.findByTransactionId(id).orElseThrow();
        request.expiresAt = smartOtp.renew(userId, tx);
        requests.save(request);
        return result(tx, payment);
    }

    @Transactional(noRollbackFor = SmartOtpBadSignatureException.class)
    public Result confirm(UUID userId, UUID id, ConfirmTransferRequest proof) {
        var tx = ownedTransaction(userId, id);
        var payment = read(tx);
        if ("COMPLETED".equals(tx.status)) return result(tx, payment);
        requirePending(tx);
        var quote = payment.quote();
        if (payment.order().promotionId() != null && !quote.equals(quote(payment.order()))) {
            throw bad("PROMOTION_CHANGED", "Ưu đãi đã thay đổi. Vui lòng mở lại đơn mẫu");
        }
        var wallet = wallets.lockById(tx.senderWalletId).orElseThrow();
        if (!userId.equals(wallet.userId)) throw bad("WALLET_UNAVAILABLE", "Ví không khả dụng");
        checkBalance(wallet.status, wallet.availableBalance, quote.total());
        try {
            smartOtp.verifyAndConsume(userId, tx, proof.deviceId(), proof.signature(), proof.smartOtpCode());
        } catch (SmartOtpBadSignatureException failure) {
            if ("SMART_OTP_LOCKED".equals(failure.code())) {
                tx.status = "FAILED";
                tx.updatedAt = Instant.now();
            }
            throw failure;
        }

        var payer = accounts.findByOwnerTypeAndOwnerId("USER", wallet.id).orElseThrow();
        var clearing = accounts.findByCode(CLEARING).orElseThrow();
        long balanceAfterDebit = wallet.availableBalance - quote.total();
        entries.saveAll(List.of(new LedgerEntry(tx.id, payer.id, -quote.total(), balanceAfterDebit),
                new LedgerEntry(tx.id, clearing.id, quote.total(), 0)));
        wallet.availableBalance = balanceAfterDebit + quote.cashback();
        if (quote.cashback() > 0) {
            entries.saveAll(List.of(new LedgerEntry(tx.id, payer.id, quote.cashback(), wallet.availableBalance),
                    new LedgerEntry(tx.id, clearing.id, -quote.cashback(), 0)));
        }
        wallet.updatedAt = Instant.now();
        wallets.save(wallet);

        var completed = new Payment(payment.order(), quote, wallet.availableBalance);
        tx.metadata = mapper.writeValueAsString(completed);
        tx.status = "COMPLETED";
        tx.completedAt = wallet.updatedAt;
        tx.updatedAt = tx.completedAt;
        transactions.save(tx);
        long debit = quote.total() - quote.cashback();
        String body = payment.order().service() + " · " + money(quote.total());
        if (quote.cashback() > 0) body += ", hoàn " + money(quote.cashback());
        body += ". Số dư ví demo " + money(wallet.availableBalance) + ".";
        var notification = notifications.save(Notification.balanceChange(userId, "UTILITY_DEMO_COMPLETED",
                "Thanh toán demo thành công", body, tx.id, debit, "OUT", wallet.availableBalance));
        pushQueue.enqueue(notification);
        return result(tx, completed);
    }

    private String money(long amount) {
        return String.format(Locale.forLanguageTag("vi-VN"), "%,d ₫", amount);
    }

    private LedgerTransaction ownedTransaction(UUID userId, UUID id) {
        ensureEnabled();
        var request = requests.findByTransactionId(id)
                .filter(item -> TYPE.equals(item.recipientType) && userId.equals(item.userId))
                .orElseThrow(() -> bad("PAYMENT_NOT_FOUND", "Không tìm thấy thanh toán demo"));
        return transactions.lockById(request.transactionId)
                .orElseThrow(() -> bad("PAYMENT_NOT_FOUND", "Không tìm thấy thanh toán demo"));
    }

    private void requirePending(LedgerTransaction tx) {
        if (!"AUTH_REQUIRED".equals(tx.status)) {
            throw bad("PAYMENT_STATE_INVALID", "Thanh toán không còn chờ xác nhận");
        }
    }

    private void checkBalance(String status, long balance, long amount) {
        if (!"ACTIVE".equals(status)) throw bad("WALLET_UNAVAILABLE", "Ví không khả dụng");
        if (balance < amount) throw bad("INSUFFICIENT_BALANCE", "Số dư ví không đủ để thanh toán");
    }

    private Payment read(LedgerTransaction tx) {
        return mapper.readValue(tx.metadata, Payment.class);
    }

    private Result result(LedgerTransaction tx, Payment payment) {
        return new Result(tx.id, tx.reference, tx.status, payment.quote(), payment.balanceAfter());
    }

    private void ensureEnabled() {
        if (!enabled) throw new BusinessException("UTILITY_DEMO_DISABLED",
                "Máy chủ chưa bật thanh toán tiện ích demo", HttpStatus.SERVICE_UNAVAILABLE);
    }

    private BusinessException bad(String code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }
}
