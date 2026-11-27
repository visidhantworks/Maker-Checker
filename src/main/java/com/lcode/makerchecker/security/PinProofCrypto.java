package com.lcode.makerchecker.security;

import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

/** RFC 5802 section 3, using SHA-256 as specified by RFC 7677. */
public final class PinProofCrypto {
    public static final int ITERATIONS = 600_000;
    private PinProofCrypto() { }

    public static byte[] derive(char[] pin, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(pin, salt, iterations, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("PIN cryptography unavailable", exception);
        } finally {
            spec.clearPassword();
        }
    }

    public static byte[] hmac(byte[] key, String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("PIN cryptography unavailable", exception);
        }
    }

    public static byte[] hash(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("PIN cryptography unavailable", exception);
        }
    }

    public static String fingerprint(String value) {
        return HexFormat.of().formatHex(hash(value.getBytes(StandardCharsets.UTF_8)));
    }

    public static String encode(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    public static byte[] decode(String value) {
        return Base64.getDecoder().decode(value);
    }

    public static boolean verify(String proof, String storedKey, String authMessage) {
        byte[] clientKey = null;
        try {
            clientKey = decode(proof);
            byte[] key = decode(storedKey);
            if (clientKey.length != 32 || key.length != 32) return false;
            byte[] signature = hmac(key, authMessage);
            for (int i = 0; i < clientKey.length; i++) clientKey[i] ^= signature[i];
            return MessageDigest.isEqual(hash(clientKey), key);
        } catch (IllegalArgumentException exception) {
            return false;
        } finally {
            if (clientKey != null) Arrays.fill(clientKey, (byte) 0);
        }
    }
}
