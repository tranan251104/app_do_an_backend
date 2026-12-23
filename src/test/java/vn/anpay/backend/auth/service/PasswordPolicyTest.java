package vn.anpay.backend.auth.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import vn.anpay.backend.common.exception.BusinessException;

import static org.junit.jupiter.api.Assertions.*;

class PasswordPolicyTest {
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "Ab1!xyz", "lowercase1!", "UPPERCASE1!", "NoDigits!", "NoSymbol1", "Spaces 1", "Ab1!xy😀"})
    void rejectsMissingRequirements(String value) {
        assertEquals("WEAK_PASSWORD", assertThrows(BusinessException.class,
                () -> PasswordPolicy.validate(value)).code());
    }

    @Test
    void acceptsUnicodeAndChecksBcryptByteLimit() {
        PasswordPolicy.validate("Đường123!");
        PasswordPolicy.validate("Abcdef1!");
        PasswordPolicy.validate("Aa1!" + "đ".repeat(34));
        assertEquals("PASSWORD_TOO_LONG", assertThrows(BusinessException.class,
                () -> PasswordPolicy.validate("Aa1!" + "đ".repeat(34) + "a")).code());
    }
}
