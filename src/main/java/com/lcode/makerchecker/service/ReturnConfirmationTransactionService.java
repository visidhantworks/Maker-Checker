
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import com.lcode.makerchecker.repository.ReturnConfirmationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

@Service
public class ReturnConfirmationTransactionService {

    private static final String ACTION_RETURN = "RETURN";

    private final ReturnConfirmationRepository returnRepository;
    private final ConfirmationRequestRepository confirmationRepository;
    private final TrustedContextTransactionService trustedContextService;

    public ReturnConfirmationTransactionService(
            ReturnConfirmationRepository returnRepository,
            ConfirmationRequestRepository confirmationRepository,
            TrustedContextTransactionService trustedContextService) {
        this.returnRepository = returnRepository;
        this.confirmationRepository = confirmationRepository;
        this.trustedContextService = trustedContextService;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> initialize(
            long sessionId,
            String sessionToken,
            long authId,
            String idempotencyKey,
            String remarks,
            Timestamp expiresAt) {

        if (sessionId <= 0 || authId <= 0) {
            throw new IllegalArgumentException(
                    "Session ID and authorization ID must be positive");
        }

        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException(
                    "Idempotency key is required");
        }

        if (expiresAt == null || !expiresAt.toInstant().isAfter(Instant.now())) {
            throw new IllegalArgumentException(
                    "Confirmation expiry must be in the future");
        }

        boolean established = false;

        try {
            trustedContextService.establish(sessionId, sessionToken);
            established = true;

            Map<String, Object> identity =
                    confirmationRepository.readTrustedIdentity();

            String userId = (String) identity.get("ACTOR_ID");
            Object trustedSession = identity.get("SESSION_ID");
            Object entityValue = identity.get("ENTITY_ID");

            if (userId == null || userId.isBlank()
                    || trustedSession == null
                    || Long.parseLong(trustedSession.toString()) != sessionId
                    || entityValue == null) {
                throw new SecurityException(
                        "Trusted session identity does not match the request");
            }

            // Lock and validate the current authorization before
            // accepting or reusing a return confirmation.
            Map<String, Object> authorization =
                    returnRepository.findActionableAuthorizationForReturn(authId);

            long iterationId =
                    ((Number) authorization.get("ITERATION_ID")).longValue();

            long serviceId =
                    ((Number) authorization.get("SERVICE_ID")).longValue();

            BigDecimal amount =
                    (BigDecimal) authorization.get("AMOUNT");

            if (iterationId <= 0 || serviceId <= 0
                    || amount == null || amount.signum() < 0) {
                throw new IllegalStateException(
                        "Authorization data is invalid for return confirmation");
            }

            String requestKey = requestFingerprint(
                    authId, iterationId, remarks);

            List<Map<String, Object>> existingRows =
                    confirmationRepository.findByIdempotencyKeyForUpdate(
                            idempotencyKey);

            if (!existingRows.isEmpty()) {
                return validateExisting(
                        existingRows.get(0),
                        sessionId,
                        userId,
                        requestKey,
                        authId,
                        iterationId,
                        remarks);
            }

            long confirmId = confirmationRepository.insertReturnStageZero(
                    sessionId,
                    userId,
                    serviceId,
                    requestKey,
                    amount,
                    idempotencyKey,
                    expiresAt,
                    authId,
                    iterationId,
                    remarks);

            return Map.of(
                    "confirmId", confirmId,
                    "authId", authId,
                    "currentStage", 0,
                    "status", "IN_PROGRESS",
                    "resultAuthId", "",
                    "message", "Return confirmation initialized");

        } finally {
            if (established) {
                trustedContextService.clear();
            }
        }
    }

    private Map<String, Object> validateExisting(
            Map<String, Object> row,
            long sessionId,
            String userId,
            String requestKey,
            long authId,
            long iterationId,
            String remarks) {

        Object storedSession = row.get("SESSION_ID");
        Object storedUser = row.get("USER_ID");
        Object storedAction = row.get("ACTION_CODE");
        Object storedKey = row.get("REQUEST_KEY");
        Object storedAuthId = row.get("RELATED_AUTH_ID");
        Object storedIterationId = row.get("RELATED_ITERATION_ID");
        Object storedRemarks = row.get("RETURN_REMARKS");

        if (storedSession == null
                || ((Number) storedSession).longValue() != sessionId
                || !userId.equals(storedUser)
                || !ACTION_RETURN.equals(storedAction)
                || !requestKey.equals(storedKey)
                || storedAuthId == null
                || ((Number) storedAuthId).longValue() != authId
                || storedIterationId == null
                || ((Number) storedIterationId).longValue() != iterationId
                || !remarks.equals(storedRemarks)) {
            throw new IllegalArgumentException(
                    "Idempotency key was already used for a different return request");
        }

        Object expiryValue = row.get("EXPIRES_AT");

        if (!(expiryValue instanceof Timestamp expiresAt)
                || !expiresAt.toInstant().isAfter(Instant.now())) {
            throw new IllegalStateException(
                    "Confirmation expired; use a new idempotency key");
        }

        Object resultValue = row.get("RESULT_AUTH_ID");
        Object resultAuthId =
                resultValue == null ? "" : resultValue.toString();

        return Map.of(
                "confirmId",
                ((Number) row.get("CONFIRM_ID")).longValue(),
                "authId", authId,
                "currentStage",
                ((Number) row.get("CURRENT_STAGE")).intValue(),
                "status", row.get("REQUEST_STATUS").toString(),
                "resultAuthId", resultAuthId,
                "message", "Existing return confirmation retrieved");
    }

    private String requestFingerprint(
            long authId,
            long iterationId,
            String remarks) {

        try {
            String fingerprintInput =
                    ACTION_RETURN + "|" + authId + "|" + iterationId + "|" + remarks;

            byte[] digest = java.security.MessageDigest
                    .getInstance("SHA-256")
                    .digest(fingerprintInput.getBytes(
                            java.nio.charset.StandardCharsets.UTF_8));

            return HexFormat.of().formatHex(digest);

        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(
                    "SHA-256 is unavailable", ex);
        }
    }
}
