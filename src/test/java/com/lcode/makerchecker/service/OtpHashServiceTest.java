
package com.lcode.makerchecker.service;

import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class OtpHashServiceTest {

    private final OtpHashService otpHashService = new OtpHashService(randomKey());

    @Test
    void missingSecretShouldBeRejected() {
        assertThrows(IllegalStateException.class, () -> new OtpHashService(""));
    }

    @Test
    void invalidBase64ShouldBeRejectedWithoutEchoingTheValue() {
        String invalid = "invalid-value!";
        var error = assertThrows(IllegalStateException.class, () -> new OtpHashService(invalid));
        assertFalse(error.getMessage().contains(invalid));
    }

    @Test
    void wrongKeyLengthShouldBeRejected() {
        String shortKey = Base64.getEncoder().encodeToString(new byte[31]);
        assertThrows(IllegalStateException.class, () -> new OtpHashService(shortKey));
    }

    @Test
    void oldOtpHashShouldNotVerifyAfterKeyChange() {
        String hash = otpHashService.hash("482193");
        assertFalse(new OtpHashService(randomKey()).matches("482193", hash));
    }

    @Test
    void hashShouldProduceConsistentHashForSameOtp() {
        String first = otpHashService.hash("482193");
        String second = otpHashService.hash("482193");

        assertEquals(first, second);
        assertEquals(64, first.length());
    }

    @Test
    void matchingOtpShouldVerifySuccessfully() {
        String hash = otpHashService.hash("482193");

        assertTrue(otpHashService.matches("482193", hash));
    }

    @Test
    void differentOtpShouldNotMatch() {
        String hash = otpHashService.hash("482193");

        assertFalse(otpHashService.matches("482194", hash));
    }

    @Test
    void malformedOtpShouldBeRejectedWhenHashing() {
        assertThrows(
                IllegalArgumentException.class,
                () -> otpHashService.hash("12345")
        );
    }

    @Test
    void malformedOtpShouldNotMatch() {
        String hash = otpHashService.hash("482193");

        assertFalse(otpHashService.matches("12345", hash));
        assertFalse(otpHashService.matches(null, hash));
    }

    @Test
    void malformedStoredHashShouldNotMatch() {
        assertFalse(otpHashService.matches("482193", "not-a-valid-hash"));
    }

    private static String randomKey() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
