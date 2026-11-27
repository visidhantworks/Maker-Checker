package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.ApprovalConfirmationRepository;
import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

@Service
public class ApprovalConfirmationTransactionService {

    private static final String ACTION_APPROVE = "APPROVE";

    private final ApprovalConfirmationRepository approvalRepository;
    private final ConfirmationRequestRepository confirmationRepository;
    private final TrustedContextTransactionService trustedContextService;

    public ApprovalConfirmationTransactionService(
            ApprovalConfirmationRepository approvalRepository,
            ConfirmationRequestRepository confirmationRepository,
            TrustedContextTransactionService trustedContextService) {
        this.approvalRepository = approvalRepository;
        this.confirmationRepository = confirmationRepository;
        this.trustedContextService = trustedContextService;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> initialize(
            long sessionId,
            String sessionToken,
            long authId,
            String idempotencyKey,
            Timestamp expiresAt) {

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

            String requestKey = requestFingerprint(authId);

            List<Map<String, Object>> existingRows =
                    confirmationRepository.findByIdempotencyKeyForUpdate(
                            idempotencyKey);

            if (!existingRows.isEmpty()) {
                return validateExisting(
        existingRows.get(0),
        sessionId,
        userId,
        requestKey,
        authId);
            }

            Map<String, Object> authorization =
                    approvalRepository.findActionableAuthorizationForUpdate(
                            authId);
             

            String makerId = (String) authorization.get("CR_BY");

            if (userId.equals(makerId)) {
                throw new SecurityException(
                        "A maker cannot approve their own authorization");
            }

            long serviceId =
                    ((Number) authorization.get("SERVICE_ID")).longValue();

            BigDecimal amount =
                    (BigDecimal) authorization.get("AMOUNT");

            if (amount == null || amount.signum() < 0) {
                throw new IllegalStateException(
                        "Authorization amount is invalid");
            }
            long iterationId = ((Number) authorization.get("ITERATION_ID")).longValue();

                long confirmId = confirmationRepository.insertStageZero(
                        sessionId,
                        userId,
                        serviceId,
                        requestKey,
                        amount,
                        ACTION_APPROVE,
                        idempotencyKey,
                        expiresAt,
                        authId,
                        iterationId);
 
            return Map.of(
                    "confirmId", confirmId,
                    "authId", authId,
                    "currentStage", 0,
                    "status", "IN_PROGRESS",
                    "resultAuthId", "",
                    "message", "Approval confirmation initialized");

        } finally {
            if (established) {
                trustedContextService.clear();
            }
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> findExisting(
            long sessionId,
            String sessionToken,
            long authId,
            String idempotencyKey) {

        boolean established = false;

        try {
            trustedContextService.establish(sessionId, sessionToken);
            established = true;

            Map<String, Object> identity =
                    confirmationRepository.readTrustedIdentity();

            String userId = (String) identity.get("ACTOR_ID");
            Object trustedSession = identity.get("SESSION_ID");

            if (userId == null || trustedSession == null
                    || Long.parseLong(trustedSession.toString()) != sessionId) {
                throw new SecurityException(
                        "Trusted session identity does not match the request");
            }

            List<Map<String, Object>> rows =
                    confirmationRepository.findByIdempotencyKeyForUpdate(
                            idempotencyKey);

            if (rows.isEmpty()) {
                return Map.of();
            }
            return validateExisting(
        rows.get(0),
        sessionId,
        userId,
        requestFingerprint(authId),
        authId);

             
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
        long authId) {

        Object storedSession = row.get("SESSION_ID");
        Object storedUser = row.get("USER_ID");
        Object storedAction = row.get("ACTION_CODE");
        Object storedKey = row.get("REQUEST_KEY");
        Object storedAuthId = row.get("RELATED_AUTH_ID");
        Object storedIterationId = row.get("RELATED_ITERATION_ID");

        if (storedSession == null
                || ((Number) storedSession).longValue() != sessionId
                || !userId.equals(storedUser)
                || !ACTION_APPROVE.equals(storedAction)
                || !requestKey.equals(storedKey)
                || storedAuthId == null
                || ((Number) storedAuthId).longValue() != authId
                || storedIterationId == null
                || ((Number) storedIterationId).longValue() <= 0) {
                throw new IllegalArgumentException(
                        "Idempotency key was already used for a different request");
        }

        Object expiryValue = row.get("EXPIRES_AT");

        if (!(expiryValue instanceof Timestamp expiresAt)
                || !expiresAt.toInstant().isAfter(Instant.now())) {
                throw new IllegalStateException(
                        "Confirmation expired; use a new idempotency key");
        }

        Object resultValue = row.get("RESULT_AUTH_ID");
        Object resultAuthId = resultValue == null ? "" : resultValue.toString();

        return Map.of(
                "confirmId", ((Number) row.get("CONFIRM_ID")).longValue(),
                "authId", authId,
                "currentStage", ((Number) row.get("CURRENT_STAGE")).intValue(),
                "status", row.get("REQUEST_STATUS").toString(),
                "resultAuthId", resultAuthId,
                "message", "Existing approval confirmation retrieved");
        }
    private String requestFingerprint(long authId) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest((ACTION_APPROVE + "|" + authId)
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));

            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }
}
