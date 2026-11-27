
package com.lcode.makerchecker.service;

import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.Base64;

@Service
public class SessionTokenService {

    private final SecureRandom secureRandom = new SecureRandom();

    public String generateToken() {
        return generateSecureValue(32);
    }

    public String generateSalt() {
        return generateSecureValue(32);
    }

    private String generateSecureValue(int byteCount) {
        byte[] bytes = new byte[byteCount];
        secureRandom.nextBytes(bytes);

        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(bytes);
    }
}
