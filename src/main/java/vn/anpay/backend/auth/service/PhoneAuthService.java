package vn.anpay.backend.auth.service;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.anpay.backend.auth.dto.AuthResponse;
import vn.anpay.backend.auth.dto.PhoneLoginRequest;
import vn.anpay.backend.auth.firebase.FirebasePhoneIdentity;
import vn.anpay.backend.auth.firebase.FirebasePhoneTokenVerifier;
import vn.anpay.backend.common.exception.BusinessException;
import vn.anpay.backend.user.entity.User;
import vn.anpay.backend.user.repository.UserRepository;

import java.util.Objects;

@Service
public class PhoneAuthService {
    private final UserRepository users;
    private final FirebasePhoneTokenVerifier firebaseTokens;
    private final PhoneNumberNormalizer phoneNumbers;
    private final AuthService auth;

    public PhoneAuthService(
            UserRepository users,
            FirebasePhoneTokenVerifier firebaseTokens,
            PhoneNumberNormalizer phoneNumbers,
            AuthService auth
    ) {
        this.users = users;
        this.firebaseTokens = firebaseTokens;
        this.phoneNumbers = phoneNumbers;
        this.auth = auth;
    }

    public AuthResponse login(PhoneLoginRequest request) {
        FirebasePhoneIdentity identity = firebaseTokens.verify(request.firebaseIdToken());
        String phone = phoneNumbers.normalize(identity.phoneNumber());
        User user = users.findByPhoneNormalized(phone).orElse(null);

        if (user == null
                || !user.phoneVerified
                || !Objects.equals(user.firebasePhoneUid, identity.uid())) {
            throw invalidCredentials();
        }
        if (!"ACTIVE".equals(user.status)) {
            throw new BusinessException(
                    "ACCOUNT_UNAVAILABLE",
                    "Tài khoản không khả dụng",
                    HttpStatus.FORBIDDEN
            );
        }
        return auth.issueSession(user.id, request.deviceId());
    }

    private BusinessException invalidCredentials() {
        return new BusinessException(
                "INVALID_PHONE_CREDENTIALS",
                "Số điện thoại hoặc phiên xác minh không hợp lệ",
                HttpStatus.UNAUTHORIZED
        );
    }
}
