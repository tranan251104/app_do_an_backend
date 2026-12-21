package vn.anpay.backend.auth.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.anpay.backend.auth.dto.*;
import vn.anpay.backend.auth.entity.RefreshToken;
import vn.anpay.backend.auth.firebase.FirebasePhoneIdentity;
import vn.anpay.backend.auth.firebase.FirebasePhoneTokenVerifier;
import vn.anpay.backend.auth.repository.RefreshTokenRepository;
import vn.anpay.backend.common.exception.BusinessException;
import vn.anpay.backend.common.security.CurrentUser;
import vn.anpay.backend.common.security.JwtService;
import vn.anpay.backend.notification.service.PushDeliveryService;
import vn.anpay.backend.otp.repository.OtpRepository;
import vn.anpay.backend.otp.service.OtpService;
import vn.anpay.backend.outbox.service.OtpDeliveryService;
import vn.anpay.backend.outbox.service.OutboxService;
import tools.jackson.databind.ObjectMapper;
import vn.anpay.backend.user.entity.User;
import vn.anpay.backend.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;

@Service
public class AuthService {
    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final String DEMO_RESET = "DEMO_PASSWORD_RESET";
    private static final String FIREBASE_RESET_PREFIX = "firebase:";
    private static final String DEMO_SUBJECT_PREFIX = "demo:";
    private final boolean demoPhoneResetEnabled;
    private final boolean demoResetViaFcm;
    private final PushDeliveryService pushDelivery;
    private final UserRepository users;
    private final RefreshTokenRepository refreshRepo;
    private final PasswordEncoder passwords;
    private final JwtService jwt;
    private final long refreshDays;
    private final SecureRandom random=new SecureRandom();
    private final OtpService otp;
    private final OtpRepository otpRepo;
    private final OtpDeliveryService otpDelivery;
    private final OutboxService outbox;
    private final ObjectMapper mapper;
    private final StringRedisTemplate redis;
    private final PhoneNumberNormalizer phoneNumbers;
    private final FirebasePhoneTokenVerifier firebaseTokens;

