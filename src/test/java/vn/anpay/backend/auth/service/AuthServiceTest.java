package vn.anpay.backend.auth.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.ObjectMapper;
import vn.anpay.backend.auth.dto.LoginRequest;
import vn.anpay.backend.auth.dto.RegisterRequest;
import vn.anpay.backend.auth.dto.RefreshRequest;
import vn.anpay.backend.auth.entity.RefreshToken;
import vn.anpay.backend.auth.firebase.FirebasePhoneIdentity;
import vn.anpay.backend.auth.firebase.FirebasePhoneTokenVerifier;
import vn.anpay.backend.auth.repository.RefreshTokenRepository;
import vn.anpay.backend.common.exception.BusinessException;
import vn.anpay.backend.common.security.CurrentUser;
import vn.anpay.backend.common.security.JwtService;
import vn.anpay.backend.otp.repository.OtpRepository;
import vn.anpay.backend.otp.service.OtpService;
import vn.anpay.backend.outbox.service.OtpDeliveryService;
import vn.anpay.backend.outbox.service.OutboxService;
import vn.anpay.backend.user.entity.User;
import vn.anpay.backend.user.repository.UserRepository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {
    @Mock UserRepository users;
    @Mock RefreshTokenRepository refreshTokens;
    @Mock PasswordEncoder passwords;
    @Mock JwtService jwt;
    @Mock OtpService otp;
    @Mock OtpRepository otpRepo;
    @Mock OtpDeliveryService otpDelivery;
    @Mock OutboxService outbox;
    @Mock ObjectMapper mapper;
    @Mock StringRedisTemplate redis;
    @Mock FirebasePhoneTokenVerifier firebaseTokens;

    private AuthService service;

    @BeforeEach
    void setUp() {
        service = new AuthService(
                users,
                refreshTokens,
                passwords,
                jwt,
                30,
                otp,
                otpRepo,
                otpDelivery,
                outbox,
                mapper,
                redis,
                new PhoneNumberNormalizer(),
                firebaseTokens
        );
        lenient().when(passwords.encode(anyString())).thenReturn("password-hash");
        lenient().when(users.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(jwt.issueAccess(any(UUID.class), any(UUID.class))).thenReturn("access-token");
    }

    @Test
    void registersPhoneFromVerifiedFirebaseIdentity() {
        Instant authenticatedAt = Instant.now();
        when(firebaseTokens.verify("firebase-token")).thenReturn(
                new FirebasePhoneIdentity("firebase-phone-uid", "+84912345678", authenticatedAt)
        );

        service.register(new RegisterRequest(
                "Nguyen Van A",
                null,
                "0912345678",
                "Password123!",
                "firebase-token"
        ));

        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(users).save(userCaptor.capture());
        User user = userCaptor.getValue();
        assertEquals("+84912345678", user.phone);
        assertEquals("+84912345678", user.phoneNormalized);
        assertEquals("firebase-phone-uid", user.firebasePhoneUid);
        assertTrue(user.phoneVerified);
        assertNotNull(user.phoneVerifiedAt);
    }

    @Test
    void rejectsPhoneRegistrationWithoutFirebaseToken() {
        BusinessException exception = assertThrows(BusinessException.class, () -> service.register(
                new RegisterRequest("Nguyen Van A", null, "0912345678", "Password123!", null)
        ));

        assertEquals("PHONE_VERIFICATION_REQUIRED", exception.code());
        verifyNoInteractions(firebaseTokens);
        verify(users, never()).save(any());
    }

    @Test
    void rejectsPhoneThatDoesNotMatchFirebaseIdentity() {
        when(firebaseTokens.verify("firebase-token")).thenReturn(
                new FirebasePhoneIdentity("firebase-phone-uid", "+84912345678", Instant.now())
        );

        BusinessException exception = assertThrows(BusinessException.class, () -> service.register(
                new RegisterRequest("Nguyen Van A", null, "0987654321", "Password123!", "firebase-token")
        ));

        assertEquals("PHONE_TOKEN_MISMATCH", exception.code());
        verify(users, never()).save(any());
    }

    @Test
    void keepsEmailOnlyRegistrationAvailableWithoutFirebaseToken() {
        service.register(new RegisterRequest(
                "Nguyen Van A",
                "USER@EXAMPLE.COM",
                null,
                "Password123!",
                null
        ));

        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(users).save(userCaptor.capture());
        User user = userCaptor.getValue();
        assertEquals("user@example.com", user.email);
        assertNull(user.phone);
        assertFalse(user.phoneVerified);
        verifyNoInteractions(firebaseTokens);
    }

    @Test
    void rejectsDuplicateEmailWithEmailSpecificMessage() {
        when(users.existsByEmailIgnoreCase("user@example.com")).thenReturn(true);

        BusinessException exception = assertThrows(BusinessException.class, () -> service.register(
                new RegisterRequest("Nguyen Van A", "USER@EXAMPLE.COM", null, "Password123!", null)
        ));

        assertEquals("ACCOUNT_EXISTS", exception.code());
        assertEquals(409, exception.status().value());
        assertEquals("Email đã được đăng ký trước đó. Vui lòng sử dụng email khác", exception.getMessage());
        verify(users, never()).save(any());
    }

    @Test
    void rejectsDuplicatePhoneWithPhoneSpecificMessage() {
        when(firebaseTokens.verify("firebase-token")).thenReturn(
                new FirebasePhoneIdentity("firebase-phone-uid", "+84912345678", Instant.now())
        );
        when(users.existsByPhoneNormalized("+84912345678")).thenReturn(true);

        BusinessException exception = assertThrows(BusinessException.class, () -> service.register(
                new RegisterRequest("Nguyen Van A", null, "0912345678", "Password123!", "firebase-token")
        ));

        assertEquals("ACCOUNT_EXISTS", exception.code());
        assertEquals(409, exception.status().value());
        assertEquals(
                "Số điện thoại đã được đăng ký trước đó. Vui lòng sử dụng số điện thoại khác",
                exception.getMessage()
        );
        verify(users, never()).save(any());
    }

    @Test
    void logsInWithVietnamesePhoneAndPassword() {
        UUID userId = UUID.randomUUID();
        User user = new User(userId, null, "+84912345678", "password-hash", "Phone User");
        when(users.findByPhoneNormalized("+84912345678")).thenReturn(Optional.of(user));
        when(users.lockById(userId)).thenReturn(Optional.of(user));
        when(passwords.matches("Password123!", "password-hash")).thenReturn(true);

        var response = service.login(new LoginRequest("0912 345 678", "Password123!", "device-1"));

        assertEquals("access-token", response.accessToken());
        assertEquals("Bearer", response.tokenType());
        assertNotNull(response.refreshToken());
        verify(users).findByPhoneNormalized("+84912345678");
        verify(passwords).matches("Password123!", "password-hash");
        verify(refreshTokens).save(argThat(token ->
                token.userId.equals(userId) && "device-1".equals(token.deviceId)
                        && token.familyId.equals(user.activeSessionId)
        ));
        verify(jwt).issueAccess(userId, user.activeSessionId);
        verify(users).startSessionDeadline(userId, user.activeSessionId, 5);
        verify(refreshTokens).revokeUserTokens(eq(userId), any(Instant.class));
    }

    @Test
    void signingInAgainReplacesTheSessionAndRejectsThePriorRefreshToken() {
        UUID userId = UUID.randomUUID();
        User user = new User(userId, "user@example.test", null, "password-hash", "Test");
        when(users.lockById(userId)).thenReturn(Optional.of(user));
        service.issueSession(userId, "phone-a");
        UUID firstSession = user.activeSessionId;
        service.issueSession(userId, "phone-b");
        assertNotEquals(firstSession, user.activeSessionId);

        RefreshToken previous = new RefreshToken(
                userId, firstSession, "stored-hash", Instant.now().plusSeconds(600), "phone-a");
        when(refreshTokens.findUserIdByTokenHash(anyString())).thenReturn(Optional.of(userId));
        when(refreshTokens.findByTokenHash(anyString())).thenReturn(Optional.of(previous));
        var error = assertThrows(BusinessException.class,
                () -> service.refresh(new RefreshRequest("old-refresh", "phone-a")));
        assertEquals("SESSION_REPLACED", error.code());
        verify(refreshTokens, times(2)).save(any(RefreshToken.class));
    }

    @Test
    void rejectsIncorrectPasswordForPhoneLogin() {
        User user = new User(UUID.randomUUID(), null, "+84912345678", "password-hash", "Phone User");
        when(users.findByPhoneNormalized("+84912345678")).thenReturn(Optional.of(user));
        when(passwords.matches("WrongPassword", "password-hash")).thenReturn(false);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.login(new LoginRequest("+84912345678", "WrongPassword", null)));

        assertEquals("INVALID_CREDENTIALS", exception.code());
        verify(refreshTokens, never()).save(any());
    }

    @Test
    void refreshRejectsAnIdleSessionEvenWhenTheRefreshTokenIsUnexpired() {
        var user = new User(UUID.randomUUID(), "user@example.test", null, "hash", "Test");
        user.activeSessionId = UUID.randomUUID();
        var token = new RefreshToken(
                user.id, user.activeSessionId, "stored-hash", Instant.now().plusSeconds(600), "phone");
        when(refreshTokens.findUserIdByTokenHash(anyString())).thenReturn(Optional.of(user.id));
        when(users.lockById(user.id)).thenReturn(Optional.of(user));
        when(refreshTokens.findByTokenHash(anyString())).thenReturn(Optional.of(token));
        when(users.isSessionActive(user.id, user.activeSessionId)).thenReturn(false);

        var error = assertThrows(BusinessException.class,
                () -> service.refresh(new RefreshRequest("refresh-token", "phone")));

        assertEquals("SESSION_IDLE_TIMEOUT", error.code());
        assertEquals(401, error.status().value());
        assertNull(token.revokedAt);
        verify(refreshTokens, never()).save(any());
    }

    @Test
    void logoutRevokesTheAuthenticatedFamilyEvenAfterRefreshRotation() {
        var user = new User(UUID.randomUUID(), "user@example.test", null, "hash", "Test");
        UUID sessionId = UUID.randomUUID();
        user.activeSessionId = sessionId;
        when(users.lockById(user.id)).thenReturn(Optional.of(user));

        service.logout(new CurrentUser(user.id, sessionId), "previous-refresh-token");

        assertNull(user.activeSessionId);
        verify(users).removeSessionDeadline(user.id, sessionId);
        verify(refreshTokens).revokeFamily(eq(sessionId), any(Instant.class));
        verify(refreshTokens, never()).findByTokenHash(anyString());
    }

    @Test
    void delayedLogoutCannotEndTheNewLogin() {
        var user = new User(UUID.randomUUID(), "user@example.test", null, "hash", "Test");
        UUID newSession = UUID.randomUUID();
        user.activeSessionId = newSession;
        when(users.lockById(user.id)).thenReturn(Optional.of(user));

        service.logout(new CurrentUser(user.id, UUID.randomUUID()), "previous-refresh-token");

        assertEquals(newSession, user.activeSessionId);
        verify(users, never()).removeSessionDeadline(any(), any());
        verifyNoInteractions(refreshTokens);
    }

    @Test
    void logoutWithAValidRefreshTokenWorksWithoutAnAccessToken() {
        var user = new User(UUID.randomUUID(), "user@example.test", null, "hash", "Test");
        UUID sessionId = UUID.randomUUID();
        user.activeSessionId = sessionId;
        var token = new RefreshToken(
                user.id, sessionId, "stored-hash", Instant.now().plusSeconds(600), "phone");
        when(refreshTokens.findUserIdByTokenHash(anyString())).thenReturn(Optional.of(user.id));
        when(users.lockById(user.id)).thenReturn(Optional.of(user));
        when(refreshTokens.findByTokenHash(anyString())).thenReturn(Optional.of(token));

        service.logout(null, "refresh-token");

        assertNull(user.activeSessionId);
        verify(users).removeSessionDeadline(user.id, sessionId);
        verify(refreshTokens).revokeFamily(eq(sessionId), any(Instant.class));
    }
}
