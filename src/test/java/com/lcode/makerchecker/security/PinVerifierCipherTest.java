package com.lcode.makerchecker.security;

import com.lcode.makerchecker.service.PinProtocolException;
import java.security.SecureRandom;
import java.util.Base64;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PinVerifierCipherTest {
    @Test void encryptedVerifierCanOnlyBeReadWithTheConfiguredKeyAndItsIdentity() {
        var cipher = new PinVerifierCipher(newKey());
        byte[] verifier = new byte[32];
        new SecureRandom().nextBytes(verifier);
        String stored = cipher.encrypt("maker", "version", verifier);
        assertArrayEquals(verifier, cipher.decrypt("maker", "version", stored));
        assertThrows(PinProtocolException.class, () -> cipher.decrypt("checker", "version", stored));
        assertThrows(PinProtocolException.class, () -> cipher.decrypt("maker", "other", stored));
        assertThrows(PinProtocolException.class, () -> new PinVerifierCipher(newKey()).decrypt("maker", "version", stored));
        assertThrows(PinProtocolException.class, () -> new PinVerifierCipher("").decrypt("maker", "version", stored));
    }

    private static String newKey() {
        byte[] value = new byte[32];
        new SecureRandom().nextBytes(value);
        return Base64.getEncoder().encodeToString(value);
    }
}