    public AuthService(UserRepository users, RefreshTokenRepository refreshRepo, PasswordEncoder passwords,
                       JwtService jwt, @Value("${app.jwt.refresh-days}") long refreshDays,
                       OtpService otp, OtpRepository otpRepo, OtpDeliveryService otpDelivery,
                       OutboxService outbox, ObjectMapper mapper, StringRedisTemplate redis,
                       PhoneNumberNormalizer phoneNumbers, FirebasePhoneTokenVerifier firebaseTokens,
                       Environment environment, PushDeliveryService pushDelivery) {
        this.users=users;
        this.refreshRepo=refreshRepo;
        this.passwords=passwords;
        this.jwt=jwt;
        this.refreshDays=refreshDays;
        this.otp=otp;
        this.otpRepo=otpRepo;
        this.otpDelivery=otpDelivery;
        this.outbox=outbox;
        this.mapper=mapper;
        this.redis=redis;
        this.phoneNumbers=phoneNumbers;
        this.firebaseTokens=firebaseTokens;
        this.pushDelivery = pushDelivery;
        String delivery = environment.getProperty("app.auth.demo-phone-otp.delivery", "response").trim();
        this.demoResetViaFcm = "fcm".equalsIgnoreCase(delivery);
        this.demoPhoneResetEnabled = Arrays.equals(environment.getActiveProfiles(), new String[]{"demo"})
                && environment.getProperty("app.auth.demo-phone-otp.enabled", Boolean.class, false)
                && ("response".equalsIgnoreCase(delivery)
                    || (demoResetViaFcm && environment.getProperty("app.push.fcm.enabled", Boolean.class, false)));

    }
    @Transactional
    public AuthResponse register(RegisterRequest r) {
        String requestedPhone = phoneNumbers.normalizeOptional(r.phone());
        String firebaseIdToken = norm(r.firebaseIdToken());
        if (norm(r.email()) != null) {
            if (requestedPhone != null || firebaseIdToken != null) {
                throw new BusinessException("MULTIPLE_CONTACTS_NOT_ALLOWED",
                        "Chỉ đăng ký bằng email hoặc số điện thoại.", HttpStatus.BAD_REQUEST);
            }
            throw new BusinessException("EMAIL_OTP_REQUIRED",
                    "Vui lòng xác minh OTP qua email để đăng ký.", HttpStatus.BAD_REQUEST);
        }
        if (firebaseIdToken == null) {
            throw new BusinessException("PHONE_VERIFICATION_REQUIRED",
                    "Cần xác minh OTP trước khi đăng ký bằng số điện thoại", HttpStatus.BAD_REQUEST);
        }

        FirebasePhoneIdentity phoneIdentity = firebaseTokens.verify(firebaseIdToken);
        String phone = phoneNumbers.normalize(phoneIdentity.phoneNumber());
        if (requestedPhone != null && !requestedPhone.equals(phone)) {
            throw new BusinessException("PHONE_TOKEN_MISMATCH",
                    "Số điện thoại không khớp với phiên xác minh Firebase", HttpStatus.BAD_REQUEST);
        }
        if (users.existsByPhoneNormalized(phone) || users.findByFirebasePhoneUid(phoneIdentity.uid()).isPresent()) {
            throw new BusinessException("ACCOUNT_EXISTS",
                    "Số điện thoại đã được đăng ký trước đó. Vui lòng sử dụng số điện thoại khác",
                    HttpStatus.CONFLICT);
        }

        var u = new User(UUID.randomUUID(), null, phone, passwords.encode(r.password()), r.fullName().trim());
        Instant verifiedAt = Instant.now();
        u.firebasePhoneUid = phoneIdentity.uid();
        u.phoneVerified = true;
        u.phoneVerifiedAt = verifiedAt;
        u.updatedAt = verifiedAt;
        u = users.save(u);
        // Wallet creation is intentionally deferred until the onboarding step.
        // The short-lived access token returned here authorizes the user to claim
        // a beautiful account number or ask the backend for a random one.
        return startSession(u, null);

    }
    @Transactional
    public AuthResponse login(LoginRequest r) {
        String id=r.identifier().trim();
        var u=(id.contains("@")?users.findByEmailIgnoreCase(id.toLowerCase(Locale.ROOT)):users.findByPhoneNormalized(phoneNumbers.normalize(id))).orElse(null);
        if(u==null||!passwords.matches(r.password(),u.passwordHash)) throw new BusinessException("INVALID_CREDENTIALS","Thông tin đăng nhập không hợp lệ",HttpStatus.UNAUTHORIZED);
        if(!"ACTIVE".equals(u.status)) throw new BusinessException("ACCOUNT_UNAVAILABLE","Tài khoản không khả dụng",HttpStatus.FORBIDDEN);
        return issueSession(u.id, r.deviceId());

    }
    @Transactional
    public AuthResponse refresh(RefreshRequest r) {
        String h=hash(r.refreshToken());
        var user = refreshRepo.findUserIdByTokenHash(h).flatMap(users::lockById)
                .orElseThrow(AuthService::invalidSession);
        var old=refreshRepo.findByTokenHash(h).orElse(null);
        if (old == null || !"ACTIVE".equals(user.status) || user.activeSessionId == null) {
            throw invalidSession();
        }
        if (!old.familyId.equals(user.activeSessionId)) {
            throw new BusinessException("SESSION_REPLACED",
                    "Tài khoản của bạn đã được đăng nhập trên thiết bị khác.", HttpStatus.UNAUTHORIZED);
        }
        if (!users.isSessionActive(user.id, user.activeSessionId)) {
            throw new BusinessException("SESSION_IDLE_TIMEOUT",
                    "Phiên đăng nhập đã hết hạn do không hoạt động.", HttpStatus.UNAUTHORIZED);
        }
        if(old.revokedAt!=null) {
            throw new BusinessException("REFRESH_TOKEN_REUSE","Phiên đăng nhập đã bị thu hồi",HttpStatus.UNAUTHORIZED);

        }
        if(old.expiresAt.isBefore(Instant.now())) throw new BusinessException("REFRESH_TOKEN_EXPIRED","Phiên đăng nhập đã hết hạn",HttpStatus.UNAUTHORIZED);
        old.revokedAt=Instant.now();
        refreshRepo.save(old);
        return tokens(old.userId, old.familyId, old.deviceId);

    }

