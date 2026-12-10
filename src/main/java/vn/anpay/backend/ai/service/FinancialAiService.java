package vn.anpay.backend.ai.service;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import vn.anpay.backend.transaction.service.TransactionService;
import vn.anpay.backend.wallet.repository.WalletRepository;

import java.text.NumberFormat;
import java.text.Normalizer;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class FinancialAiService {
    private static final Locale VIETNAMESE = Locale.forLanguageTag("vi-VN");
    private static final DateTimeFormatter TRANSACTION_DATE =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", VIETNAMESE).withZone(ZoneId.of("Asia/Ho_Chi_Minh"));
    private static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");
    private static final Pattern WORD_SEPARATOR = Pattern.compile("[^a-z0-9]+");
    private static final int RECENT_TRANSACTION_LIMIT = 10;
    private static final String NO_WALLET = "Ví của tài khoản đang đăng nhập chưa được thiết lập.";

    private final OpenAiClient openAiClient;
    private final WalletRepository wallets;
    private final TransactionService transactions;

    public FinancialAiService(OpenAiClient openAiClient, WalletRepository wallets,
                              TransactionService transactions) {
        this.openAiClient = openAiClient;
        this.wallets = wallets;
        this.transactions = transactions;
    }

    public String chat(UUID userId, String userMessage) {
        String question = normalize(userMessage);
        if (containsAny(question, "so du", "vi con bao nhieu", "tien trong vi", "con bao nhieu tien")) {
            return wallets.findByUserId(userId)
                    .map(wallet -> "Số dư khả dụng của ví đang đăng nhập là " + formatMoney(wallet.availableBalance) + ".")
                    .orElse(NO_WALLET);
        }
        if (containsAny(question, "lich su", "giao dich gan day", "giao dich moi nhat", "giao dich vua qua", "liet ke giao dich")) {
            return recentTransactions(userId);
        }
        if (containsAny(question, "ngan sach")) {
            return openAiClient.generateContent(OpenAiClient.Topic.BUDGET);
        }
        if (containsAny(question, "tiet kiem")) {
            return openAiClient.generateContent(OpenAiClient.Topic.SAVINGS);
        }
        if (containsAny(question, "quan ly chi tieu", "kiem soat chi tieu", "theo doi chi tieu")) {
            return openAiClient.generateContent(OpenAiClient.Topic.SPENDING);
        }
        if (containsAny(question, "an toan giao dich", "lua dao", "bao mat tai khoan", "bao ve tai khoan")) {
            return openAiClient.generateContent(OpenAiClient.Topic.SAFETY);
        }
        return "Bạn có thể hỏi số dư khả dụng, giao dịch gần đây của ví đang đăng nhập, "
                + "hoặc chọn chủ đề lập ngân sách, tiết kiệm, quản lý chi tiêu hay an toàn giao dịch.";
    }

    private String recentTransactions(UUID userId) {
        if (wallets.findByUserId(userId).isEmpty()) {
            return NO_WALLET;
        }
        var recent = transactions.list(userId, PageRequest.of(0, RECENT_TRANSACTION_LIMIT),
                null, null, "COMPLETED", null, null, null).getContent();
        if (recent.isEmpty()) {
            return "Không có giao dịch hoàn tất nào trong khoảng lịch sử gần đây của ví đang đăng nhập.";
        }
        StringBuilder reply = new StringBuilder("Giao dịch hoàn tất gần đây của ví đang đăng nhập:");
        for (var transaction : recent) {
            reply.append("\n• ").append(TRANSACTION_DATE.format(transaction.createdAt()))
                    .append(" · ").append(transaction.title())
                    .append(" · ").append(formatMoney(transaction.amount()));
        }
        return reply.toString();
    }

    private static String normalize(String message) {
        String decomposed = Normalizer.normalize(message.toLowerCase(Locale.ROOT).replace('đ', 'd'),
                Normalizer.Form.NFD);
        String withoutDiacritics = DIACRITICS.matcher(decomposed).replaceAll("");
        return " " + WORD_SEPARATOR.matcher(withoutDiacritics).replaceAll(" ").trim() + " ";
    }

    private static boolean containsAny(String question, String... phrases) {
        for (String phrase : phrases) {
            if (question.contains(" " + phrase + " ")) {
                return true;
            }
        }
        return false;
    }

    private static String formatMoney(long amount) {
        return NumberFormat.getIntegerInstance(VIETNAMESE).format(amount) + " VND";
    }
}
