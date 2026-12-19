package vn.anpay.backend.notification.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import vn.anpay.backend.notification.repository.PushDeviceRepository;

import java.util.Map;
import java.util.UUID;

@Service
public class PushDeliveryService {
    private static final Logger log = LoggerFactory.getLogger(PushDeliveryService.class);

    private final PushDeviceRepository devices;
    private final PushDeviceService deviceService;
    private final FcmPushService fcm;

    public PushDeliveryService(
            PushDeviceRepository devices,
            PushDeviceService deviceService,
            FcmPushService fcm
    ) {
        this.devices = devices;
        this.deviceService = deviceService;
        this.fcm = fcm;
    }

    public boolean sendDemoPasswordResetOtp(UUID userId, String requestedToken, String code) {
        // Logout stops unsolicited pushes. A demo recovery request from the same installation
        // may request a single code without re-enabling notifications or changing token ownership.
        var device = (requestedToken == null
                ? devices.findFirstByUserIdAndEnabledTrueOrderByLastSeenAtDesc(userId)
                : devices.findByFcmToken(requestedToken).filter(d -> userId.equals(d.userId))).orElse(null);
        if (device == null) return false;
        try {
            // Flutter excludes DEMO_PHONE_OTP messages from its persistent notification history.
            fcm.send(device.fcmToken, "AnPay - Đặt lại mật khẩu (DEMO)",
                    "Mã khôi phục mật khẩu: " + code + ". Không chia sẻ mã này.",
                    Map.of("type", "DEMO_PHONE_OTP", "purpose", "DEMO_PASSWORD_RESET"));
            log.info("[DEMO_RESET_FCM_ACCEPTED] deviceId={}", device.id);
            return true;
        } catch (InvalidFcmTokenException ex) {
            deviceService.disableInvalidToken(device.fcmToken);
            log.warn("[DEMO_RESET_FCM_INVALID] deviceId={}", device.id);
            return false;
        }
    }

    public void sendToUser(UUID userId, String title, String body, Map<String, String> data) {
        var activeDevices = devices.findByUserIdAndEnabledTrue(userId);
        if (activeDevices.isEmpty()) {
            log.debug("[FCM_SKIP] No active push device userId={}", userId);
            return;
        }

        RuntimeException transientFailure = null;
        int sent = 0;
        for (var device : activeDevices) {
            try {
                fcm.send(device.fcmToken, title, body, data);
                sent++;
            } catch (InvalidFcmTokenException ex) {
                deviceService.disableInvalidToken(device.fcmToken);
                log.info("[FCM_TOKEN_DISABLED] userId={} deviceId={} reason={}",
                        userId, device.id, ex.getMessage());
            } catch (RuntimeException ex) {
                transientFailure = ex;
                log.warn("[FCM_SEND_ERR] userId={} deviceId={} errorType={} message={}",
                        userId,
                        device.id,
                        ex.getClass().getSimpleName(),
                        safeMessage(ex));
            }
        }

        log.info("[FCM_DELIVERY] userId={} activeDevices={} sent={}", userId, activeDevices.size(), sent);
        if (transientFailure != null) {
            // Let the outbox retry transient failures. Already-successful devices can receive a
            // duplicate on retry, which is acceptable for the current simple push implementation.
            throw transientFailure;
        }
    }

    /** Dedicated FCM demo channel. Not stored in the user's transaction notification inbox. */
    public void sendDemoTransferOtpToUser(UUID userId, String otp, String transactionId, String purpose) {
        var activeDevices = devices.findByUserIdAndEnabledTrue(userId);
        if (activeDevices.isEmpty()) {
            throw new IllegalStateException("No registered FCM device for transfer OTP demo");
        }
        String title;
        String body;
        Map<String, String> data;
        if ("WITHDRAWAL".equals(purpose)) {
            title = "AnPay - OTP rút tiền (DEMO)";
            body = "Mã xác nhận giao dịch: " + otp + ". Hiệu lực 5 phút.";
            data = Map.of("type", "WITHDRAWAL_OTP_DEMO", "transactionId", transactionId);
        } else {
            title = "AnPay - OTP chuyển tiền (DEMO)";
            body = "Mã xác nhận giao dịch: " + otp + ". Hiệu lực 5 phút.";
            data = Map.of("type", "TRANSFER_OTP_DEMO", "transactionId", transactionId);
        }

        boolean delivered = false;
        RuntimeException lastFailure = null;
        for (var device : activeDevices) {
            try {
                fcm.send(device.fcmToken, title, body, data);
                delivered = true;
            } catch (InvalidFcmTokenException ex) {
                deviceService.disableInvalidToken(device.fcmToken);
            } catch (RuntimeException ex) {
                lastFailure = ex;
            }
        }
        if (!delivered) {
            throw new IllegalStateException("Unable to deliver transfer OTP to any FCM device", lastFailure);
        }
    }

    private String safeMessage(Exception ex) {
        String value = ex.getMessage();
        if (value == null) return "";
        value = value.replaceAll("[\\r\\n]+", " ");
        return value.length() <= 500 ? value : value.substring(0, 500);
    }
}