    private boolean demoResetAllowed(User user) {
        if (!demoPhoneResetEnabled || !"ACTIVE".equals(user.status) || norm(user.email) != null
                || norm(user.phoneNormalized) == null || user.phoneVerified || user.phoneVerifiedAt != null
                || user.firebaseUid != null || user.firebasePhoneUid != null) {
            return false;
        }
        var registration = otpRepo.findFirstByPhoneNormalizedAndPurposeOrderByCreatedAtDesc(
                user.phoneNormalized, DemoPhoneOtpChallengeService.PURPOSE).orElse(null);
        if (registration == null || registration.consumedAt == null) return false;
        if (registration.userId != null) return user.id.equals(registration.userId);

        // Older demo registrations recorded the phone only. Check the latest challenge, never a superseded one.
        return !user.createdAt.isBefore(registration.consumedAt) && user.createdAt.isBefore(registration.expiresAt);
    }

    @Transactional
    public Map<String, String> forgotPhoneRequest(String phoneNumber, String fcmToken) {
        if (!demoPhoneResetEnabled) {
            throw new BusinessException("DEMO_PHONE_OTP_DISABLED", "Chế độ OTP điện thoại demo đang tắt",
                    HttpStatus.NOT_FOUND);
        }
        return users.findByPhoneNormalized(phoneNumbers.normalize(phoneNumber))
                .map(user -> requestDemoReset(user, norm(fcmToken))).orElse(null);
    }

    private Map<String, String> requestDemoReset(User user, String fcmToken) {
        if (!demoResetAllowed(user)) return null;
        if (!demoResetViaFcm) {
            var demo = otp.issue(user.id, DEMO_RESET, user.id);
            return Map.of("delivery", "DEMO_RESPONSE", "demoOtp", demo.plaintextCode());
        }

        // Serialize resends even when there is no previous challenge to lock.
        users.lockById(user.id).orElseThrow(AuthService::invalidRecoveryOtp);
        var last = otpRepo.findFirstByUserIdAndPurposeOrderByCreatedAtDesc(user.id, DEMO_RESET).orElse(null);
        if (last != null && last.consumedAt == null && last.resendAvailableAt.isAfter(Instant.now())) {
            throw new BusinessException("OTP_RESEND_TOO_SOON", "Vui lòng chờ trước khi gửi lại mã khôi phục.",
                    HttpStatus.TOO_MANY_REQUESTS);
        }
        var demo = otp.issue(user.id, DEMO_RESET, user.id);
        boolean sent;
        try {
            sent = pushDelivery.sendDemoPasswordResetOtp(user.id, fcmToken, demo.plaintextCode());
        } catch (RuntimeException ex) {
            log.warn("[DEMO_RESET_FCM_ERR] errorType={}", ex.getClass().getSimpleName());
            throw new BusinessException("OTP_DELIVERY_UNAVAILABLE", "Chưa thể gửi thông báo OTP. Vui lòng thử lại.",
                    HttpStatus.SERVICE_UNAVAILABLE);
        }
        if (!sent) {
            throw new BusinessException("OTP_FCM_DEVICE_REQUIRED",
                    "Không thể gửi mã đến máy này. Hãy dùng thiết bị đã đăng nhập tài khoản và bật thông báo.",
                    HttpStatus.BAD_REQUEST);
        }
        return Map.of("delivery", "FCM");
    }

