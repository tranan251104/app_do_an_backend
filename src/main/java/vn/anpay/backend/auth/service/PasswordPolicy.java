package vn.anpay.backend.auth.service;

import org.springframework.http.HttpStatus;
import vn.anpay.backend.common.exception.BusinessException;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

final class PasswordPolicy {
    private static final Pattern UPPER = Pattern.compile("\\p{Lu}");
    private static final Pattern LOWER = Pattern.compile("\\p{Ll}");
    private static final Pattern DIGIT = Pattern.compile("\\p{Nd}");
    private static final Pattern SPECIAL = Pattern.compile("[\\p{P}\\p{S}]");
    private static final int BCRYPT_MAX_BYTES = 72;

    private PasswordPolicy() {}

    static void validate(String value) {
        if (value == null || value.codePointCount(0, value.length()) < 8
                || !UPPER.matcher(value).find() || !LOWER.matcher(value).find()
                || !DIGIT.matcher(value).find() || !SPECIAL.matcher(value).find()) {
            throw new BusinessException("WEAK_PASSWORD",
                    "Mật khẩu cần ít nhất 8 ký tự, gồm chữ hoa, chữ thường, số và ký tự đặc biệt.",
                    HttpStatus.BAD_REQUEST);
        }
        if (value.getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_BYTES) {
            throw new BusinessException("PASSWORD_TOO_LONG",
                    "Mật khẩu vượt quá 72 byte UTF-8. Hãy chọn mật khẩu ngắn hơn.", HttpStatus.BAD_REQUEST);
        }
    }
}
