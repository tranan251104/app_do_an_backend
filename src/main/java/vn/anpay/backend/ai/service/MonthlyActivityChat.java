package vn.anpay.backend.ai.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import vn.anpay.backend.ai.service.MonthlyChatMemory.Selection;
import vn.anpay.backend.ai.service.MonthlyChatMemory.Topic;
import vn.anpay.backend.common.security.CurrentUser;
import vn.anpay.backend.ledger.repository.LedgerTransactionRepository;
import vn.anpay.backend.ledger.repository.LedgerTransactionRepository.ActivityGroup;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
class MonthlyActivityChat {
    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter PERIOD = DateTimeFormatter.ofPattern("MM/yyyy");
    private static final Pattern MONTH = Pattern.compile(
            "\\b(?:(?:trong|vao|cua) )?thang (nay|hien tai|truoc|vua roi|vua qua|roi|qua|\\d{1,2})"
            + "(?: (?:nam )?(\\d{4}|nay|ngoai))?\\b");
    private static final Pattern SUBJECT = Pattern.compile(
            "\\b(thu chi|chi tieu|khoan chi|tien chi|chi phi|chi(?! (?:uu dai|tien ich|xem|hien thi|voucher))"
            + "|tieu|tien ra|tien vao|thu nhap|tien thu|tien nhan|nhan duoc(?! (?:uu dai|voucher|ma giam gia))"
            + "|tien ich|dich vu|tinh nang|giao dich|uu dai|khuyen mai|voucher|ma giam gia|hoan tien)\\b");
    private static final Pattern PERSONAL = Pattern.compile(
            "\\b(?:thong ke|tong hop|tong ket|bao cao|liet ke|da|cua (?:toi|minh|em)|bao nhieu)\\b");
    private static final Pattern ADVICE = Pattern.compile(
            "\\b(?:cach|lam sao|huong dan|nen|meo|quan ly|lap ke hoach|ngan sach|tiet kiem)\\b");
    private static final Pattern SHORT_FOLLOW_UP = Pattern.compile(
            "(?:(?:con|vay|the|chi|xem|cho toi xem|thi sao|thi the nao|nua|thi|sao|nao|gi|va|hay|hoac)\\b *){0,12}");
    private static final Pattern MORE_DATES = Pattern.compile(
            "\\b(?:thang|tuan|ngay|hom qua|hom nay|quy|tu nam|den nam|\\d+)\\b");
    private static final String WHICH_REPORT = "Bạn muốn xem thu chi, tiện ích hay ưu đãi đã dùng";

    // order.service is supplied by the client. Never echo arbitrary text from payment metadata.
    private static final Set<String> SERVICES = Set.of(
            "Tiền điện", "Tiền nước", "Internet", "Truyền hình", "Học phí", "Điện thoại trả sau",
            "Tiền nhà trọ", "Phí bảo hiểm", "Phí rác thải", "Nạp tiền điện thoại", "Mua mã thẻ",
            "Đăng ký 3G/4G", "Đăng ký Nhạc chờ", "Internet/Truyền hình", "Chuyển vùng quốc tế",
            "Đơn hàng ưu đãi", "Mua vé số", "Vé máy bay", "Vé tàu", "Vé xe khách", "Taxi", "Thuê xe");

    private final LedgerTransactionRepository ledger;
    private final MonthlyChatMemory memory;
    private final Clock clock;

    @Autowired
    MonthlyActivityChat(LedgerTransactionRepository ledger, MonthlyChatMemory memory) {
        this(ledger, memory, Clock.system(ZONE));
    }

    MonthlyActivityChat(LedgerTransactionRepository ledger, MonthlyChatMemory memory, Clock clock) {
        this.ledger = ledger;
        this.memory = memory;
        this.clock = clock.withZone(ZONE);
    }

    void clear(CurrentUser user) {
        memory.remember(user, null);
    }

    String reply(CurrentUser user, String question) {
        var period = MONTH.matcher(question);
        boolean dated = period.find();
        String remaining = dated ? question.substring(0, period.start()) + " " + question.substring(period.end()) : question;
        var topics = topics(remaining);
        boolean brief = SHORT_FOLLOW_UP.matcher(SUBJECT.matcher(remaining).replaceAll(" ").strip()).matches();
        if (topics.isEmpty() && !(dated && brief)) return null;
        if (ADVICE.matcher(question).find() || (!dated && question.endsWith(" la gi") && !question.contains("da "))) {
            return null;
        }

        // An explicit subject or month replaces only that part of the previous selection.
        Selection prior = (topics.isEmpty() || !dated) ? memory.recall(user) : null;
        if (!dated && !PERSONAL.matcher(question).find() && !(brief && prior != null)) return null;
        if (topics.isEmpty() && prior != null) topics.addAll(prior.topics());
        if (MORE_DATES.matcher(remaining).find()) {
            memory.remember(user, new Selection(null, topics));
            return "Mình có thể tổng hợp từng tháng. Bạn muốn xem tháng nào trước?";
        }
        YearMonth now = YearMonth.now(clock);
        YearMonth month = now;
        if (dated) {
            String value = period.group(1);
            String year = period.group(2);
            if (value.matches("\\d+")) {
                int number = Integer.parseInt(value);
                if (number < 1 || number > 12) {
                    memory.remember(user, new Selection(null, topics));
                    return "Vui lòng chọn tháng từ 1 đến 12.";
                }
                int y = switch (year == null ? "nay" : year) {
                    case "nay" -> now.getYear();
                    case "ngoai" -> now.getYear() - 1;
                    default -> Integer.parseInt(year);
                };
                month = YearMonth.of(y, number);
                if (year == null && month.isAfter(now)) month = month.minusYears(1);
            } else if (!value.equals("nay") && !value.equals("hien tai")) {
                month = now.minusMonths(1);
            }
        } else if (prior != null && prior.month() != null) {
            month = prior.month();
        }

        if (month.isAfter(now)) {
            memory.remember(user, new Selection(null, topics));
            return "Tháng " + PERIOD.format(month) + " chưa bắt đầu.";
        }
        var selection = new Selection(month, topics);
        if (topics.isEmpty()) {
            memory.remember(user, selection);
            return WHICH_REPORT + " trong tháng " + PERIOD.format(month) + "?";
        }
        String answer = summarize(user.userId(), month, topics);
        memory.remember(user, selection);
        return answer;
    }

