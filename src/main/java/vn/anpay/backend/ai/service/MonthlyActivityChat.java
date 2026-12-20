package vn.anpay.backend.ai.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import vn.anpay.backend.ai.service.ChatDecision.View;
import vn.anpay.backend.ai.service.MonthlyChatMemory.Selection;
import vn.anpay.backend.ai.service.MonthlyChatMemory.Topic;
import vn.anpay.backend.common.security.CurrentUser;
import vn.anpay.backend.ledger.repository.LedgerTransactionRepository;
import vn.anpay.backend.ledger.repository.LedgerTransactionRepository.ActivityGroup;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Service
class MonthlyActivityChat {
    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter PERIOD = DateTimeFormatter.ofPattern("MM/yyyy");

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

    record Context(YearMonth currentMonth, Selection previousReport) {}

    Context context(CurrentUser user) {
        return new Context(YearMonth.now(clock), memory.recall(user));
    }

    String reply(CurrentUser user, ChatDecision decision, YearMonth now) {
        var report = lookup(user, decision, now);
        remember(user, List.of(report));
        return report.text();
    }

    record Report(Selection selection, String text, BigDecimal income, BigDecimal expense) {}

    void remember(CurrentUser user, List<Report> reports) {
        if (reports.isEmpty()) {
            clear(user);
            return;
        }
        var months = new TreeSet<YearMonth>();
        var topics = EnumSet.noneOf(Topic.class);
        View view = View.DEFAULT;
        for (var report : reports) {
            var selection = report.selection();
            topics.addAll(selection.topics());
            if (selection.month() != null) months.add(selection.month());
            if (selection.view() == View.DETAILS || view == View.DEFAULT) view = selection.view();
        }
        memory.remember(user, new Selection(months.isEmpty() ? null : months.last(), topics, view,
                months.size() == 2 ? months.first() : null));
    }

    static YearMonth resolveMonth(String period, YearMonth now) {
        return switch (period) {
            case "CURRENT" -> now;
            case "PREVIOUS" -> now.minusMonths(1);
            case "INVALID", "MULTIPLE" -> null;
            default -> numberedMonth(period, now);
        };
    }

    Report lookup(CurrentUser user, ChatDecision decision, YearMonth now) {
        var topics = reportTopics(decision.intent());
        View view = decision.view();
        String period = decision.period();
        YearMonth month = resolveMonth(period, now);
        if (month == null || month.isAfter(now)) {
            String message = switch (period) {
                case "INVALID" -> "Vui lòng chọn tháng từ 1 đến 12.";
                case "MULTIPLE" -> "Mình có thể so sánh hai tháng. Bạn muốn xem tháng nào?";
                default -> "Tháng " + PERIOD.format(month) + " chưa bắt đầu.";
            };
            return new Report(new Selection(null, topics, view), message, null, null);
        }
        var selection = new Selection(month, topics, view);
        if (topics.isEmpty()) return new Report(selection, decision.answer(), null, null);
        return summarize(user.userId(), selection);
    }

    // The provider's period is validated by ChatDecision. An omitted year uses the last started month.
    private static YearMonth numberedMonth(String period, YearMonth now) {
        if (period.startsWith("LAST_YEAR-")) {
            return YearMonth.of(now.getYear() - 1, Integer.parseInt(period.substring("LAST_YEAR-".length())));
        }
        if (period.length() > 2) return YearMonth.parse(period);
        YearMonth month = now.withMonth(Integer.parseInt(period));
        return month.isAfter(now) ? month.minusYears(1) : month;
    }

    private static EnumSet<Topic> reportTopics(ChatDecision.Intent intent) {
        return switch (intent) {
            case INCOME -> EnumSet.of(Topic.INCOME);
            case SPENDING -> EnumSet.of(Topic.SPENDING);
            case CASH_FLOW -> EnumSet.of(Topic.INCOME, Topic.SPENDING);
            case SERVICES -> EnumSet.of(Topic.SERVICES);
            case PROMOTIONS -> EnumSet.of(Topic.PROMOTIONS);
            case MONTH_ONLY -> EnumSet.noneOf(Topic.class);
            default -> throw new IllegalArgumentException("Expected report intent");
        };
    }

