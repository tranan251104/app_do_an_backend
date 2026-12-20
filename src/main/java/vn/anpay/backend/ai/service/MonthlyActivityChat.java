package vn.anpay.backend.ai.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import vn.anpay.backend.ledger.repository.LedgerTransactionRepository;
import vn.anpay.backend.ledger.repository.LedgerTransactionRepository.ActivityGroup;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.Clock;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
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
            "\\b(thu chi|chi tieu|khoan chi|tien chi|chi phi|chi|tieu|tien ra|tien vao|thu nhap"
            + "|tien thu|tien nhan|nhan duoc|tien ich|dich vu|tinh nang|giao dich)\\b");
    private static final Pattern REQUEST = Pattern.compile(
            "\\b(?:nho ban|ban co the|ban hay|vui long|lam on|giup|dum|ho|cho|xem|hoi|biet|muon|can"
            + "|thong ke|tong hop|tong ket|bao cao|liet ke|kiem tra|tra cuu|phan tich|tinh|tong cong|tong"
            + "|toi|minh|em|chinh|ca nhan|cua|da|het|dung|su dung|thuc hien|co|nhung|cac|khoan|so tien"
            + "|bao nhieu|tien|la|gi|nao|ra sao|nhu the nao|tren|trong|qua|ung dung|app|anpay|vi"
            + "|nhe|voi|a|khong|duoc|vay|roi|the|di|tat ca|toan bo|bao gom|bao nhieu lan|lan|nhu nao|tung|ma)\\b");
    private static final Pattern PERSONAL = Pattern.compile(
            "\\b(?:thong ke|tong hop|tong ket|bao cao|liet ke|da|cua (?:toi|minh|em)|bao nhieu)\\b");
    private static final Pattern ADVICE = Pattern.compile(
            "\\b(?:cach|lam sao|huong dan|nen|meo|quan ly|lap ke hoach|ngan sach|tiet kiem)\\b");
    private static final String EXAMPLE = "Bạn muốn xem tháng nào? Ví dụ “Thống kê chi tiêu tháng 11” "
            + "hoặc “Tháng này tôi đã dùng những tiện ích gì?”.";

    // order.service is supplied by the client. Never echo arbitrary text from payment metadata.
    private static final Set<String> SERVICES = Set.of(
            "Tiền điện", "Tiền nước", "Internet", "Truyền hình", "Học phí", "Điện thoại trả sau",
            "Tiền nhà trọ", "Phí bảo hiểm", "Phí rác thải", "Nạp tiền điện thoại", "Mua mã thẻ",
            "Đăng ký 3G/4G", "Đăng ký Nhạc chờ", "Internet/Truyền hình", "Chuyển vùng quốc tế",
            "Đơn hàng ưu đãi", "Mua vé số", "Vé máy bay", "Vé tàu", "Vé xe khách", "Taxi", "Thuê xe");

    private final LedgerTransactionRepository ledger;
    private final Clock clock;

    @Autowired
    MonthlyActivityChat(LedgerTransactionRepository ledger) {
        this(ledger, Clock.system(ZONE));
    }

    MonthlyActivityChat(LedgerTransactionRepository ledger, Clock clock) {
        this.ledger = ledger;
        this.clock = clock.withZone(ZONE);
    }

    String reply(UUID userId, String question) {
        var subject = SUBJECT.matcher(question);
        if (!subject.find() || ADVICE.matcher(question).find()) return null;
        var period = MONTH.matcher(question);
        boolean dated = period.find();
        if (!dated && !PERSONAL.matcher(question).find()) return null;
        var report = switch (subject.group()) {
            case "tien ich", "dich vu", "tinh nang" -> Report.SERVICES;
            case "thu chi", "giao dich" -> Report.BOTH;
            case "tien vao", "thu nhap", "tien thu", "tien nhan", "nhan duoc" -> Report.INCOME;
            default -> Report.SPENDING;
        };
        // Accept the period before or after the subject. Don't silently drop names,
        // extra date ranges or filters that would change the meaning of a total.
        String remaining = dated ? question.substring(0, period.start()) + " " + question.substring(period.end()) : question;
        remaining = SUBJECT.matcher(remaining).replaceFirst(" ");
        if (!REQUEST.matcher(remaining).replaceAll(" ").isBlank()) {
            if (dated || question.contains("thong ke")) return EXAMPLE;
            return null;
        }
        YearMonth now = YearMonth.now(clock);
        YearMonth month = now;
        if (dated) {
            String value = period.group(1);
            String year = period.group(2);
            if (value.matches("\\d+")) {
                int number = Integer.parseInt(value);
                if (number < 1 || number > 12) return "Vui lòng chọn tháng từ 1 đến 12.";
                int y = switch (year == null ? "nay" : year) {
                    case "nay" -> now.getYear();
                    case "ngoai" -> now.getYear() - 1;
                    default -> Integer.parseInt(year);
                };
                month = YearMonth.of(y, number);
                if (year == null && month.isAfter(now)) month = month.minusYears(1);
            } else if (year != null) {
                return EXAMPLE;
            } else if (!value.equals("nay") && !value.equals("hien tai")) {
                month = now.minusMonths(1);
            }
        }
        if (month.isAfter(now)) return "Tháng " + PERIOD.format(month) + " chưa bắt đầu.";
        return summarize(userId, month, report);
    }

    private enum Report { SPENDING, INCOME, BOTH, SERVICES }

    private String summarize(UUID userId, YearMonth month, Report report) {
        var groups = ledger.summarizeActivity(userId, month.atDay(1).atStartOfDay(ZONE).toInstant(),
                month.plusMonths(1).atDay(1).atStartOfDay(ZONE).toInstant());
        var items = new LinkedHashMap<String, Item>();
        BigDecimal income = BigDecimal.ZERO;
        BigDecimal expense = BigDecimal.ZERO;
        for (var group : groups) {
            boolean out = group.getOutgoing();
            if ((report == Report.SPENDING && !out) || (report == Report.INCOME && out)) continue;
            if (report == Report.SERVICES && !out && !"TOP_UP".equals(group.getKind())) continue;
            if (out) expense = expense.add(group.getTotal());
            else income = income.add(group.getTotal());
            items.merge(label(group), new Item(group.getUses(), group.getTotal()), Item::plus);
        }
        String date = PERIOD.format(month);
        var money = NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN"));
        var reply = new StringBuilder("Tháng ").append(date);
        if (report == Report.SERVICES) {
            if (items.isEmpty()) return "Tháng " + date + " chưa ghi nhận tiện ích nào có giao dịch thành công.";
            reply.append(", bạn đã dùng các tiện ích sau theo lịch sử giao dịch thành công.");
        } else {
            if (report != Report.SPENDING) reply.append(", tổng thu ").append(money.format(income)).append(" VND");
            if (report != Report.INCOME) reply.append(", tổng chi ").append(money.format(expense)).append(" VND");
            reply.append(".");
            if (items.isEmpty()) return reply + " Không có giao dịch thành công phù hợp.";
        }
        items.forEach((name, item) -> reply.append("\n• ").append(name).append(" · ").append(item.uses())
                .append(" lần · ").append(money.format(item.amount())).append(" VND"));
        if (report == Report.SERVICES) reply.append("\nCác lần chỉ mở tiện ích không được ghi nhận.");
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