    @Transactional
    public Map<String, String> forgotRequest(ForgotPasswordRequest r) {
        var u = findIdentifier(r.identifier()).orElse(null);
        if (u == null) return null;
        if (norm(u.email) == null) return requestDemoReset(u, null);
        var issued=otp.issue(u.id,"PASSWORD_RESET",u.id);
        otpDelivery.stage(issued.challenge().id,issued.plaintextCode());
        try {
            outbox.add("USER",u.id,"SEND_OTP_EMAIL",mapper.writeValueAsString(Map.of("challengeId",issued.challenge().id.toString(),"email",u.email,"purpose","PASSWORD_RESET")));

        } catch(Exception ignored) {

        }

        return null;
    }
    @Transactional(noRollbackFor = vn.anpay.backend.otp.service.OtpAttemptException.class)
    public String forgotVerify(ForgotPasswordVerifyRequest r) {
        var u = findIdentifier(r.identifier()).orElseThrow(AuthService::invalidRecoveryOtp);
        boolean demo = demoResetAllowed(u);
        if (!demo && norm(u.email) == null) throw invalidRecoveryOtp();
        String purpose = demo ? DEMO_RESET : "PASSWORD_RESET";
        var ch = otpRepo.findFirstByUserIdAndPurposeOrderByCreatedAtDesc(u.id, purpose)
                .filter(challenge -> challenge.consumedAt == null)
                .orElseThrow(AuthService::invalidRecoveryOtp);
        otp.verifyLocked(ch, purpose, u.id, r.otp());
        return issueResetToken(demo ? DEMO_SUBJECT_PREFIX + u.id : u.id.toString());
    }

