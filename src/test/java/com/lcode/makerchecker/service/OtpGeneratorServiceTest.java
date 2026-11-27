
package com.lcode.makerchecker.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OtpGeneratorServiceTest {

    private OtpGeneratorService otpGeneratorService;

    @BeforeEach
    void setUp() {
        otpGeneratorService = new OtpGeneratorService();
    }

    @Test
    void generateOtpShouldReturnExactlySixDigits() {
        String otp = otpGeneratorService.generateOtp();

        assertNotNull(otp);
        assertTrue(otp.matches("\\d{6}"));
    }

    @Test
    void generateOtpShouldGenerateValidValuesRepeatedly() {
        for (int i = 0; i < 1000; i++) {
            String otp = otpGeneratorService.generateOtp();

            assertTrue(otp.matches("\\d{6}"));
        }
    }
}
