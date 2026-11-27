
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.StartResubmitRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;

@Service
public class ResubmitConfirmationService {

    private final ResubmitConfirmationTransactionService transactionService;
    private final long confirmationTtlSeconds;

    public ResubmitConfirmationService(
            ResubmitConfirmationTransactionService transactionService,
            @Value("${makerchecker.confirmation.ttl-seconds:300}")
            long confirmationTtlSeconds) {

        this.transactionService = transactionService;
        this.confirmationTtlSeconds = confirmationTtlSeconds;

        if (confirmationTtlSeconds <= 0) {
            throw new IllegalArgumentException(
                    "Confirmation TTL must be greater than zero");
        }
    }

    public Map<String, Object> startResubmit(
            long sessionId,
            String sessionToken,
            StartResubmitRequest request) {

        if (sessionId <= 0
                || sessionToken == null
                || sessionToken.isBlank()
                || request == null
                || request.getAuthId() == null
                || request.getAuthId() <= 0
                || request.getAmount() == null
                || request.getAmount().signum() < 0
                || request.getIdempotencyKey() == null
                || request.getIdempotencyKey().isBlank()
                || request.getIdempotencyKey().length() > 100) {

            throw new IllegalArgumentException(
                    "Invalid resubmit confirmation input");
        }

        ResubmitRemarks.normalize(request.getRemarks());

        Timestamp expiresAt = Timestamp.from(
                Instant.now().plusSeconds(confirmationTtlSeconds));

        try {
            return transactionService.initialize(
                    sessionId,
                    sessionToken,
                    request,
                    expiresAt);

        } catch (DuplicateKeyException duplicate) {
            // A duplicate must not be treated as success without
            // validating the existing confirmation against the request.
            throw duplicate;
        }
    }
}
