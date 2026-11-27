
package com.lcode.makerchecker.service;

import org.springframework.stereotype.Service;

import static com.lcode.makerchecker.service.TpinVerificationTransactionService.VerificationResult;

@Service
public class TpinVerificationService {

    public static final class InvalidTpinException extends IllegalArgumentException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        public InvalidTpinException() {
            super("Invalid TPIN");
        }
    }

    public static final class TpinLockoutException extends IllegalStateException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        public TpinLockoutException() {
            super("TPIN verification is unavailable");
        }
    }

    private final TpinVerificationTransactionService transactionService;

    public TpinVerificationService(
            TpinVerificationTransactionService transactionService) {
        this.transactionService = transactionService;
    }

    public void verify(
            String userId,
            String submittedTpin,
            long sessionId,
            String sessionToken) {

        if (userId == null
                || userId.isBlank()
                || submittedTpin == null
                || !submittedTpin.matches("\\d{4,8}")
                || sessionId <= 0
                || sessionToken == null
                || sessionToken.isBlank()) {
            throw new IllegalArgumentException("Invalid TPIN");
        }

        VerificationResult result = transactionService.verifyAndRecord(
                userId, submittedTpin, sessionId, sessionToken);

        switch (result) {
            case VERIFIED -> {
                // VERIFICATION SUCCEEDED.
            }
            case INVALID_TPIN ->
                    throw new InvalidTpinException();
            case LOCKED_OUT ->
                    throw new TpinLockoutException();
            case UNAVAILABLE ->
                    throw new IllegalStateException(
                            "TPIN verification is unavailable");
            case UNKNOWN_USER ->
                    throw new IllegalArgumentException("Invalid TPIN");
        }
    }
}
