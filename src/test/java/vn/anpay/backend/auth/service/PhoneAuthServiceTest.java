package vn.anpay.backend.auth.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import vn.anpay.backend.auth.dto.AuthResponse;
import vn.anpay.backend.auth.dto.PhoneLoginRequest;
import vn.anpay.backend.auth.firebase.FirebasePhoneIdentity;
import vn.anpay.backend.auth.firebase.FirebasePhoneTokenVerifier;
import vn.anpay.backend.common.exception.BusinessException;
import vn.anpay.backend.user.entity.User;
import vn.anpay.backend.user.repository.UserRepository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PhoneAuthServiceTest {
    @Mock UserRepository users;
    @Mock FirebasePhoneTokenVerifier firebaseTokens;
    @Mock AuthService auth;

    private PhoneAuthService service;

    @BeforeEach
    void setUp() {
        service = new PhoneAuthService(
                users,
                firebaseTokens,
                new PhoneNumberNormalizer(),
                auth
        );
    }

    @Test
    void rejectsMismatchedFirebaseUidWithoutChangingTheAccount() {
        User user = user(UUID.randomUUID());
        user.phoneVerified = true;
        user.firebasePhoneUid = "other-uid";
        when(firebaseTokens.verify("firebase-token")).thenReturn(identity());
        when(users.findByPhoneNormalized("+84912345678")).thenReturn(Optional.of(user));

        var error = assertThrows(BusinessException.class,
                () -> service.login(new PhoneLoginRequest("firebase-token", null)));

        assertEquals("INVALID_PHONE_CREDENTIALS", error.code());
        assertEquals("other-uid", user.firebasePhoneUid);
        verifyNoInteractions(auth);
    }

    @Test
    void phoneLoginReturnsAnpayTokensForTheSameVerifiedUser() {
        User user = user(UUID.randomUUID());
        user.phone = "+84912345678";
        user.phoneNormalized = "+84912345678";
        user.phoneVerified = true;
        user.firebasePhoneUid = "firebase-phone-uid";
        AuthResponse expected = new AuthResponse("access", "refresh", "Bearer", 900);
        when(firebaseTokens.verify("firebase-token")).thenReturn(identity());
        when(users.findByPhoneNormalized("+84912345678")).thenReturn(Optional.of(user));
        when(auth.issueSession(user.id, "device-1")).thenReturn(expected);

        AuthResponse actual = service.login(new PhoneLoginRequest("firebase-token", "device-1"));

        assertSame(expected, actual);
        verify(auth).issueSession(user.id, "device-1");
    }

    @Test
    void phoneLoginRejectsUnverifiedAccountWithoutRevealingWhetherItExists() {
        User user = user(UUID.randomUUID());
        user.phoneNormalized = "+84912345678";
        when(firebaseTokens.verify("firebase-token")).thenReturn(identity());
        when(users.findByPhoneNormalized("+84912345678")).thenReturn(Optional.of(user));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.login(new PhoneLoginRequest("firebase-token", null)));

        assertEquals("INVALID_PHONE_CREDENTIALS", exception.code());
        verify(auth, never()).issueSession(any(), any());
    }

    private User user(UUID id) {
        return new User(id, null, "+84912345678", "password-hash", "Test User");
    }

    private FirebasePhoneIdentity identity() {
        return new FirebasePhoneIdentity("firebase-phone-uid", "+84912345678", Instant.now());
    }
}
