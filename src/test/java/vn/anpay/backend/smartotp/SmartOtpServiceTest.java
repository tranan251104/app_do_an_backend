package vn.anpay.backend.smartotp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;
import vn.anpay.backend.common.exception.BusinessException;
import vn.anpay.backend.ledger.repository.LedgerTransactionRepository;
import vn.anpay.backend.otp.entity.OtpChallenge;
import vn.anpay.backend.otp.repository.OtpRepository;
import vn.anpay.backend.otp.service.OtpAttemptException;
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
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SmartOtpServiceTest {
    private final SmartOtpDeviceRepository devices = mock(SmartOtpDeviceRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final OtpService otp = mock(OtpService.class);
    private final OtpRepository otpRepo = mock(OtpRepository.class);
    private final OtpDeliveryService delivery = mock(OtpDeliveryService.class);
    private final OutboxService outbox = mock(OutboxService.class);
    private final SmartOtpService service = new SmartOtpService(
            devices, mock(SmartOtpChallengeRepository.class), mock(LedgerTransactionRepository.class),
            mock(WalletRepository.class), users, otp, otpRepo, delivery, outbox,
            false, new ObjectMapper());

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void phoneOnlyAccountReplacesPendingFcmEnrollmentWithSignedChallenge(boolean replacing) throws Exception {
        var user = user(null);
        var old = replacing ? activeDevice(user) : null;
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
                .thenAnswer(invocation -> "ACTIVE".equals(device.status) ? Optional.of(device) : Optional.ofNullable(old));

        assertThatThrownBy(() -> service.confirmSignedEnrollment(user.id, device.id, signature, "wrong"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.code()).isEqualTo("SMART_OTP_INVALID"));
        assertThat(device.status).isEqualTo("PENDING");
        if (replacing) assertStillActive(old);

        var status = service.confirmSignedEnrollment(user.id, enrollment.deviceId(), signature,
                SmartOtpService.codeFromSignature(signature));
        assertThat(status.active()).isTrue();
        assertThat(status.deviceId()).isEqualTo(enrollment.deviceId());
        if (replacing) assertReplaced(old, device);
        verifyNoInteractions(otp, delivery, outbox);
    }

    @Test
    void emailReplacesActiveDeviceOnlyAfterValidCode() {
        var user = user("anpay@example.test");
        var old = activeDevice(user);
        var challenge = new OtpChallenge();
        challenge.id = UUID.randomUUID();
        when(otp.issue(any(), any(), any())).thenReturn(new OtpService.Issued(challenge, "123456"));
        when(otpRepo.lockById(challenge.id)).thenReturn(Optional.of(challenge));
        var enrollment = service.startEnrollment(user.id, Base64.getEncoder().encodeToString(new byte[32]));
        var saved = ArgumentCaptor.forClass(SmartOtpDevice.class);
        verify(devices).save(saved.capture());
        var device = saved.getValue();
        assertThat(device.id).isEqualTo(enrollment.deviceId());
        assertStillActive(old);
        when(devices.findByIdAndUserId(device.id, user.id)).thenReturn(Optional.of(device));
        when(devices.findFirstByUserIdAndStatusOrderByActivatedAtDesc(user.id, "ACTIVE"))
                .thenAnswer(invocation -> Optional.of("ACTIVE".equals(device.status) ? device : old));
        doThrow(new OtpAttemptException("OTP_INVALID", "Invalid code")).when(otp)
                .verifyLocked(challenge, "SMART_OTP_ACTIVATE", device.id, "000000");
        assertThatThrownBy(() -> service.confirmEnrollment(user.id, device.id, "000000"))
                .isInstanceOf(OtpAttemptException.class);
        assertStillActive(old);
        assertThat(device.status).isEqualTo("PENDING");

        var status = service.confirmEnrollment(user.id, device.id, "123456");
        verify(otp).verifyLocked(challenge, "SMART_OTP_ACTIVATE", device.id, "123456");
        assertThat(status.deviceId()).isEqualTo(device.id);
        assertReplaced(old, device);
    }

    @Test
    void cancellingPendingDeviceKeepsOldDeviceAndRejectsLateConfirmation() {
        var user = user("anpay@example.test");
        var old = activeDevice(user);
        var pending = new SmartOtpDevice();
        pending.id = UUID.randomUUID();
        pending.status = "PENDING";
        pending.enrollmentOtpId = UUID.randomUUID();
        pending.enrollmentExpiresAt = Instant.now().plusSeconds(300);
        when(devices.findByIdAndUserId(pending.id, user.id)).thenReturn(Optional.of(pending));
        service.revoke(user.id, pending.id);
        assertThat(pending.status).isEqualTo("REVOKED");
        assertThatThrownBy(() -> service.confirmEnrollment(user.id, pending.id, "123456"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.code()).isEqualTo("SMART_OTP_ENROLL_EXPIRED"));
        verifyNoInteractions(otpRepo, otp);
        assertStillActive(old);
    }

    private SmartOtpDevice activeDevice(User user) {
        var old = new SmartOtpDevice();
        old.id = UUID.randomUUID();
        old.userId = user.id;
        old.status = "ACTIVE";
        when(devices.findFirstByUserIdAndStatusOrderByActivatedAtDesc(user.id, "ACTIVE"))
                .thenReturn(Optional.of(old));
        return old;
    }

    private void assertStillActive(SmartOtpDevice old) {
        assertThat(old.status).isEqualTo("ACTIVE");
        assertThat(old.revokedAt).isNull();
    }

    private void assertReplaced(SmartOtpDevice old, SmartOtpDevice device) {
        assertThat(old.status).isEqualTo("REVOKED");
        assertThat(device.status).isEqualTo("ACTIVE");
        assertThat(old.revokedAt).isNotNull().isEqualTo(device.activatedAt);
        var order = inOrder(devices);
        order.verify(devices).saveAndFlush(old);
        order.verify(devices).save(device);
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
