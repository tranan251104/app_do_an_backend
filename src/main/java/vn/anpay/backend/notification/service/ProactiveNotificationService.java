package vn.anpay.backend.notification.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.anpay.backend.notification.entity.Notification;
import vn.anpay.backend.notification.repository.NotificationRepository;
import vn.anpay.backend.user.repository.UserRepository;

import java.time.*;
import java.util.List;
import java.util.SplittableRandom;
import java.util.UUID;

@Service
public class ProactiveNotificationService {
    private static final Logger log = LoggerFactory.getLogger(ProactiveNotificationService.class);
    private static final LocalTime AFTERNOON_START = LocalTime.of(16, 0);

    private static final List<Template> TEMPLATES = List.of(
            new Template(
                    "PROACTIVE_PROMOTIONS",
                    "NEWS",
                    "Khám phá ưu đãi trên AnPay",
                    "Mở AnPay để xem các chương trình ưu đãi và dịch vụ đang có dành cho bạn.",
                    "NORMAL",
                    "OPEN_PROMOTIONS",
                    null,
                    7
            ),
            new Template(
                    "PROACTIVE_MOBILE_TOPUP",
                    "NEWS",
                    "Nạp điện thoại ngay trên AnPay",
                    "Bạn có thể nạp điện thoại trực tiếp trong ứng dụng mà không cần rời AnPay.",
                    "NORMAL",
                    "OPEN_MOBILE_TOPUP",
                    null,
                    7
            ),
            new Template(
                    "PROACTIVE_QR",
                    "NEWS",
                    "Thanh toán QR thuận tiện hơn",
                    "Mở tính năng QR trên AnPay để thanh toán nhanh khi cần.",
                    "NORMAL",
                    "OPEN_QR",
                    null,
                    7
            ),
            new Template(
                    "PROACTIVE_TRANSFER",
                    "NEWS",
                    "Chuyển tiền nhanh với AnPay",
                    "Bạn có thể chuyển tiền ngay trong ứng dụng và theo dõi kết quả trong lịch sử giao dịch.",
                    "NORMAL",
                    "OPEN_TRANSFER",
                    null,
                    7
            ),
            new Template(
                    "PROACTIVE_SERVICES",
                    "NEWS",
                    "Khám phá Dịch vụ AnPay",
                    "Xem thêm các tiện ích và dịch vụ có sẵn ngay trên ứng dụng AnPay.",
                    "LOW",
                    "OPEN_SERVICES",
                    null,
                    7
            ),
            new Template(
                    "PROACTIVE_SECURITY_TIP",
                    "MY",
                    "Mẹo bảo mật tài khoản",
                    "Không chia sẻ mật khẩu hoặc mã OTP cho bất kỳ ai, kể cả người tự xưng là nhân viên hỗ trợ.",
                    "HIGH",
                    null,
                    null,
                    3
            ),
            new Template(
                    "PROACTIVE_QR_CHECK", "NEWS", "Kiểm tra thông tin khi quét QR",
                    "Xem lại tên người nhận và số tiền trên AnPay trước khi xác nhận thanh toán.",
                    "NORMAL", "OPEN_QR", null, 7
            ),
            new Template(
                    "PROACTIVE_TRANSFER_CHECK", "NEWS", "Xem lại người nhận trước khi chuyển tiền",
                    "Đối chiếu tên người nhận và số tiền trên màn hình xác nhận để tránh chuyển nhầm.",
                    "NORMAL", "OPEN_TRANSFER", null, 7
            ),
            new Template(
                    "PROACTIVE_TOPUP_CHECK", "NEWS", "Nạp điện thoại đúng số",
                    "Kiểm tra lại số điện thoại và mệnh giá trước khi xác nhận nạp trên AnPay.",
                    "NORMAL", "OPEN_MOBILE_TOPUP", null, 7
            ),
            new Template(
                    "PROACTIVE_SUPPORT_TIP", "MY", "Cẩn thận với cuộc gọi giả danh hỗ trợ",
                    "Khi cần trợ giúp về ví, hãy mở AnPay và kiểm tra kênh hỗ trợ chính thức.",
                    "NORMAL", null, null, 7
            )
    );

    private final NotificationRepository repository;
    private final NotificationPushQueue pushQueue;
    private final UserRepository users;
    private final ZoneId zoneId;

    public ProactiveNotificationService(
            NotificationRepository repository,
            NotificationPushQueue pushQueue,
            UserRepository users,
            @Value("${app.notification.proactive.zone:Asia/Ho_Chi_Minh}") String zone
    ) {
        this.repository = repository;
        this.pushQueue = pushQueue;
        this.users = users;
        this.zoneId = ZoneId.of(zone);
    }

    @Transactional
    public boolean sendForSlot(UUID userId, Instant runStartedAt) {
        ZonedDateTime localRun = runStartedAt.atZone(zoneId);
        LocalDate date = localRun.toLocalDate();
        Instant afternoonStart = date.atTime(AFTERNOON_START).atZone(zoneId).toInstant();
        boolean afternoon = !runStartedAt.isBefore(afternoonStart);
        Instant from = afternoon ? afternoonStart : date.atStartOfDay(zoneId).toInstant();
        Instant to = afternoon ? date.plusDays(1).atStartOfDay(zoneId).toInstant() : afternoonStart;

        // Serialize the check and insert across backend instances for the same user.
        var user = users.lockById(userId);
        if (user.isEmpty() || !"ACTIVE".equals(user.get().status)
                || repository.countProactiveForUserBetween(userId, from, to) > 0) {
            return false;
        }

        Template template = selectTemplate(userId, date, afternoon);
        Instant expiresAt = runStartedAt.plus(Duration.ofDays(template.expiresAfterDays()));
        Notification notification = Notification.proactive(
                userId,
                template.type(),
                template.category(),
                template.title(),
                template.body(),
                template.priority(),
                template.actionType(),
                template.actionData(),
                expiresAt
        );

        notification.createdAt = runStartedAt;
        notification = repository.save(notification);
        pushQueue.enqueue(notification);
        log.info(
                "[PROACTIVE_NOTIFICATION] Created notificationId={} userId={} type={} actionType={}",
                notification.id,
                userId,
                notification.type,
                notification.actionType
        );
        return true;
    }

    private Template selectTemplate(UUID userId, LocalDate date, boolean afternoon) {
        long seed = userId.getMostSignificantBits() ^ userId.getLeastSignificantBits() ^ date.toEpochDay();
        var random = new SplittableRandom(seed);
        int size = TEMPLATES.size();
        int morningIndex = random.nextInt(size);
        int index = afternoon ? (morningIndex + 1 + random.nextInt(size - 1)) % size : morningIndex;
        return TEMPLATES.get(index);
    }

    private record Template(
            String type,
            String category,
            String title,
            String body,
            String priority,
            String actionType,
            String actionData,
            int expiresAfterDays
    ) {
    }
}