    private Report summarize(UUID userId, Selection selection) {
        var month = selection.month();
        var topics = selection.topics();
        var view = selection.view();
        Instant start = month.atDay(1).atStartOfDay(ZONE).toInstant();
        Instant end = month.plusMonths(1).atDay(1).atStartOfDay(ZONE).toInstant();
        var money = NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN"));
        var reply = new StringBuilder("Tháng ").append(PERIOD.format(month));
        boolean spending = topics.contains(Topic.SPENDING);
        boolean earnings = topics.contains(Topic.INCOME);
        boolean services = topics.contains(Topic.SERVICES);
        BigDecimal income = BigDecimal.ZERO;
        BigDecimal expense = BigDecimal.ZERO;
        if (spending || earnings || services) {
            var items = new LinkedHashMap<String, Item>();
            for (var group : ledger.summarizeActivity(userId, start, end)) {
                boolean out = group.getOutgoing();
                if (out) expense = expense.add(group.getTotal());
                else income = income.add(group.getTotal());
                boolean requestedDirection = out ? spending : earnings;
                boolean usedService = services && (out || "TOP_UP".equals(group.getKind()));
                if (!requestedDirection && !usedService) continue;
                items.merge(label(group), new Item(group.getUses(), group.getTotal()), Item::plus);
            }
            if (earnings) reply.append(", bạn có tổng thu ").append(money.format(income)).append(" VND");
            if (spending) reply.append(earnings ? " và tổng chi " : ", bạn có tổng chi ")
                    .append(money.format(expense)).append(" VND");
            if (earnings && spending) {
                BigDecimal net = income.subtract(expense);
                reply.append(".\nChênh lệch ").append(net.signum() > 0 ? "+" : "")
                        .append(money.format(net)).append(" VND");
            }
            if (services && view == View.TOTALS && !items.isEmpty()) {
                reply.append(earnings ? "\nSố nhóm giao dịch thành công" : "\nSố nhóm tiện ích đã dùng")
                        .append(" là ").append(items.size()).append(".");
            } else if (services) {
                if (items.isEmpty()) reply.append(", chưa ghi nhận tiện ích nào có giao dịch thành công.");
                else reply.append(earnings ? "\nGiao dịch thành công" : "\nTiện ích có giao dịch thành công");
            } else {
                reply.append(".");
                if (items.isEmpty()) {
                    if (earnings && spending) reply.append("\nChưa có giao dịch thành công trong tháng này.");
                    else reply.append(earnings ? "\nChưa ghi nhận tiền vào." : "\nChưa ghi nhận tiền ra.");
                }
            }
            if (view != View.TOTALS) {
                BigDecimal total = earnings ? income : expense;
                boolean showShare = view == View.DETAILS && !services && spending != earnings && total.signum() > 0;
                items.entrySet().stream().sorted(java.util.Map.Entry.comparingByValue(
                        Comparator.comparing(Item::amount).reversed())).forEach(entry -> {
                    var item = entry.getValue();
                    reply.append("\n• ").append(entry.getKey()).append(" · ").append(item.uses())
                            .append(" lần · ").append(money.format(item.amount())).append(" VND");
                    if (showShare) reply.append(" (").append(percent(item.amount(), total)).append(")");
                });
            }
            if (services && !items.isEmpty() && view != View.TOTALS) {
                reply.append("\nCác lần chỉ mở tiện ích không được ghi nhận.");
            }
        }
        if (topics.contains(Topic.PROMOTIONS)) {
            var promotions = ledger.summarizePromotions(userId, start, end);
            if (promotions.isEmpty()) return new Report(selection,
                    reply.append("\nChưa ghi nhận ưu đãi nào được áp dụng thành công.").toString(), null, null);
            if (view == View.TOTALS) {
                long uses = promotions.stream().mapToLong(p -> p.getUses()).sum();
                return new Report(selection, reply.append("\nBạn đã dùng ưu đãi ").append(uses)
                        .append(" lần trong giao dịch demo.").toString(), null, null);
            }
            reply.append("\n\nƯu đãi đã dùng trong giao dịch demo");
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
        return new Report(selection, reply.toString(), earnings ? income : null, spending ? expense : null);
    }

    private static String percent(BigDecimal amount, BigDecimal base) {
        return amount.movePointRight(2).divide(base, 1, RoundingMode.HALF_UP)
                .stripTrailingZeros().toPlainString().replace('.', ',') + "%";
    }

    static String compare(List<Report> reports, YearMonth currentMonth) {
        var months = new TreeSet<YearMonth>();
        for (var report : reports) {
            if (report.selection().month() != null) months.add(report.selection().month());
        }
        if (months.size() != 2) return "";
        var summary = new StringBuilder();
        for (boolean incoming : new boolean[]{true, false}) {
            BigDecimal earlier = null;
            BigDecimal later = null;
            for (var report : reports) {
                var amount = incoming ? report.income() : report.expense();
                if (amount == null) continue;
                if (months.first().equals(report.selection().month())) earlier = amount;
                else later = amount;
            }
            if (earlier == null || later == null) continue;
            if (summary.isEmpty()) summary.append("Tháng ").append(PERIOD.format(months.last()))
                    .append(" so với tháng ").append(PERIOD.format(months.first()));
            var delta = later.subtract(earlier);
            summary.append(incoming ? "\n• Tiền vào " : "\n• Tiền ra ");
            if (delta.signum() == 0) {
                summary.append("không đổi.");
                continue;
            }
            summary.append(delta.signum() > 0 ? "tăng " : "giảm ")
                    .append(NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN")).format(delta.abs())).append(" VND");
            if (earlier.signum() > 0) summary.append(" (").append(percent(delta.abs(), earlier)).append(")");
            summary.append(".");
        }
        if (!summary.isEmpty() && months.last().equals(currentMonth)) {
            summary.append("\nTháng này mới tính đến hôm nay, còn tháng đối chiếu được tính cả tháng.");
        }
        return summary.toString();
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
