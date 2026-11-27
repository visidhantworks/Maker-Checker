
package com.lcode.makerchecker.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

@Service
public class OtpHashService {
    private static final String ALGORITHM = "HmacSHA256";
    private static final int KEY_BYTES = 32;
    private final SecretKeySpec key;

    public OtpHashService(@Value("${makerchecker.otp.hash-secret:}") String configuredSecret) {
        if (configuredSecret == null || configuredSecret.isBlank()) {
            throw new IllegalStateException("MAKERCHECKER_OTP_HASH_SECRET must be configured");
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(configuredSecret);
        } catch (IllegalArgumentException ex) {
            throw invalidSecret();
        }
        try {
            if (decoded.length != KEY_BYTES) {
                throw invalidSecret();
            }
            key = new SecretKeySpec(decoded, ALGORITHM);
        } finally {
            Arrays.fill(decoded, (byte) 0);
        }
    }

    private static IllegalStateException invalidSecret() {
        return new IllegalStateException("MAKERCHECKER_OTP_HASH_SECRET must contain 32 Base64-encoded bytes");
    }

    public String hash(String otp) {
        validateOtp(otp);

        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            byte[] digest = mac.doFinal(otp.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("OTP hashing is unavailable", ex);
        }
    }

    public boolean matches(String submittedOtp, String storedHash) {
        if (submittedOtp == null
                || !submittedOtp.matches("\\d{6}")
                || storedHash == null
                || storedHash.isBlank()) {
            return false;
        }

        byte[] expected = HexFormat.of().parseHex(hash(submittedOtp));
        byte[] actual;

        try {
            actual = HexFormat.of().parseHex(storedHash);
        } catch (IllegalArgumentException ex) {
            return false;
        }

        return MessageDigest.isEqual(expected, actual);
    }

    private void validateOtp(String otp) {
        if (otp == null || !otp.matches("\\d{6}")) {
            throw new IllegalArgumentException(
                    "OTP must contain exactly six digits"
            );
        }
    }
}
