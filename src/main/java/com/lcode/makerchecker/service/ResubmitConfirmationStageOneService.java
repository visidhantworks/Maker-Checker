
package com.lcode.makerchecker.service;

import org.springframework.stereotype.Service;

import java.util.Map;

@Service
public class ResubmitConfirmationStageOneService {

    private final ResubmitConfirmationStageOneTransactionService
            transactionService;

    public ResubmitConfirmationStageOneService(
            ResubmitConfirmationStageOneTransactionService transactionService) {
        this.transactionService = transactionService;
    }

    public Map<String, Object> verifyAndAdvance(
            long confirmId,
            long sessionId,
            String sessionToken,
            String otp) {

        if (confirmId <= 0) {
            throw new IllegalArgumentException(
                    "Confirmation ID must be positive");
        }

        if (sessionId <= 0
                || sessionToken == null
                || sessionToken.isBlank()) {
            throw new IllegalArgumentException(
                    "A valid authenticated session is required");
        }

        return transactionService.verifyAndAdvance(
                confirmId,
                sessionId,
                sessionToken,
                otp);
    }
}
