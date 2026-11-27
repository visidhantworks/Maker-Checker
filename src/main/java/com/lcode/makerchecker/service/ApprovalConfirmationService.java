package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.ApproveRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;

@Service
public class ApprovalConfirmationService {

    private final ApprovalConfirmationTransactionService transactionService;
    private final long confirmationTtlSeconds;

    public ApprovalConfirmationService(
            ApprovalConfirmationTransactionService transactionService,
            @Value("${makerchecker.confirmation.ttl-seconds:300}")
            long confirmationTtlSeconds) {

        this.transactionService = transactionService;
        this.confirmationTtlSeconds = confirmationTtlSeconds;

        if (confirmationTtlSeconds <= 0) {
            throw new IllegalArgumentException(
                    "Confirmation TTL must be greater than zero");
        }
    }

    public Map<String, Object> startApproval(
            long sessionId,
            String sessionToken,
            ApproveRequest request) {

        if (sessionId <= 0
                || sessionToken == null || sessionToken.isBlank()
                || request == null
                || request.getAuthId() == null || request.getAuthId() <= 0
                || request.getIdempotencyKey() == null
                || request.getIdempotencyKey().isBlank()
                || request.getIdempotencyKey().length() > 100) {
            throw new IllegalArgumentException(
                    "Invalid approval confirmation input");
        }

        Timestamp expiresAt = Timestamp.from(
                Instant.now().plusSeconds(confirmationTtlSeconds));

        try {
            return transactionService.initialize(
                    sessionId,
                    sessionToken,
                    request.getAuthId(),
                    request.getIdempotencyKey(),
                    expiresAt);
        } catch (DuplicateKeyException duplicate) {
            Map<String, Object> existing = transactionService.findExisting(
                    sessionId,
                    sessionToken,
                    request.getAuthId(),
                    request.getIdempotencyKey());

            if (existing.isEmpty()) {
                throw duplicate;
            }

            return existing;
        }
    }
}
