package vn.anpay.backend.auth.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import vn.anpay.backend.auth.dto.AuthResponse;
import vn.anpay.backend.auth.dto.PhoneOtpSendRequest;
import vn.anpay.backend.auth.dto.PhoneOtpVerifyRequest;
import vn.anpay.backend.common.exception.BusinessException;
import vn.anpay.backend.otp.entity.OtpChallenge;
import vn.anpay.backend.user.entity.User;
import vn.anpay.backend.user.repository.UserRepository;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DemoPhoneOtpAuthServiceTest {
    @Mock DemoPhoneOtpChallengeService challenges;
    @Mock PhoneOtpDeliveryService delivery;
    @Mock UserRepository users;
    @Mock PasswordEncoder passwords;
    @Mock AuthService auth;

    private DemoPhoneOtpAuthService service;

    @BeforeEach
    void setUp() {
        service = new DemoPhoneOtpAuthService(
                new PhoneNumberNormalizer(),
                challenges,
                delivery,
                users,
                passwords,
                auth,
                true,
                true
        );
    }

    @Test
    void returnsOtpOnlyWhenResponseDeliveryIsConfigured() {
        OtpChallenge challenge = challenge();
        when(challenges.start("+84912345678"))
                .thenReturn(new DemoPhoneOtpChallengeService.Issued(challenge, "482951"));
        when(challenges.ttlSeconds()).thenReturn(180L);
        when(challenges.resendSeconds()).thenReturn(60L);
        when(delivery.deliver("+84912345678", null, "482951"))
                .thenReturn(new PhoneOtpDeliveryService.DeliveryReceipt("RESPONSE", "482951"));

        var response = service.send(new PhoneOtpSendRequest("0912 345 678", null));

        assertEquals(challenge.id, response.challengeId());
        assertEquals("+84912345678", response.phoneNumber());
        assertEquals("RESPONSE", response.delivery());
        assertEquals("482951", response.demoOtp());
        assertEquals(180, response.expiresInSeconds());
    }

    @Test
    void weakPasswordDoesNotConsumeRegistrationOtp() {
        var request = new PhoneOtpVerifyRequest(UUID.randomUUID(), "0912345678", "123456",
                "device", "Test", "abcdef12");
        assertEquals("WEAK_PASSWORD", assertThrows(BusinessException.class,
                () -> service.verify(request)).code());
        verifyNoInteractions(challenges, passwords, auth);
    }

    @Test
    void successfulOtpCanAutoRegisterWithTheSubmittedNameAndPassword() {
        UUID challengeId = UUID.randomUUID();
        var registration = challenge();
        registration.id = challengeId;
        when(challenges.verify(challengeId, "+84912345678", "482951")).thenReturn(registration);
        AuthResponse expected = new AuthResponse("access", "refresh", "Bearer", 900);
        when(passwords.encode("Password123!")).thenReturn("submitted-password-hash");
        when(users.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(auth.issueSession(any(UUID.class), eq("device-1"))).thenReturn(expected);

        AuthResponse actual = service.verify(
                new PhoneOtpVerifyRequest(
                        challengeId,
                        "0912345678",
                        "482951",
                        "device-1",
                        "  Nguyen Van A  ",
                        "Password123!"
                )
        );

        assertSame(expected, actual);
        verify(challenges).verify(challengeId, "+84912345678", "482951");
        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(users).save(userCaptor.capture());
        User created = userCaptor.getValue();
        assertEquals(created.id, registration.userId);
        assertEquals("+84912345678", created.phoneNormalized);
        assertEquals("Nguyen Van A", created.fullName);
        assertEquals("submitted-password-hash", created.passwordHash);
        assertFalse(created.phoneVerified);
        assertNull(created.phoneVerifiedAt);
        verify(passwords).encode("Password123!");
    }

    @Test
    void missingRegistrationDetailsDoesNotConsumeTheOtp() {
        UUID challengeId = UUID.randomUUID();
        BusinessException exception = assertThrows(BusinessException.class, () -> service.verify(
                new PhoneOtpVerifyRequest(challengeId, "0912345678", "482951", null, null, null)
        ));

        assertEquals("REGISTRATION_DETAILS_REQUIRED", exception.code());
        verify(challenges, never()).verify(any(), anyString(), anyString());
        verify(users, never()).save(any());
        verifyNoInteractions(passwords, auth);
    }

    @Test
    void existingAccountIsRejectedBeforeSendingOtp() {
        when(users.existsByPhoneNormalized("+84912345678")).thenReturn(true);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.send(new PhoneOtpSendRequest("0912345678", null)));

        assertEquals("ACCOUNT_EXISTS", exception.code());
        assertEquals(409, exception.status().value());
        assertEquals(
                "Số điện thoại đã được đăng ký trước đó. Vui lòng sử dụng số điện thoại khác",
                exception.getMessage()
        );
        verifyNoInteractions(challenges, delivery, passwords, auth);
    }

    @Test
    void accountCreatedBeforeVerificationIsRejectedWithoutConsumingOtp() {
        UUID challengeId = UUID.randomUUID();
        when(users.existsByPhoneNormalized("+84912345678")).thenReturn(true);

        BusinessException exception = assertThrows(BusinessException.class, () -> service.verify(
                new PhoneOtpVerifyRequest(challengeId, "0912345678", "482951", "device-1", null, null)
        ));

        assertEquals("ACCOUNT_EXISTS", exception.code());
        assertEquals(
                "Số điện thoại đã được đăng ký trước đó. Vui lòng sử dụng số điện thoại khác",
                exception.getMessage()
        );
        verify(challenges, never()).verify(any(), anyString(), anyString());
        verify(users, never()).save(any());
        verifyNoInteractions(passwords, auth);
    }

    @Test
    void disabledFeatureCannotIssueOtp() {
        service = new DemoPhoneOtpAuthService(
                new PhoneNumberNormalizer(), challenges, delivery, users, passwords, auth, false, true
        );

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.send(new PhoneOtpSendRequest("0912345678", null)));

        assertEquals("DEMO_PHONE_OTP_DISABLED", exception.code());
        verifyNoInteractions(challenges, delivery, users, auth);
    }

    private OtpChallenge challenge() {
        OtpChallenge challenge = new OtpChallenge();
        challenge.id = UUID.randomUUID();
        challenge.phoneNormalized = "+84912345678";
        challenge.purpose = DemoPhoneOtpChallengeService.PURPOSE;
        challenge.expiresAt = Instant.now().plusSeconds(180);
        challenge.resendAvailableAt = Instant.now().plusSeconds(60);
        return challenge;
    }
}
