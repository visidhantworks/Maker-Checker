
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.StartResubmitRequest;
import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import com.lcode.makerchecker.repository.ResubmitConfirmationRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

@Service
public class ResubmitConfirmationTransactionService {

    private static final String ACTION_RESUBMIT = "RESUBMIT";

    private final ResubmitConfirmationRepository resubmitRepository;
    private final ConfirmationRequestRepository confirmationRepository;
    private final TrustedContextTransactionService trustedContextService;

    public ResubmitConfirmationTransactionService(
            ResubmitConfirmationRepository resubmitRepository,
            ConfirmationRequestRepository confirmationRepository,
            TrustedContextTransactionService trustedContextService) {

        this.resubmitRepository = resubmitRepository;
        this.confirmationRepository = confirmationRepository;
        this.trustedContextService = trustedContextService;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> initialize(
            long sessionId,
            String sessionToken,
            StartResubmitRequest request,
            Timestamp expiresAt) {

        if (sessionId <= 0) {
            throw new IllegalArgumentException(
                    "Session ID must be positive");
        }

        if (sessionToken == null || sessionToken.isBlank()) {
            throw new IllegalArgumentException(
                    "Session token is required");
        }

        if (request == null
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

        if (request.getBusinessRef() != null
                && !request.getBusinessRef().isBlank()) {
            throw new ResubmitPolicyException(ResubmitPolicyException.Reason.REFERENCE_NOT_EDITABLE);
        }

        String remarks = ResubmitRemarks.normalize(request.getRemarks());

        if (expiresAt == null
                || !expiresAt.toInstant().isAfter(Instant.now())) {
            throw new IllegalArgumentException(
                    "Confirmation expiry must be in the future");
        }

        boolean established = false;

        try {
            // Establish identity from the trusted session, never
            // from user-supplied maker or entity identifiers.
            trustedContextService.establish(sessionId, sessionToken);
            established = true;

            Map<String, Object> identity =
                    confirmationRepository.readTrustedIdentity();

            String userId = (String) identity.get("ACTOR_ID");
            Object trustedSession = identity.get("SESSION_ID");
            Object entityValue = identity.get("ENTITY_ID");

            if (userId == null
                    || userId.isBlank()
                    || trustedSession == null
                    || Long.parseLong(trustedSession.toString())
                            != sessionId
                    || entityValue == null) {
                throw new SecurityException(
                        "Trusted session identity does not match the request");
            }

            // Locks the authorization and verifies status Q,
            // original maker ownership and entity scope.
            Map<String, Object> authorization =
                    resubmitRepository.findReturnedAuthorizationForResubmit(
                            request.getAuthId());

            long authId =
                    ((Number) authorization.get("AUTH_ID")).longValue();

            long iterationId =
                    ((Number) authorization.get("ITERATION_ID")).longValue();

            long serviceId =
                    ((Number) authorization.get("SERVICE_ID")).longValue();

            BigDecimal currentAmount =
                    (BigDecimal) authorization.get("AMOUNT");

            BigDecimal requestedAmount =
                    request.getAmount().stripTrailingZeros();

            if (authId <= 0
                    || iterationId <= 0
                    || serviceId <= 0
                    || currentAmount == null
                    || currentAmount.signum() < 0) {
                throw new IllegalStateException(
                        "Authorization data is invalid for resubmission");
            }

            if (!"Y".equals(authorization.get("SERVICE_ACTIVE")) || !"Y".equals(authorization.get("AUTH_REQUIRED"))) {
                throw new ResubmitPolicyException(ResubmitPolicyException.Reason.SERVICE_UNAVAILABLE);
            }
            if (requestedAmount.signum() == 0 && "Y".equals(authorization.get("FINANCIAL_FLAG"))) {
                throw new ResubmitPolicyException(ResubmitPolicyException.Reason.INVALID_AMOUNT);
            }
            if (requestedAmount.compareTo(currentAmount) != 0 && !"Y".equals(authorization.get("AMOUNT_EDITABLE"))) {
                throw new ResubmitPolicyException(ResubmitPolicyException.Reason.AMOUNT_NOT_EDITABLE);
            }

            // A resubmit confirmation is tied to this authorization,
            // current iteration and proposed amount.
            String requestKey = requestFingerprint(
                    authId, iterationId, requestedAmount, remarks);

            List<Map<String, Object>> existingRows =
                    confirmationRepository.findByIdempotencyKeyForUpdate(
                            request.getIdempotencyKey());

            if (!existingRows.isEmpty()) {
                return validateExisting(
                        existingRows.get(0),
                        sessionId,
                        userId,
                        serviceId,
                        authId,
                        iterationId,
                        requestedAmount,
                        requestKey);
            }

            long confirmId = confirmationRepository.insertStageZero(
                    sessionId,
                    userId,
                    serviceId,
                    requestKey,
                    requestedAmount,
                    ACTION_RESUBMIT,
                    request.getIdempotencyKey(),
                    expiresAt,
                    authId,
                    iterationId,
                    remarks);

            return Map.of(
                    "confirmId", confirmId,
                    "authId", authId,
                    "iterationId", iterationId,
                    "currentStage", 0,
                    "status", "IN_PROGRESS",
                    "message", "Resubmit confirmation initialized");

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
            long serviceId,
            long authId,
            long iterationId,
            BigDecimal requestedAmount,
            String requestKey) {

        Object storedSession = row.get("SESSION_ID");
        Object storedUser = row.get("USER_ID");
        Object storedService = row.get("SERVICE_ID");
        Object storedAction = row.get("ACTION_CODE");
        Object storedKey = row.get("REQUEST_KEY");
        Object storedAuth = row.get("RELATED_AUTH_ID");
        Object storedIteration = row.get("RELATED_ITERATION_ID");
        Object storedAmount = row.get("REQUEST_AMOUNT");
        Object storedExpiry = row.get("EXPIRES_AT");

        if (storedSession == null
                || ((Number) storedSession).longValue() != sessionId
                || !userId.equals(storedUser)
                || storedService == null
                || ((Number) storedService).longValue() != serviceId
                || !ACTION_RESUBMIT.equals(storedAction)
                || !requestKey.equals(storedKey)
                || storedAuth == null
                || ((Number) storedAuth).longValue() != authId
                || storedIteration == null
                || ((Number) storedIteration).longValue() != iterationId
                || !(storedAmount instanceof BigDecimal amount)
                || amount.compareTo(requestedAmount) != 0) {
            throw new IllegalArgumentException(
                    "Idempotency key was already used for a different request");
        }

        if (!(storedExpiry instanceof Timestamp expiry)
                || !expiry.toInstant().isAfter(Instant.now())) {
            throw new IllegalStateException(
                    "Confirmation expired; use a new idempotency key");
        }

        return Map.of(
                "confirmId",
                ((Number) row.get("CONFIRM_ID")).longValue(),
                "authId", authId,
                "iterationId", iterationId,
                "currentStage",
                ((Number) row.get("CURRENT_STAGE")).intValue(),
                "status", row.get("REQUEST_STATUS").toString(),
                "message", "Existing resubmit confirmation retrieved");
    }

    private String requestFingerprint(
            long authId,
            long iterationId,
            BigDecimal amount,
            String remarks) {

        String input = ACTION_RESUBMIT
                + "|" + authId
                + "|" + iterationId
                + "|" + amount.toPlainString()
                + "|" + remarks;

        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8));

            return HexFormat.of().formatHex(digest);

        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(
                    "SHA-256 is unavailable", ex);
        }
    }
}
