package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.SubmitRequest;
import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import com.lcode.makerchecker.repository.EntityWorkflowConfigRepository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;

@Service
public class ConfirmationService {

    private static final String ACTION_SUBMIT = "SUBMIT";

     
    private final ConfirmationStageZeroTransactionService stageZeroService;
    private final long confirmationTtlSeconds;
    private final EntityWorkflowConfigRepository entityWorkflowConfigRepository;

    public ConfirmationService(
            EntityWorkflowConfigRepository entityWorkflowConfigRepository,
            ConfirmationRequestRepository confirmationRepository,
            ConfirmationStageZeroTransactionService stageZeroService,
            @Value("${makerchecker.confirmation.ttl-seconds:300}")
            long confirmationTtlSeconds) {

         
        this.stageZeroService = stageZeroService;
        this.confirmationTtlSeconds = confirmationTtlSeconds;
        this.entityWorkflowConfigRepository = entityWorkflowConfigRepository;

        if (confirmationTtlSeconds <= 0) {
            throw new IllegalArgumentException(
                    "Confirmation TTL must be greater than zero");
        }
    }
    public boolean isOtpRequired(
        long sessionId,
        String sessionToken,
        java.math.BigDecimal amount) {

    if (amount == null || amount.signum() < 0) {
        throw new IllegalArgumentException("Invalid transaction amount");
    }

    long trustedEntityId = stageZeroService.readTrustedEntityId(
            sessionId, sessionToken);

    java.math.BigDecimal threshold =
            entityWorkflowConfigRepository.findOtpAmountThreshold(trustedEntityId);

    return amount.compareTo(threshold) > 0 || entityWorkflowConfigRepository.isOtpForced(trustedEntityId);
        }
    public Map<String, Object> startSubmission(
            long sessionId,
            String sessionToken,
            SubmitRequest request) {

        validateRequest(request);

        String userId = stageZeroService.readTrustedUserId(
                sessionId, sessionToken);

        String requestFingerprint = fingerprint(request);
        String idempotencyKey = request.getIdempotencyKey();
        long serviceId = request.getServiceId();

        Map<String, Object> existing = findExisting(
                sessionId, sessionToken, idempotencyKey);

        if (!existing.isEmpty()) {
            return validateAndReturnExisting(
                    existing, sessionId, userId, serviceId, requestFingerprint);
        }

        Timestamp expiresAt = Timestamp.from(
                Instant.now().plusSeconds(confirmationTtlSeconds));

        try {
            long confirmationId = stageZeroService.insert(
                    sessionId,
                    sessionToken,
                    userId,
                    serviceId,
                    requestFingerprint,
                    request.getAmount(),
                    "SUBMIT",
                    idempotencyKey,
                    expiresAt);

            return Map.of(
                    "confirmId", confirmationId,
                    "currentStage", 0,
                    "status", "IN_PROGRESS",
                    "resultAuthId", "",
                    "message", "Confirmation initialized");
        } catch (DuplicateKeyException duplicate) {
            // The failed insert transaction has returned and rolled back.
            // Perform the recovery lookup in a fresh transaction.
            Map<String, Object> concurrent = findExisting(
                    sessionId, sessionToken, idempotencyKey);

            if (concurrent.isEmpty()) {
                throw duplicate;
            }

            return validateAndReturnExisting(
                    concurrent, sessionId, userId, serviceId, requestFingerprint);
        }
    }

    private Map<String, Object> findExisting(
            long sessionId,
            String sessionToken,
            String idempotencyKey) {

        return stageZeroService.findExisting(
                sessionId, sessionToken, idempotencyKey);
    }

    private Map<String, Object> validateAndReturnExisting(
            Map<String, Object> row,
            long sessionId,
            String userId,
            long serviceId,
            String requestFingerprint) {
                
        long storedSessionId =
                ((Number) row.get("SESSION_ID")).longValue();
        String storedUserId = (String) row.get("USER_ID");
        long storedServiceId =
                ((Number) row.get("SERVICE_ID")).longValue();
        String storedRequestKey = (String) row.get("REQUEST_KEY");
        String storedAction = (String) row.get("ACTION_CODE");

        if (storedSessionId != sessionId
                || !userId.equals(storedUserId)
                || storedServiceId != serviceId
                || !requestFingerprint.equals(storedRequestKey)
                || !ACTION_SUBMIT.equals(storedAction)) {
            throw new IllegalArgumentException(
                    "Idempotency key was already used for a different request");
        }

        Timestamp expiresAt = (Timestamp) row.get("EXPIRES_AT");

        if (expiresAt == null
                || !expiresAt.toInstant().isAfter(Instant.now())) {
            throw new IllegalStateException(
                    "Confirmation expired; use a new idempotency key");
        }

        Object resultAuthValue = row.get("RESULT_AUTH_ID");
        Object resultAuthId = resultAuthValue == null
                ? ""
                : resultAuthValue.toString();

        return Map.of(
                "confirmId", ((Number) row.get("CONFIRM_ID")).longValue(),
                "currentStage", ((Number) row.get("CURRENT_STAGE")).intValue(),
                "status", row.get("REQUEST_STATUS").toString(),
                "resultAuthId", resultAuthId,
                "message", "Existing confirmation retrieved");
    }

    private void validateRequest(SubmitRequest request) {
        if (request == null
                || request.getServiceId() == null
                || request.getServiceId() <= 0
                || request.getAccountId() == null
                || request.getAccountId() <= 0
                || request.getAmount() == null
                || request.getAmount().signum() < 0
                || request.getBusinessRef() == null
                || request.getBusinessRef().isBlank()
                || request.getIdempotencyKey() == null
                || request.getIdempotencyKey().isBlank()
                || request.getIdempotencyKey().length() > 100) {
            throw new IllegalArgumentException("Invalid submission input");
        }
    }

    private String fingerprint(SubmitRequest request) {
        String canonical = request.getServiceId() + "|"
                + request.getAccountId() + "|"
                + request.getBusinessRef().trim() + "|"
                + request.getAmount().stripTrailingZeros().toPlainString();

        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));

            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }
}
