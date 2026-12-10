package vn.anpay.backend.smartotp;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;
import vn.anpay.backend.common.exception.BusinessException;
import vn.anpay.backend.ledger.repository.LedgerTransactionRepository;
import vn.anpay.backend.otp.repository.OtpRepository;
import vn.anpay.backend.otp.service.OtpService;
import vn.anpay.backend.outbox.service.OtpDeliveryService;
import vn.anpay.backend.outbox.service.OutboxService;
import vn.anpay.backend.user.entity.User;
import vn.anpay.backend.user.repository.UserRepository;
import vn.anpay.backend.wallet.repository.WalletRepository;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SmartOtpServiceTest {
    private final SmartOtpDeviceRepository devices = mock(SmartOtpDeviceRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final OtpService otp = mock(OtpService.class);
    private final OtpDeliveryService delivery = mock(OtpDeliveryService.class);
    private final OutboxService outbox = mock(OutboxService.class);
    private final SmartOtpService service = new SmartOtpService(
            devices, mock(SmartOtpChallengeRepository.class), mock(LedgerTransactionRepository.class),
            mock(WalletRepository.class), users, otp, mock(OtpRepository.class), delivery, outbox,
            false, new ObjectMapper());

    @Test
    void phoneOnlyAccountReplacesPendingFcmEnrollmentWithSignedChallenge() throws Exception {
        var user = user(null);
        var keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] encodedKey = keyPair.getPublic().getEncoded();
        String publicKey = Base64.getEncoder().encodeToString(
                Arrays.copyOfRange(encodedKey, encodedKey.length - 32, encodedKey.length));

        var legacy = new SmartOtpDevice();
        legacy.publicKey = publicKey;
        legacy.status = "PENDING";
        legacy.enrollmentOtpId = UUID.randomUUID();
        legacy.enrollmentExpiresAt = Instant.now().plusSeconds(300);
        when(devices.findByUserIdAndStatus(user.id, "PENDING")).thenReturn(List.of(legacy));
        when(devices.save(any(SmartOtpDevice.class))).thenAnswer(invocation -> invocation.getArgument(0));

        assertThat(service.status(user.id).enrollmentChannel()).isEqualTo("SIGNED_DEVICE_DEMO");
        var enrollment = service.startSignedEnrollment(user.id, publicKey);
        assertThat(legacy.status).isEqualTo("REVOKED");
        var savedDevice = ArgumentCaptor.forClass(SmartOtpDevice.class);
        verify(devices).save(savedDevice.capture());
        var device = savedDevice.getValue();
        assertThat(device.enrollmentOtpId).isNull();

        var signer = Signature.getInstance("Ed25519");
        signer.initSign(keyPair.getPrivate());
        signer.update(enrollment.message().getBytes(StandardCharsets.UTF_8));
        String signature = Base64.getEncoder().encodeToString(signer.sign());
        when(devices.findByIdAndUserId(enrollment.deviceId(), user.id)).thenReturn(Optional.of(device));
        when(devices.findFirstByUserIdAndStatusOrderByActivatedAtDesc(user.id, "ACTIVE"))
                .thenAnswer(invocation -> "ACTIVE".equals(device.status) ? Optional.of(device) : Optional.empty());

        var status = service.confirmSignedEnrollment(user.id, enrollment.deviceId(), signature,
                SmartOtpService.codeFromSignature(signature));
        assertThat(status.active()).isTrue();
        assertThat(status.deviceId()).isEqualTo(enrollment.deviceId());
        verifyNoInteractions(otp, delivery, outbox);
    }

    @Test
    void phoneOnlyAccountCannotStartLegacyOtpDelivery() {
        var user = user(null);
        assertThatThrownBy(() -> service.startEnrollment(user.id, Base64.getEncoder().encodeToString(new byte[32])))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.code()).isEqualTo("SMART_OTP_ENROLL_MODE_INVALID"));
        verifyNoInteractions(otp, delivery, outbox);
    }

    @Test
    void accountWithEmailKeepsEmailEnrollmentWhenDemoFlagIsOff() {
        var user = user("anpay@example.test");
        assertThat(service.status(user.id).enrollmentChannel()).isEqualTo("EMAIL");
        assertThatThrownBy(() -> service.startSignedEnrollment(user.id, Base64.getEncoder().encodeToString(new byte[32])))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.code()).isEqualTo("SMART_OTP_ENROLL_MODE_DISABLED"));
    }

    private User user(String email) {
        var user = new User(UUID.randomUUID(), email, "+84900000000", "test-hash", "AnPay Test");
        when(users.findById(user.id)).thenReturn(Optional.of(user));
        when(users.lockById(user.id)).thenReturn(Optional.of(user));
        return user;
    }
}
