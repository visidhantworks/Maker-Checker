package com.lcode.makerchecker.security;

import com.lcode.makerchecker.service.PinProtocolException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class PinVerifierCipher {
    private static final int NONCE_BYTES = 12;
    private static final int KEY_BYTES = 32;
    private static final int TAG_BITS = 128;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public PinVerifierCipher(@Value("${makerchecker.security.pin-verifier-key:}") String configuredKey) {
        key = configuredKey.isBlank() ? null : loadKey(configuredKey);
    }

    public String encrypt(String userId, String version, byte[] verifier) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, userId, version, nonce).doFinal(verifier);
            return Base64.getEncoder().encodeToString(ByteBuffer.allocate(nonce.length + encrypted.length)
                    .put(nonce).put(encrypted).array());
        } catch (GeneralSecurityException e) {
            throw unavailable();
        }
    }

    public byte[] decrypt(String userId, String version, String ciphertext) {
        try {
            byte[] payload = Base64.getDecoder().decode(ciphertext);
            if (payload.length != NONCE_BYTES + KEY_BYTES + TAG_BITS / 8) throw unavailable();
            byte[] nonce = Arrays.copyOf(payload, NONCE_BYTES);
            return cipher(Cipher.DECRYPT_MODE, userId, version, nonce).doFinal(payload, NONCE_BYTES,
                    payload.length - NONCE_BYTES);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw unavailable();
        }
    }

    private Cipher cipher(int mode, String userId, String version, byte[] nonce) throws GeneralSecurityException {
        if (key == null) throw unavailable();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
        cipher.updateAAD((version + ":" + userId).getBytes(StandardCharsets.UTF_8));
        return cipher;
    }

    private static SecretKeySpec loadKey(String configured) {
        byte[] decoded;
        try { decoded = Base64.getDecoder().decode(configured); }
        catch (IllegalArgumentException e) { throw new IllegalStateException("Invalid PIN verifier key configuration"); }
        try {
            if (decoded.length != KEY_BYTES) throw new IllegalStateException("Invalid PIN verifier key configuration");
            return new SecretKeySpec(decoded, "AES");
        } finally { Arrays.fill(decoded, (byte) 0); }
    }

    private static PinProtocolException unavailable() {
        return new PinProtocolException("PIN_VERIFIER_UNAVAILABLE", 503, "The PIN verifier is unavailable");
    }
}
