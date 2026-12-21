package vn.anpay.backend.auth.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;
import vn.anpay.backend.auth.controller.AuthController;
import vn.anpay.backend.auth.dto.FirebaseRecoveryRequest;
import vn.anpay.backend.auth.dto.ForgotPasswordRequest;
import vn.anpay.backend.auth.dto.ForgotPasswordResetRequest;
import vn.anpay.backend.auth.dto.ForgotPasswordVerifyRequest;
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
import vn.anpay.backend.notification.entity.PushDevice;
import vn.anpay.backend.notification.repository.PushDeviceRepository;
import vn.anpay.backend.notification.service.FcmPushService;
import vn.anpay.backend.notification.service.InvalidFcmTokenException;
import vn.anpay.backend.notification.service.PushDeliveryService;
import vn.anpay.backend.notification.service.PushDeviceService;
import vn.anpay.backend.otp.entity.OtpChallenge;
import vn.anpay.backend.otp.repository.OtpRepository;
import vn.anpay.backend.otp.service.OtpService;
import vn.anpay.backend.outbox.service.OtpDeliveryService;
import vn.anpay.backend.outbox.service.OutboxService;
import vn.anpay.backend.user.entity.User;
import vn.anpay.backend.user.repository.UserRepository;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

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
    @Mock ValueOperations<String, String> resetTokens;
    @Mock FirebasePhoneTokenVerifier firebaseTokens;
    @Mock PushDeviceRepository pushDevices;
    @Mock PushDeviceService pushDeviceService;
    @Mock FcmPushService fcm;

    private AuthService service;

    private User verifiedPhoneAccount() {
        var user = new User(UUID.randomUUID(), null, "+84912345678", "old-hash", "Test");
        user.phoneVerified = true;
        user.phoneVerifiedAt = Instant.now().minusSeconds(600);
        user.firebasePhoneUid = "firebase-uid";
        return user;
    }

    @ParameterizedTest
    @ValueSource(strings = {"success", "changedUid", "changedPassword", "locked"})
    void firebaseRecoveryConsumesProofOnceAndRechecksAccount(String scenario) {
        var user = verifiedPhoneAccount();
        user.activeSessionId = UUID.randomUUID();
        var request = new FirebaseRecoveryRequest("0912345678", "id-token");
        when(firebaseTokens.verify("id-token")).thenReturn(
                new FirebasePhoneIdentity(user.firebasePhoneUid, user.phone, Instant.now()));
        when(users.findByPhoneNormalized(user.phone)).thenReturn(Optional.of(user));
        when(redis.opsForValue()).thenReturn(resetTokens);
        when(resetTokens.setIfAbsent(startsWith("pwdreset-proof:"), eq("1"), eq(Duration.ofMinutes(10))))
                .thenReturn(true, false);
        String token = service.verifyFirebaseRecovery(request);
        var key = ArgumentCaptor.forClass(String.class);
        var subject = ArgumentCaptor.forClass(String.class);
        verify(resetTokens).set(key.capture(), subject.capture(), eq(Duration.ofMinutes(10)));
        assertFalse(subject.getValue().contains(user.phone));
        assertFalse(key.getValue().contains(token));
        assertThrows(BusinessException.class, () -> service.verifyFirebaseRecovery(request));
        when(resetTokens.getAndDelete(key.getValue())).thenReturn(subject.getValue()).thenReturn(null);
        when(users.lockById(user.id)).thenReturn(Optional.of(user));
        var reset = new ForgotPasswordResetRequest(token, "NewPassword123!");
        switch (scenario) {
            case "changedUid" -> user.firebasePhoneUid = "different";
            case "changedPassword" -> user.passwordHash = "newer-hash";
            case "locked" -> user.status = "LOCKED";
        }
        if (scenario.equals("success")) {
            service.forgotReset(reset);
            assertEquals("password-hash", user.passwordHash);
            assertNull(user.activeSessionId);
            verify(refreshTokens).revokeUserTokens(eq(user.id), any());
        } else {
            assertThrows(BusinessException.class, () -> service.forgotReset(reset));
            verifyNoInteractions(refreshTokens);
        }
        assertEquals("RESET_TOKEN_INVALID", assertThrows(BusinessException.class,
                () -> service.forgotReset(reset)).code());
        verifyNoInteractions(otp, fcm);
    }

    @ParameterizedTest
    @ValueSource(strings = {"demo", "inactive", "wrongUid", "missing", "email", "registrationProof"})
    void rejectsIneligibleFirebaseRecovery(String reason) {
        var user = verifiedPhoneAccount();
        var identity = new FirebasePhoneIdentity(user.firebasePhoneUid, user.phone, Instant.now());
        switch (reason) {
            case "demo" -> { user.phoneVerified = false; user.firebasePhoneUid = null; }
            case "inactive" -> user.status = "LOCKED";
            case "wrongUid" -> user.firebasePhoneUid = "other-uid";
            case "email" -> user.email = "test@example.com";
            case "registrationProof" -> user.phoneVerifiedAt = identity.authenticatedAt();
        }
        when(firebaseTokens.verify("id-token")).thenReturn(identity);
        when(users.findByPhoneNormalized(user.phone)).thenReturn(
                reason.equals("missing") ? Optional.empty() : Optional.of(user));
        var request = new FirebaseRecoveryRequest(user.phone, "id-token");
        assertEquals("FIREBASE_RECOVERY_INVALID", assertThrows(BusinessException.class,
                () -> service.verifyFirebaseRecovery(request)).code());
        verifyNoInteractions(redis, otp, fcm);
    }

    @Test
    void rejectsMismatchedNumberAndStaleSignInBeforeAccountLookup() {
        var request = new FirebaseRecoveryRequest("0912345678", "id-token");
        when(firebaseTokens.verify("id-token")).thenReturn(
                new FirebasePhoneIdentity("uid", "+84987654321", Instant.now()),
                new FirebasePhoneIdentity("uid", "+84912345678", Instant.now().minusSeconds(301)));
        assertThrows(BusinessException.class, () -> service.verifyFirebaseRecovery(request));
        assertThrows(BusinessException.class, () -> service.verifyFirebaseRecovery(request));
        verifyNoInteractions(users, redis);
    }

    @BeforeEach
    void setUp() {
        service = authService(new MockEnvironment(), otp);
        lenient().when(passwords.encode(anyString())).thenReturn("password-hash");
        lenient().when(users.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(jwt.issueAccess(any(UUID.class), any(UUID.class))).thenReturn("access-token");
    }

    private AuthService authService(MockEnvironment environment, OtpService otpService) {
        return new AuthService(
                users,
                refreshTokens,
                passwords,
                jwt,
                30,
                otpService,
                otpRepo,
                otpDelivery,
                outbox,
                mapper,
                redis,
                new PhoneNumberNormalizer(),
                firebaseTokens,
                environment,
                new PushDeliveryService(pushDevices, pushDeviceService, fcm)
        );
    }

    private MockEnvironment demoEnvironment() {
        var environment = new MockEnvironment()
                .withProperty("app.auth.demo-phone-otp.enabled", "true");
        environment.setActiveProfiles("demo");
        return environment;
    }

    private OtpChallenge demoRegistration(User user) {
        var registration = new OtpChallenge();
        registration.userId = user.id;
        registration.phoneNormalized = user.phoneNormalized;
        registration.purpose = DemoPhoneOtpChallengeService.PURPOSE;
        registration.consumedAt = user.createdAt.minusSeconds(1);
        registration.expiresAt = user.createdAt.plusSeconds(90);
        when(otpRepo.findFirstByPhoneNormalizedAndPurposeOrderByCreatedAtDesc(
                user.phoneNormalized, registration.purpose)).thenReturn(Optional.of(registration));
        return registration;
    }

    private User configureFcmRecovery() {
        var user = new User(UUID.randomUUID(), null, "+84912345678", "hash", "Demo");
        demoRegistration(user);
        when(users.findByPhoneNormalized(user.phone)).thenReturn(Optional.of(user));
        when(users.lockById(user.id)).thenReturn(Optional.of(user));
        var environment = demoEnvironment()
                .withProperty("app.auth.demo-phone-otp.delivery", "fcm")
                .withProperty("app.push.fcm.enabled", "true");
        service = authService(environment, otp);
        return user;
    }

    @Test
    void phoneRecoveryPushesOnlyToTheMatchingInstallationAfterLogout() throws Exception {
        var user = configureFcmRecovery();
        var device = new PushDevice(user.id, "registered-token", "ANDROID", "flutter-app");
        device.enabled = false;
        when(pushDevices.findByFcmToken(device.fcmToken)).thenReturn(Optional.of(device));
        var challenge = new OtpChallenge();
        when(otp.issue(user.id, "DEMO_PASSWORD_RESET", user.id))
                .thenReturn(new OtpService.Issued(challenge, "012345"));
        var mvc = MockMvcBuilders.standaloneSetup(new AuthController(service, mock(EmailOtpAuthService.class),
                mock(PhoneAuthService.class), mock(DemoPhoneOtpAuthService.class))).build();
        mvc.perform(post("/api/v1/auth/phone/forgot-password/request").contentType("application/json")
                        .content("{\"phoneNumber\":\"0912345678\",\"fcmToken\":\"registered-token\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.delivery").value("FCM"))
                .andExpect(jsonPath("$.data.demoOtp").doesNotExist());
        verify(fcm).send(eq(device.fcmToken), contains("mật khẩu"), contains("012345"),
                eq(java.util.Map.of("type", "DEMO_PHONE_OTP", "purpose", "DEMO_PASSWORD_RESET")));
        assertFalse(device.enabled);
        verifyNoInteractions(otpDelivery, outbox);
        when(otpRepo.findFirstByUserIdAndPurposeOrderByCreatedAtDesc(user.id, "DEMO_PASSWORD_RESET"))
                .thenReturn(Optional.of(challenge));
        when(redis.opsForValue()).thenReturn(resetTokens);
        String token = service.forgotVerify(new ForgotPasswordVerifyRequest(user.phone, "012345"));
        verify(otp).verifyLocked(challenge, "DEMO_PASSWORD_RESET", user.id, "012345");
        when(resetTokens.getAndDelete(anyString())).thenReturn("demo:" + user.id);
        service.forgotReset(new ForgotPasswordResetRequest(token, "NewPassword123!"));
        verify(passwords).encode("NewPassword123!");
    }

    @Test
    void olderFlutterWithoutTokenCanOnlyPushToAnEnabledInstallation() {
        var user = configureFcmRecovery();
        var device = new PushDevice(user.id, "active-token", "ANDROID", "flutter-app");
        when(pushDevices.findFirstByUserIdAndEnabledTrueOrderByLastSeenAtDesc(user.id))
                .thenReturn(Optional.of(device));
        when(otp.issue(user.id, "DEMO_PASSWORD_RESET", user.id))
                .thenReturn(new OtpService.Issued(new OtpChallenge(), "102345"));
        var result = service.forgotRequest(new ForgotPasswordRequest(user.phone));
        assertEquals(java.util.Map.of("delivery", "FCM"), result);
        verify(fcm).send(eq(device.fcmToken), anyString(), contains("102345"), anyMap());
        verifyNoInteractions(otpDelivery, outbox);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "other-user", "unregistered", "transient"})
    void noEmailOrPlaintextFallbackOnPushFailure(String scenario) {
        var user = configureFcmRecovery();
        var device = new PushDevice("other-user".equals(scenario) ? UUID.randomUUID() : user.id,
                "requested-token", "ANDROID", "flutter-app");
        when(pushDevices.findByFcmToken(device.fcmToken)).thenReturn(
                "missing".equals(scenario) ? Optional.empty() : Optional.of(device));
        when(otp.issue(user.id, "DEMO_PASSWORD_RESET", user.id))
                .thenReturn(new OtpService.Issued(new OtpChallenge(), "012345"));
        if ("unregistered".equals(scenario)) {
            doThrow(new InvalidFcmTokenException("unregistered")).when(fcm)
                    .send(anyString(), anyString(), anyString(), anyMap());
        } else if ("transient".equals(scenario)) {
            doThrow(new IllegalStateException("unavailable")).when(fcm)
                    .send(anyString(), anyString(), anyString(), anyMap());
        }
        var failure = assertThrows(BusinessException.class, () -> service.forgotPhoneRequest(user.phone, device.fcmToken));
        assertEquals("transient".equals(scenario) ? "OTP_DELIVERY_UNAVAILABLE" : "OTP_FCM_DEVICE_REQUIRED", failure.code());
        if ("missing".equals(scenario) || "other-user".equals(scenario)) verifyNoInteractions(fcm);
        verifyNoInteractions(otpDelivery, outbox);
    }

    @Test
    void blocksAnotherPushDuringTheResendCooldown() {
        var user = configureFcmRecovery();
        var last = new OtpChallenge();
        last.resendAvailableAt = Instant.now().plusSeconds(45);
        when(otpRepo.findFirstByUserIdAndPurposeOrderByCreatedAtDesc(user.id, "DEMO_PASSWORD_RESET"))
                .thenReturn(Optional.of(last));
        assertEquals("OTP_RESEND_TOO_SOON", assertThrows(BusinessException.class,
                () -> service.forgotPhoneRequest(user.phone, "token")).code());
        verifyNoInteractions(otp, fcm, otpDelivery, outbox);
    }

    @Test
    void newPhoneApiAndExistingFlutterRequestReturnTheSameShapeForLegacyDemoRegistrations() throws Exception {
        var user = new User(UUID.randomUUID(), null, "+84912345678", "hash", "Demo");
        demoRegistration(user).userId = null;
        when(users.findByPhoneNormalized(user.phone)).thenReturn(Optional.of(user));
        when(otp.issue(user.id, "DEMO_PASSWORD_RESET", user.id))
                .thenReturn(new OtpService.Issued(new OtpChallenge(), "012345"));
        service = authService(demoEnvironment(), otp);
        var mvc = MockMvcBuilders.standaloneSetup(new AuthController(service, mock(EmailOtpAuthService.class),
                mock(PhoneAuthService.class), mock(DemoPhoneOtpAuthService.class))).build();
        mvc.perform(post("/api/v1/auth/phone/forgot-password/request").contentType("application/json")
                        .content("{\"phoneNumber\":\"0912345678\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.delivery").value("DEMO_RESPONSE"))
                .andExpect(jsonPath("$.data.demoOtp").value("012345"));
        mvc.perform(post("/api/v1/auth/forgot-password/request").contentType("application/json")
                        .content("{\"identifier\":\"+84912345678\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.delivery").value("DEMO_RESPONSE"))
                .andExpect(jsonPath("$.data.demoOtp").value("012345"));
        verifyNoInteractions(otpDelivery, outbox);
    }

    @Test
    void phoneDemoUsesASingleUseOtpThenResetsPasswordAndRevokesSessions() {
        var user = new User(UUID.randomUUID(), null, "+84912345678", "old-hash", "Demo");
        user.activeSessionId = UUID.randomUUID();
        when(users.findByPhoneNormalized(user.phone)).thenReturn(Optional.of(user));
        when(users.lockById(user.id)).thenReturn(Optional.of(user));
        var realOtp = new OtpService(otpRepo, new BCryptPasswordEncoder(4), 5, 60, 5);
        service = authService(demoEnvironment(), realOtp);
        demoRegistration(user);

        var response = service.forgotPhoneRequest("0912 345 678", null);
        assertEquals("DEMO_RESPONSE", response.get("delivery"));
        var code = response.get("demoOtp");
        assertTrue(code.matches("[0-9]{6}"));
        verifyNoInteractions(otpDelivery, outbox);
        var saved = ArgumentCaptor.forClass(OtpChallenge.class);
        verify(otpRepo).save(saved.capture());
        var challenge = saved.getValue();
        assertEquals("DEMO_PASSWORD_RESET", challenge.purpose);
        assertEquals(user.id, challenge.userId);
        assertNotEquals(code, challenge.codeHash);
        when(otpRepo.findFirstByUserIdAndPurposeOrderByCreatedAtDesc(user.id, challenge.purpose))
                .thenReturn(Optional.of(challenge));

        String wrong = code.equals("000000") ? "111111" : "000000";
        var error = assertThrows(BusinessException.class,
                () -> service.forgotVerify(new ForgotPasswordVerifyRequest(user.phone, wrong)));
        assertEquals("OTP_INVALID", error.code());
        assertEquals(1, challenge.attemptCount);
        verifyNoInteractions(redis);
        when(redis.opsForValue()).thenReturn(resetTokens);
        var request = new ForgotPasswordVerifyRequest(user.phone, code);
        String token = service.forgotVerify(request);
        assertNotNull(challenge.consumedAt);
        assertThrows(BusinessException.class, () -> service.forgotVerify(request));
        var key = ArgumentCaptor.forClass(String.class);
        verify(resetTokens).set(key.capture(), eq("demo:" + user.id), eq(Duration.ofMinutes(10)));
        when(resetTokens.getAndDelete(key.getValue())).thenReturn("demo:" + user.id).thenReturn(null);

        var reset = new ForgotPasswordResetRequest(token, "NewPassword123!");
        service.forgotReset(reset);
        verify(passwords).encode(reset.newPassword());
        assertEquals("password-hash", user.passwordHash);
        assertNull(user.activeSessionId);
        verify(refreshTokens).revokeUserTokens(eq(user.id), any(Instant.class));
        assertEquals("RESET_TOKEN_INVALID", assertThrows(BusinessException.class,
                () -> service.forgotReset(reset)).code());
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown", "disabled", "fcm", "production", "mixed", "locked", "firebase", "verified"})
    void rejectsNonDemoEnvironmentsAndIneligiblePhones(String scenario) {
        var user = new User(UUID.randomUUID(), null, "+84912345678", "hash", "Test");
        var environment = demoEnvironment();
        switch (scenario) {
            case "disabled" -> environment.setProperty("app.auth.demo-phone-otp.enabled", "false");
            case "fcm" -> environment.setProperty("app.auth.demo-phone-otp.delivery", "fcm");
            case "production" -> environment.setActiveProfiles("prod");
            case "mixed" -> environment.setActiveProfiles("demo", "prod");
            case "locked" -> user.status = "LOCKED";
            case "firebase" -> user.firebasePhoneUid = "firebase-uid";
            case "verified" -> user.phoneVerified = true;
        }
        when(users.findByPhoneNormalized(user.phone))
                .thenReturn("unknown".equals(scenario) ? Optional.empty() : Optional.of(user));
        service = authService(environment, otp);
        switch (scenario) {
            case "disabled", "fcm", "production", "mixed" -> assertEquals(404, assertThrows(
                    BusinessException.class, () -> service.forgotPhoneRequest(user.phone, null)).status().value());
            default -> assertNull(service.forgotPhoneRequest(user.phone, null));
        }
        assertNull(service.forgotRequest(new ForgotPasswordRequest(user.phone)));
        assertEquals("OTP_INVALID", assertThrows(BusinessException.class,
                () -> service.forgotVerify(new ForgotPasswordVerifyRequest(user.phone, "123456"))).code());
        verifyNoInteractions(otp, otpRepo, redis, otpDelivery, outbox);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "pending", "other-user", "before-registration", "after-expiry"})
    void rejectsMissingOrUnrelatedDemoRegistration(String scenario) {
        var user = new User(UUID.randomUUID(), null, "+84912345678", "hash", "Test");
        when(users.findByPhoneNormalized(user.phone)).thenReturn(Optional.of(user));
        service = authService(demoEnvironment(), otp);
        if (!scenario.equals("missing")) {
            var registration = demoRegistration(user);
            registration.userId = null;
            switch (scenario) {
                case "pending" -> registration.consumedAt = null;
                case "other-user" -> registration.userId = UUID.randomUUID();
                case "before-registration" -> registration.consumedAt = user.createdAt.plusSeconds(5);
                case "after-expiry" -> registration.expiresAt = user.createdAt;
            }
        }
        assertNull(service.forgotPhoneRequest(user.phone, null));
        assertNull(service.forgotRequest(new ForgotPasswordRequest(user.phone)));
        assertThrows(BusinessException.class,
                () -> service.forgotVerify(new ForgotPasswordVerifyRequest(user.phone, "123456")));
        verifyNoInteractions(otp, redis, otpDelivery, outbox);
    }

    @Test
    void demoTokenCannotResetAnAccountAfterFirebaseLinking() {
        var user = new User(UUID.randomUUID(), null, "+84912345678", "old-hash", "Test");
        service = authService(demoEnvironment(), otp);
        user.firebasePhoneUid = "linked";
        when(users.lockById(user.id)).thenReturn(Optional.of(user));
        when(redis.opsForValue()).thenReturn(resetTokens);
        when(resetTokens.getAndDelete(anyString())).thenReturn("demo:" + user.id);
        assertEquals("RESET_TOKEN_INVALID", assertThrows(BusinessException.class,
                () -> service.forgotReset(new ForgotPasswordResetRequest("token", "NewPassword123!"))).code());
        assertEquals("old-hash", user.passwordHash);
        verifyNoInteractions(refreshTokens);
    }

    @Test
    void accountWithEmailStillUsesEmailInDemoMode() {
        var user = new User(UUID.randomUUID(), "user@example.test", "+84912345678", "hash", "Test");
        service = authService(demoEnvironment(), otp);
        when(users.findByPhoneNormalized(user.phone)).thenReturn(Optional.of(user));
        when(users.findByEmailIgnoreCase(user.email)).thenReturn(Optional.of(user));
        var challenge = new OtpChallenge();
        challenge.id = UUID.randomUUID();
        when(otp.issue(user.id, "PASSWORD_RESET", user.id)).thenReturn(new OtpService.Issued(challenge, "012345"));
        when(mapper.writeValueAsString(any())).thenReturn("payload");
        assertNull(service.forgotPhoneRequest(user.phone, null));
        verifyNoInteractions(otp, otpRepo, otpDelivery, outbox);
        assertNull(service.forgotRequest(new ForgotPasswordRequest(user.phone)));
        verify(otpDelivery).stage(challenge.id, "012345");
        verify(outbox).add("USER", user.id, "SEND_OTP_EMAIL", "payload");
        when(otpRepo.findFirstByUserIdAndPurposeOrderByCreatedAtDesc(user.id, "PASSWORD_RESET"))
                .thenReturn(Optional.of(challenge));
        when(redis.opsForValue()).thenReturn(resetTokens);
        var token = service.forgotVerify(new ForgotPasswordVerifyRequest(user.email, "012345"));
        verify(otp).verifyLocked(challenge, "PASSWORD_RESET", user.id, "012345");
        verify(resetTokens).set(startsWith("pwdreset:"), eq(user.id.toString()), eq(Duration.ofMinutes(10)));
        when(resetTokens.getAndDelete(anyString())).thenReturn(user.id.toString());
        when(users.lockById(user.id)).thenReturn(Optional.of(user));
        service.forgotReset(new ForgotPasswordResetRequest(token, "NewPassword123!"));
        assertEquals("password-hash", user.passwordHash);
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
    void rejectsEmailWithAnyPhoneRegistrationInput() {
        for (var request : java.util.List.of(
                new RegisterRequest("An", "an@example.com", "0912345678", "Password123!", null),
                new RegisterRequest("An", "an@example.com", null, "Password123!", "firebase-token"),
                new RegisterRequest("An", "an@example.com", "0912345678", "Password123!", "firebase-token"))) {
            var error = assertThrows(BusinessException.class, () -> service.register(request));
            assertEquals("MULTIPLE_CONTACTS_NOT_ALLOWED", error.code());
        }
        verifyNoInteractions(firebaseTokens, users);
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
    void rejectsDirectEmailRegistrationBeforeLookingUpAccountOrIssuingTokens() {
        var error = assertThrows(BusinessException.class, () -> service.register(
                new RegisterRequest("Nguyen Van A", "USER@EXAMPLE.COM", null, "Password123!", null)
        ));
        assertEquals(400, error.status().value());
        assertEquals("EMAIL_OTP_REQUIRED", error.code());
        verifyNoInteractions(users, firebaseTokens, passwords, refreshTokens, jwt);
    }

    @Test
    void rejectsRegistrationWithoutEmailOrFirebaseIdentity() {
        var error = assertThrows(BusinessException.class, () -> service.register(
                new RegisterRequest("Nguyen Van A", null, null, "Password123!", "  ")
        ));
        assertEquals("PHONE_VERIFICATION_REQUIRED", error.code());
        verifyNoInteractions(users, firebaseTokens, refreshTokens, jwt);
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
