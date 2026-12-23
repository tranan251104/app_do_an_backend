package vn.anpay.backend.auth.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.ObjectMapper;
import vn.anpay.backend.auth.dto.AuthResponse;
import vn.anpay.backend.auth.dto.EmailOtpSendRequest;
import vn.anpay.backend.auth.dto.EmailOtpVerifyRequest;
import vn.anpay.backend.common.exception.BusinessException;
import vn.anpay.backend.otp.entity.OtpChallenge;
import vn.anpay.backend.outbox.service.OtpDeliveryService;
import vn.anpay.backend.outbox.service.OutboxService;
import vn.anpay.backend.user.entity.User;
import vn.anpay.backend.user.repository.UserRepository;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class EmailOtpAuthServiceTest {
    @Mock EmailOtpChallengeService challenges;
    @Mock OtpDeliveryService delivery;
    @Mock OutboxService outbox;
    @Mock ObjectMapper mapper;
    @Mock UserRepository users;
    @Mock PasswordEncoder passwords;
    @Mock AuthService auth;

    private EmailOtpAuthService service;

    @BeforeEach
    void setUp() {
        service = new EmailOtpAuthService(challenges, delivery, outbox, mapper, users, passwords, auth);
    }

    @Test
    void sendsNormalizedEmailOtpThroughOutbox() throws Exception {
        OtpChallenge challenge = new OtpChallenge();
        challenge.id = UUID.randomUUID();
        var issued = new EmailOtpChallengeService.Issued(challenge, "482951");
        when(challenges.start("user@example.com")).thenReturn(issued);
        when(challenges.ttlSeconds()).thenReturn(300L);
        when(challenges.resendSeconds()).thenReturn(60L);
        when(mapper.writeValueAsString(any())).thenReturn("{\"purpose\":\"EMAIL_AUTH\"}");

        var response = service.send(new EmailOtpSendRequest("  User@Example.COM "));

        assertEquals(challenge.id, response.challengeId());
        assertEquals("user@example.com", response.email());
        assertEquals("use***@example.com", response.maskedEmail());
        assertEquals("EMAIL", response.delivery());
        assertEquals(300, response.expiresInSeconds());
        verify(delivery).stage(challenge.id, "482951");
        verify(outbox).add("OTP", challenge.id, "SEND_OTP_EMAIL", "{\"purpose\":\"EMAIL_AUTH\"}");
    }

    @Test
    void weakPasswordDoesNotConsumeRegistrationOtp() {
        var request = new EmailOtpVerifyRequest(UUID.randomUUID(), "user@example.com", "123456",
                "device", "Test", "abcdef12");
        assertEquals("WEAK_PASSWORD", assertThrows(BusinessException.class,
                () -> service.verify(request)).code());
        verifyNoInteractions(challenges, passwords, auth);
    }

    @Test
    void successfulOtpCanRegisterVerifiedEmailWithSubmittedNameAndPassword() {
        UUID challengeId = UUID.randomUUID();
        AuthResponse expected = new AuthResponse("access", "refresh", "Bearer", 900);
        when(passwords.encode("Password123!")).thenReturn("submitted-password-hash");
        when(users.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(auth.issueSession(any(UUID.class), eq("device-1"))).thenReturn(expected);

        AuthResponse actual = service.verify(new EmailOtpVerifyRequest(
                challengeId,
                "User@Example.COM",
                "482951",
                "device-1",
                "  Nguyen Van A  ",
                "Password123!"
        ));

        assertSame(expected, actual);
        verify(challenges).verify(challengeId, "user@example.com", "482951");
        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(users).save(userCaptor.capture());
        User created = userCaptor.getValue();
        assertEquals("user@example.com", created.email);
        assertEquals("Nguyen Van A", created.fullName);
        assertEquals("submitted-password-hash", created.passwordHash);
        assertTrue(created.emailVerified);
    }

    @Test
    void missingRegistrationDetailsDoesNotConsumeOtp() {
        UUID challengeId = UUID.randomUUID();
        BusinessException exception = assertThrows(BusinessException.class, () -> service.verify(
                new EmailOtpVerifyRequest(challengeId, "user@example.com", "482951", null, null, null)
        ));

        assertEquals("REGISTRATION_DETAILS_REQUIRED", exception.code());
        verify(challenges, never()).verify(any(), anyString(), anyString());
        verify(users, never()).save(any());
        verifyNoInteractions(passwords, auth);
    }

    @Test
    void existingAccountIsRejectedBeforeSendingOtp() {
        when(users.existsByEmailIgnoreCase("user@example.com")).thenReturn(true);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.send(new EmailOtpSendRequest("User@Example.COM")));

        assertEquals("ACCOUNT_EXISTS", exception.code());
        assertEquals(409, exception.status().value());
        assertEquals("Email đã được đăng ký trước đó. Vui lòng sử dụng email khác", exception.getMessage());
        verifyNoInteractions(challenges, delivery, outbox, mapper, passwords, auth);
    }

    @Test
    void accountCreatedBeforeVerificationIsRejectedWithoutConsumingOtp() {
        UUID challengeId = UUID.randomUUID();
        when(users.existsByEmailIgnoreCase("user@example.com")).thenReturn(true);

        BusinessException exception = assertThrows(BusinessException.class, () -> service.verify(new EmailOtpVerifyRequest(
                challengeId, "user@example.com", "482951", "device-1", null, null
        )));

        assertEquals("ACCOUNT_EXISTS", exception.code());
        assertEquals("Email đã được đăng ký trước đó. Vui lòng sử dụng email khác", exception.getMessage());
        verify(challenges, never()).verify(any(), anyString(), anyString());
        verify(users, never()).save(any());
        verifyNoInteractions(passwords, auth);
    }
}