    public String verifyFirebaseRecovery(FirebaseRecoveryRequest request) {
        String phone = phoneNumbers.normalize(request.phoneNumber());
        var identity = firebaseTokens.verify(request.firebaseIdToken());
        if (!phone.equals(phoneNumbers.normalize(identity.phoneNumber()))
                || identity.authenticatedAt().isBefore(Instant.now().minusSeconds(300))) {
            throw invalidFirebaseRecovery();
        }
        var user = users.findByPhoneNormalized(phone).orElseThrow(AuthService::invalidFirebaseRecovery);
        if (!firebaseRecoveryAllowed(user) || !identity.uid().equals(user.firebasePhoneUid)
                || !phone.equals(user.phoneNormalized)
                || !identity.authenticatedAt().isAfter(user.phoneVerifiedAt)) {
            throw invalidFirebaseRecovery();
        }
        // Refreshing an ID token preserves auth_time. Accept each phone sign-in only once.
        String proofKey = "pwdreset-proof:" + hash(identity.uid() + ":" + identity.authenticatedAt().getEpochSecond());
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(proofKey, "1", Duration.ofMinutes(10)))) {
            throw invalidFirebaseRecovery();
        }
        return issueResetToken(firebaseResetSubject(user));
    }

    private static boolean firebaseRecoveryAllowed(User user) {
        return "ACTIVE".equals(user.status) && user.phoneVerified && user.phoneVerifiedAt != null
                && user.firebasePhoneUid != null && user.phoneNormalized != null
                && (user.email == null || user.email.isBlank());
    }

    private String firebaseResetSubject(User user) {
        // A password or phone binding change invalidates outstanding recovery grants.
        return FIREBASE_RESET_PREFIX + user.id + ":" + hash(user.firebasePhoneUid + ":" + user.phoneNormalized
                + ":" + user.phoneVerifiedAt + ":" + user.passwordHash);
    }

    private static BusinessException invalidFirebaseRecovery() {
        return new BusinessException("FIREBASE_RECOVERY_INVALID",
                "Không thể xác minh tài khoản bằng SMS. Hãy kiểm tra phương thức đăng ký hoặc xác minh lại.",
                HttpStatus.BAD_REQUEST);
    }

    private String issueResetToken(String subject) {
        String reset = randomToken();
        redis.opsForValue().set("pwdreset:" + hash(reset), subject, Duration.ofMinutes(10));
        return reset;
    }

    private static BusinessException invalidRecoveryOtp() {
        return new BusinessException("OTP_INVALID", "OTP không chính xác hoặc đã hết hạn", HttpStatus.BAD_REQUEST);
    }

    private static BusinessException invalidResetToken() {
        return new BusinessException("RESET_TOKEN_INVALID", "Phiên đặt lại mật khẩu không hợp lệ hoặc đã hết hạn", HttpStatus.BAD_REQUEST);
    }

    @Transactional
    public void forgotReset(ForgotPasswordResetRequest r) {
        String subject = redis.opsForValue().getAndDelete("pwdreset:" + hash(r.resetToken()));
        if (subject == null) throw invalidResetToken();
        boolean demo = subject.startsWith(DEMO_SUBJECT_PREFIX);
        boolean firebase = subject.startsWith(FIREBASE_RESET_PREFIX);
        String uid = demo ? subject.substring(DEMO_SUBJECT_PREFIX.length()) : subject;
        if (firebase) uid = subject.substring(FIREBASE_RESET_PREFIX.length()).split(":", 2)[0];
        var u = users.lockById(UUID.fromString(uid)).orElseThrow(AuthService::invalidResetToken);
        if (demo && !demoResetAllowed(u)) throw invalidResetToken();
        if (firebase && (!firebaseRecoveryAllowed(u) || !firebaseResetSubject(u).equals(subject))) {
            throw invalidResetToken();
        }
        u.passwordHash=passwords.encode(r.newPassword());
        u.updatedAt=Instant.now();
        clearSession(u, u.activeSessionId);
        refreshRepo.revokeUserTokens(u.id, Instant.now());

    }
    @Transactional
    public void changePassword(UUID uid,ChangePasswordRequest r) {
        var u=users.findById(uid).orElseThrow();
        if(!passwords.matches(r.currentPassword(),u.passwordHash))throw new BusinessException("INVALID_CREDENTIALS","Mật khẩu hiện tại không đúng",HttpStatus.BAD_REQUEST);
        u.passwordHash=passwords.encode(r.newPassword());
        u.updatedAt=Instant.now();

    }
    private Optional<User> findIdentifier(String value) {
        String id=value.trim();
        return id.contains("@")?users.findByEmailIgnoreCase(id.toLowerCase(Locale.ROOT)):users.findByPhoneNormalized(phoneNumbers.normalize(id));

    }
    @Transactional
    public void logout(CurrentUser principal, String refreshToken) {
        if (principal != null) {
            users.lockById(principal.userId())
                    .ifPresent(user -> revokeSession(user, principal.sessionId()));
            return;
        }
        if (refreshToken == null || refreshToken.isBlank()) return;
        String tokenHash = hash(refreshToken);
        refreshRepo.findUserIdByTokenHash(tokenHash).flatMap(users::lockById).ifPresent(user ->
                refreshRepo.findByTokenHash(tokenHash)
                        .filter(token -> token.revokedAt == null && token.expiresAt.isAfter(Instant.now()))
                        .ifPresent(token -> revokeSession(user, token.familyId)));

    }

    private void revokeSession(User user, UUID sessionId) {
        if (clearSession(user, sessionId)) {
            refreshRepo.revokeFamily(sessionId, Instant.now());
        }
    }

    private boolean clearSession(User user, UUID sessionId) {
        if (sessionId == null || !sessionId.equals(user.activeSessionId)) return false;
        user.activeSessionId = null;
        users.removeSessionDeadline(user.id, sessionId);
        return true;
    }
    private AuthResponse tokens(UUID uid,UUID family,String device) {
        String access=jwt.issueAccess(uid, family);
        String raw=randomToken();
        refreshRepo.save(new RefreshToken(uid,family,hash(raw),Instant.now().plus(Duration.ofDays(refreshDays)),device));
        return new AuthResponse(access,raw,"Bearer",900);

    }
    @Transactional
    public AuthResponse issueSession(UUID userId,String deviceId) {
        return startSession(users.lockById(userId).orElseThrow(AuthService::invalidSession), deviceId);
    }

    private AuthResponse startSession(User user, String deviceId) {
        if (!"ACTIVE".equals(user.status)) {
            throw new BusinessException("ACCOUNT_UNAVAILABLE", "Tài khoản không khả dụng", HttpStatus.FORBIDDEN);
        }
        refreshRepo.revokeUserTokens(user.id, Instant.now());
        user.activeSessionId = UUID.randomUUID();
        users.startSessionDeadline(user.id, user.activeSessionId, UserRepository.SESSION_IDLE_MINUTES);
        return tokens(user.id, user.activeSessionId, norm(deviceId));
    }

    private static BusinessException invalidSession() {
        return new BusinessException("INVALID_REFRESH_TOKEN", "Phiên đăng nhập không còn hiệu lực", HttpStatus.UNAUTHORIZED);

    }
    private String randomToken() {
        byte[] b=new byte[48];
        random.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);

    }
    private String hash(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));

        } catch(Exception e) {
            throw new IllegalStateException(e);

        }

    }
    private String norm(String s) {
        return s==null||s.isBlank()?null:s.trim();

    }

}
