
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import com.lcode.makerchecker.repository.ResubmitConfirmationRepository;
import com.lcode.makerchecker.repository.ResubmitWorkflowRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static com.lcode.makerchecker.service.TpinVerificationTransactionService.VerificationResult;

@Service
public class ResubmitConfirmationStageTwoTransactionService {

    private static final String ACTION_RESUBMIT = "RESUBMIT";

    private final ConfirmationRequestRepository confirmationRepository;
    private final ResubmitConfirmationRepository resubmitRepository;
    private final ResubmitWorkflowRepository resubmitWorkflowRepository;
    private final TrustedContextTransactionService trustedContextService;
    private final PinProofTransactionService tpinVerificationService;
    private final JdbcTemplate jdbcTemplate;

    public ResubmitConfirmationStageTwoTransactionService(
            ConfirmationRequestRepository confirmationRepository,
            ResubmitConfirmationRepository resubmitRepository,
            ResubmitWorkflowRepository resubmitWorkflowRepository,
            TrustedContextTransactionService trustedContextService,
            PinProofTransactionService tpinVerificationService,
            JdbcTemplate jdbcTemplate) {

        this.confirmationRepository = confirmationRepository;
        this.resubmitRepository = resubmitRepository;
        this.resubmitWorkflowRepository = resubmitWorkflowRepository;
        this.trustedContextService = trustedContextService;
        this.tpinVerificationService = tpinVerificationService;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> execute(
            long confirmId,
            long sessionId,
            String sessionToken,
            PinAuthorization pinAuthorization) {

        if (confirmId <= 0
                || sessionId <= 0
                || sessionToken == null
                || sessionToken.isBlank()
                || pinAuthorization == null) {
            throw new IllegalArgumentException(
                    "Invalid Resubmit Stage 2 request");
        }

        boolean established = false;

        try {
            trustedContextService.establish(sessionId, sessionToken);
            established = true;

            Map<String, Object> identity =
                    confirmationRepository.readTrustedIdentity();

            String trustedUserId = (String) identity.get("ACTOR_ID");
            Object trustedSession = identity.get("SESSION_ID");
            Object trustedEntity = identity.get("ENTITY_ID");

            if (trustedUserId == null
                    || trustedUserId.isBlank()
                    || trustedSession == null
                    || Long.parseLong(trustedSession.toString()) != sessionId
                    || trustedEntity == null
                    || trustedEntity.toString().isBlank()) {
                throw new SecurityException(
                        "Trusted session identity does not match the request");
            }

            // Serialize requests using this confirmation.
            Map<String, Object> confirmation =
                    confirmationRepository.findByConfirmationIdForUpdate(
                            confirmId);

            validateConfirmation(
                    confirmation, confirmId, sessionId, trustedUserId);

            long authId = requiredPositiveLong(
                    confirmation.get("RELATED_AUTH_ID"),
                    "Stored authorization ID is invalid");

            long storedIterationId = requiredPositiveLong(
                    confirmation.get("RELATED_ITERATION_ID"),
                    "Stored iteration ID is invalid");

            long serviceId = requiredPositiveLong(
                    confirmation.get("SERVICE_ID"),
                    "Confirmation service ID is invalid");

            BigDecimal amount = requireNonnegativeAmount(
                    confirmation.get("REQUEST_AMOUNT"));

            String remarks = ResubmitRemarks.normalize((String) confirmation.get("RETURN_REMARKS"));

            String idempotencyKey =
                    (String) confirmation.get("IDEMPOTENCY_KEY");

            if (idempotencyKey == null || idempotencyKey.isBlank()) {
                throw new IllegalStateException(
                        "Resubmit idempotency key is missing");
            }

            // Lock the returned request and verify maker/entity/status.
            Map<String, Object> authorization =
                    resubmitRepository.findReturnedAuthorizationForResubmit(
                            authId);

            long currentIterationId = requiredPositiveLong(
                    authorization.get("ITERATION_ID"),
                    "Current iteration ID is invalid");

            long authorizationServiceId = requiredPositiveLong(
                    authorization.get("SERVICE_ID"),
                    "Authorization service ID is invalid");

            if (currentIterationId != storedIterationId) {
                throw new IllegalStateException(
                        "Resubmit confirmation refers to a stale iteration");
            }

            if (authorizationServiceId != serviceId) {
                throw new SecurityException(
                        "Confirmation service does not match authorization");
            }

            // TPIN failures return normally so security counters can commit.
            VerificationResult tpinResult =
                    tpinVerificationService.revalidate(
                            pinAuthorization, trustedUserId, sessionId, confirmId, "RESUBMIT");

            if (tpinResult != VerificationResult.VERIFIED) {
                return result(
                        false,
                        confirmId,
                        1,
                        tpinResult.name(),
                        tpinMessage(tpinResult));
            }

            // Stage transition and all workflow writes share this transaction.
            int advanced = confirmationRepository.advanceStage(
                    confirmId, 1, 2);

            if (advanced != 1) {
                throw new IllegalStateException(
                        "Resubmit confirmation could not advance to Stage 2");
            }

            // The request continues to refer to the original business record or whole file.
            resubmitWorkflowRepository.resubmitRequest(
                    sessionId,
                    authId,
                    null,
                    amount,
                    idempotencyKey);

            // Oracle has now created the new iteration.
            Long newIterationId = jdbcTemplate.queryForObject("""
                    SELECT i.ITERATION_ID
                    FROM CORPAUTH_ITERATION i
                    JOIN CORPAUTH ca
                      ON ca.AUTH_ID = i.AUTH_ID
                     AND ca.ITER_SL = i.ITERATION_NO
                    WHERE ca.AUTH_ID = ?
                      AND ca.AUTH_STATUS = 'P'
                    """, Long.class, authId);

            if (newIterationId == null || newIterationId <= 0) {
                throw new IllegalStateException(
                        "New resubmission iteration could not be identified");
            }

            String channel = jdbcTemplate.queryForObject("""
                    SELECT CHANNEL
                    FROM USER_SESSION
                    WHERE SESSION_ID = ?
                      AND USER_ID = ?
                      AND SESSION_STATUS = 'ACTIVE'
                    """, String.class, sessionId, trustedUserId);

            String sessionHash = jdbcTemplate.queryForObject("""
                    SELECT SESSION_ID_HASH
                    FROM USER_SESSION
                    WHERE SESSION_ID = ?
                      AND USER_ID = ?
                    """, String.class, sessionId, trustedUserId);

            if (channel == null || sessionHash == null) {
                throw new IllegalStateException(
                        "Validated session metadata could not be loaded");
            }

            // The resubmit conversation belongs to the NEW iteration.
            jdbcTemplate.update("""
                    INSERT INTO CORPAUTH_CHAT (
                        ITERATION_ID,
                        SENDER_ID,
                        MESSAGE_TYPE,
                        MESSAGE_TEXT,
                        REQ_FROM,
                        SESSION_ID_HASH
                    )
                    VALUES (?, ?, 'RESUBMIT', ?, ?, ?)
                    """,
                    newIterationId,
                    trustedUserId,
                    remarks,
                    channel,
                    sessionHash);

            // Notify the checker assignments created by the Oracle procedure.
            int notifications = jdbcTemplate.update("""
                    INSERT INTO NOTIFICATION (
                        AUTH_ID,
                        RECIPIENT_ID,
                        EVENT_TYPE,
                        DELIVERY_STATUS,
                        CHANNEL
                    )
                    SELECT DISTINCT
                        ?,
                        q.CHECKER_ID,
                        'RESUBMITTED',
                        'PENDING',
                        'IN_APP'
                    FROM CORPAUTHQ q
                    WHERE q.ITERATION_ID = ?
                      AND q.QUEUE_STATUS = 'P'
                    """,
                    authId,
                    newIterationId);

            if (notifications <= 0) {
                throw new IllegalStateException(
                        "No checker notifications were created");
            }

            int completed = confirmationRepository.complete(
                    confirmId, authId, 2);

            if (completed != 1) {
                throw new IllegalStateException(
                        "Resubmit confirmation could not be completed");
            }

            return result(
                    true,
                    confirmId,
                    2,
                    "RESUBMIT_COMPLETED",
                    "Request resubmitted successfully and routed for checker review.");

        } finally {
            if (established) {
                trustedContextService.clear();
            }
        }
    }

    private void validateConfirmation(
            Map<String, Object> confirmation,
            long confirmId,
            long sessionId,
            String trustedUserId) {

        Object confirmValue = confirmation.get("CONFIRM_ID");
        Object sessionValue = confirmation.get("SESSION_ID");
        Object userValue = confirmation.get("USER_ID");
        Object stageValue = confirmation.get("CURRENT_STAGE");
        Object expiryValue = confirmation.get("EXPIRES_AT");

        if (!(confirmValue instanceof Number)
                || !(sessionValue instanceof Number)
                || !(userValue instanceof String storedUser)
                || !(stageValue instanceof Number)
                || !(expiryValue instanceof Timestamp expiresAt)) {
            throw new IllegalStateException(
                    "Resubmit confirmation contains invalid state data");
        }

        if (((Number) confirmValue).longValue() != confirmId
                || ((Number) sessionValue).longValue() != sessionId
                || !trustedUserId.equals(storedUser)) {
            throw new SecurityException(
                    "Confirmation does not belong to this user and session");
        }

        if (!ACTION_RESUBMIT.equals(confirmation.get("ACTION_CODE"))) {
            throw new IllegalStateException(
                    "Confirmation is not a Resubmit confirmation");
        }

        if (((Number) stageValue).intValue() != 1
                || !"IN_PROGRESS".equals(
                        String.valueOf(confirmation.get("REQUEST_STATUS")))) {
            throw new IllegalStateException(
                    "Resubmit confirmation is not awaiting Stage 2");
        }

        if (!expiresAt.toInstant().isAfter(Instant.now())) {
            throw new IllegalStateException(
                    "Resubmit confirmation has expired");
        }
    }

    private long requiredPositiveLong(Object value, String message) {
        if (!(value instanceof Number number) || number.longValue() <= 0) {
            throw new IllegalStateException(message);
        }
        return number.longValue();
    }

    private BigDecimal requireNonnegativeAmount(Object value) {
        if (!(value instanceof BigDecimal amount) || amount.signum() < 0) {
            throw new IllegalStateException(
                    "Stored resubmit amount is invalid");
        }
        return amount;
    }

    private String tpinMessage(VerificationResult result) {
        return switch (result) {
            case INVALID_TPIN -> "Invalid TPIN";
            case LOCKED_OUT ->
                    "TPIN verification is unavailable; the account has been locked";
            case UNAVAILABLE ->
                    "TPIN verification is currently unavailable";
            case UNKNOWN_USER -> "TPIN verification failed";
            case VERIFIED -> "TPIN verified";
        };
    }

    private Map<String, Object> result(
            boolean successful,
            long confirmId,
            int currentStage,
            String code,
            String message) {

        Map<String, Object> response = new HashMap<>();
        response.put("successful", successful);
        response.put("confirmId", confirmId);
        response.put("currentStage", currentStage);
        response.put("code", code);
        response.put("message", message);
        return Collections.unmodifiableMap(response);
    }
}