    private static EnumSet<Topic> topics(String question) {
        var topics = EnumSet.noneOf(Topic.class);
        var match = SUBJECT.matcher(question);
        boolean transactions = false;
        while (match.find()) {
            switch (match.group()) {
                case "tien ich", "dich vu", "tinh nang" -> topics.add(Topic.SERVICES);
                case "uu dai", "khuyen mai", "voucher", "ma giam gia", "hoan tien" -> topics.add(Topic.PROMOTIONS);
                case "thu chi" -> topics.addAll(EnumSet.of(Topic.INCOME, Topic.SPENDING));
                case "giao dich" -> transactions = true;
                case "tien vao", "thu nhap", "tien thu", "tien nhan", "nhan duoc" -> topics.add(Topic.INCOME);
                default -> topics.add(Topic.SPENDING);
            }
        }
        if (topics.isEmpty() && transactions) topics.addAll(EnumSet.of(Topic.INCOME, Topic.SPENDING));
        return topics;
    }

    private String summarize(UUID userId, YearMonth month, Set<Topic> topics) {
        Instant start = month.atDay(1).atStartOfDay(ZONE).toInstant();
        Instant end = month.plusMonths(1).atDay(1).atStartOfDay(ZONE).toInstant();
        var money = NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN"));
        var reply = new StringBuilder("Tháng ").append(PERIOD.format(month));
        boolean spending = topics.contains(Topic.SPENDING);
        boolean earnings = topics.contains(Topic.INCOME);
        boolean services = topics.contains(Topic.SERVICES);
        if (spending || earnings || services) {
            var items = new LinkedHashMap<String, Item>();
            BigDecimal income = BigDecimal.ZERO;
            BigDecimal expense = BigDecimal.ZERO;
            for (var group : ledger.summarizeActivity(userId, start, end)) {
                boolean out = group.getOutgoing();
                if (out) expense = expense.add(group.getTotal());
                else income = income.add(group.getTotal());
                boolean requestedDirection = out ? spending : earnings;
                boolean usedService = services && (out || "TOP_UP".equals(group.getKind()));
                if (!requestedDirection && !usedService) continue;
                items.merge(label(group), new Item(group.getUses(), group.getTotal()), Item::plus);
            }
            if (earnings) reply.append(", tổng thu ").append(money.format(income)).append(" VND");
            if (spending) reply.append(", tổng chi ").append(money.format(expense)).append(" VND");
            if (services) {
                if (items.isEmpty()) reply.append(", chưa ghi nhận tiện ích nào có giao dịch thành công.");
                else reply.append(earnings ? "\nGiao dịch thành công" : "\nTiện ích có giao dịch thành công");
            } else if (items.isEmpty()) reply.append(". Không có giao dịch thành công phù hợp.");
            else reply.append(".");
            items.forEach((name, item) -> reply.append("\n• ").append(name).append(" · ").append(item.uses())
                    .append(" lần · ").append(money.format(item.amount())).append(" VND"));
            if (services && !items.isEmpty()) reply.append("\nCác lần chỉ mở tiện ích không được ghi nhận.");
        }
        if (topics.contains(Topic.PROMOTIONS)) {
            var promotions = ledger.summarizePromotions(userId, start, end);
            if (promotions.isEmpty()) reply.append("\nChưa ghi nhận ưu đãi nào được áp dụng thành công.");
            else reply.append("\n\nƯu đãi đã dùng trong giao dịch demo");
            for (var promotion : promotions) {
                reply.append("\n• ").append(promotion.getTitle()).append(" · ").append(promotion.getUses()).append(" lần");
                if (promotion.getDiscount().signum() > 0) {
                    reply.append(" · giảm ").append(money.format(promotion.getDiscount())).append(" VND");
                }
                if (promotion.getCashback().signum() > 0) {
                    reply.append(" · hoàn ").append(money.format(promotion.getCashback())).append(" VND");
                }
            }
        }
        return reply.toString();
    }

    private record Item(long uses, BigDecimal amount) {
        Item plus(Item other) {
            return new Item(uses + other.uses, amount.add(other.amount));
        }
    }

    private static String label(ActivityGroup group) {
        return switch (group.getKind()) {
            case "INTERNAL_TRANSFER" -> group.getOutgoing() ? "Chuyển tiền AnPay" : "Nhận tiền AnPay";
            case "LUCKY_MONEY" -> group.getOutgoing() ? "Gửi lì xì" : "Nhận lì xì";
            case "TOP_UP" -> "Nạp tiền vào ví";
            case "WITHDRAWAL" -> "Rút tiền về ngân hàng";
            case "EXTERNAL_BANK_TRANSFER" -> "Chuyển tiền ngân hàng";
            case "UTILITY_DEMO" -> group.getService() != null && SERVICES.contains(group.getService())
                    ? group.getService() + " (demo)" : "Tiện ích khác (demo)";
            default -> group.getOutgoing() ? "Khoản chi khác" : "Khoản thu khác";
        };
    }
}
