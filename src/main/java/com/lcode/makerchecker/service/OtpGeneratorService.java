
package com.lcode.makerchecker.service;

import org.springframework.stereotype.Service;

import java.security.SecureRandom;

@Service
public class OtpGeneratorService {

    private static final int OTP_LENGTH = 6;
    private static final int OTP_BOUND = 1_000_000;

    private final SecureRandom secureRandom = new SecureRandom();

    public String generateOtp() {
        int otp = secureRandom.nextInt(OTP_BOUND);

        return String.format("%0" + OTP_LENGTH + "d", otp);
    }
}
