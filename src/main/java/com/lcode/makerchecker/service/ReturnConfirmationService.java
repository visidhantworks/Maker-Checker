
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.ReturnRequest;
import com.lcode.makerchecker.validation.DecisionRemarks;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;

@Service
public class ReturnConfirmationService {

    private final ReturnConfirmationTransactionService transactionService;
    private final long confirmationTtlSeconds;

    public ReturnConfirmationService(
            ReturnConfirmationTransactionService transactionService,
            @Value("${makerchecker.confirmation.ttl-seconds:300}")
            long confirmationTtlSeconds) {

        this.transactionService = transactionService;
        this.confirmationTtlSeconds = confirmationTtlSeconds;

        if (confirmationTtlSeconds <= 0) {
            throw new IllegalArgumentException(
                    "Confirmation TTL must be greater than zero");
        }
    }

    public Map<String, Object> startReturn(
            long sessionId,
            String sessionToken,
            ReturnRequest request) {

        if (sessionId <= 0
                || sessionToken == null
                || sessionToken.isBlank()
                || request == null
                || request.getAuthId() == null
                || request.getAuthId() <= 0
                || request.getIdempotencyKey() == null
                || request.getIdempotencyKey().isBlank()
                || request.getIdempotencyKey().length() > 100) {

            throw new IllegalArgumentException(
                    "Invalid return confirmation input");
        }

        String remarks = DecisionRemarks.normalize(request.getRemarks());
        Timestamp expiresAt = Timestamp.from(
                Instant.now().plusSeconds(confirmationTtlSeconds));

        try {
            return transactionService.initialize(
                    sessionId,
                    sessionToken,
                    request.getAuthId(),
                    request.getIdempotencyKey(),
                    remarks,
                    expiresAt);

        } catch (DuplicateKeyException duplicate) {
            // Do not silently treat a duplicate key as a successful
            // retry unless the existing return request is validated.
            throw duplicate;
        }
    }
}
