
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.validation.DecisionRemarks;

import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import com.lcode.makerchecker.repository.RejectConfirmationRepository;
import com.lcode.makerchecker.repository.RejectWorkflowRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.lcode.makerchecker.service.TpinVerificationTransactionService.VerificationResult;

@Service
public class RejectConfirmationStageTwoTransactionService {

    private static final String ACTION_CODE = "REJECT";
    private static final String NOTIFICATION_EVENT = "REQUEST_REJECTED";

    private final ConfirmationRequestRepository confirmationRepository;
    private final RejectConfirmationRepository rejectRepository;
    private final RejectWorkflowRepository rejectWorkflowRepository;
    private final TrustedContextTransactionService trustedContextService;
    private final PinProofTransactionService tpinVerificationService;
    private final JdbcTemplate jdbcTemplate;

    public RejectConfirmationStageTwoTransactionService(
            ConfirmationRequestRepository confirmationRepository,
            RejectConfirmationRepository rejectRepository,
            RejectWorkflowRepository rejectWorkflowRepository,
            TrustedContextTransactionService trustedContextService,
            PinProofTransactionService tpinVerificationService,
            JdbcTemplate jdbcTemplate) {

        this.confirmationRepository = confirmationRepository;
        this.rejectRepository = rejectRepository;
        this.rejectWorkflowRepository = rejectWorkflowRepository;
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
                    "Invalid Reject Stage 2 request");
        }

        boolean established = false;

        try {
            trustedContextService.establish(sessionId, sessionToken);
            established = true;

            Map<String, Object> identity =
                    confirmationRepository.readTrustedIdentity();

            String trustedUserId = (String) identity.get("ACTOR_ID");
            Object trustedSessionValue = identity.get("SESSION_ID");
            Object trustedEntityValue = identity.get("ENTITY_ID");

            boolean sessionMatches = false;

            if (trustedSessionValue != null) {
                try {
                    sessionMatches =
                            Long.parseLong(trustedSessionValue.toString()) == sessionId;
                } catch (NumberFormatException ignored) {
                    sessionMatches = false;
                }
            }

            if (trustedUserId == null
                    || trustedUserId.isBlank()
                    || !sessionMatches
                    || trustedEntityValue == null
                    || trustedEntityValue.toString().isBlank()) {

                throw new SecurityException(
                        "Trusted session identity does not match the request");
            }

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

            String idempotencyKey =
                    (String) confirmation.get("IDEMPOTENCY_KEY");

            if (idempotencyKey == null || idempotencyKey.isBlank()) {
                throw new IllegalStateException(
                        "Reject idempotency key is missing");
            }

            String remarks = DecisionRemarks.normalize((String) confirmation.get("RETURN_REMARKS"));

            /*
             * Lock and validate the current actionable authorization.
             */
            Map<String, Object> authorization =
                    rejectRepository.findActionableAuthorizationForReject(
                            authId);

            long currentIterationId = requiredPositiveLong(
                    authorization.get("ITERATION_ID"),
                    "Current iteration ID is invalid");

            if (currentIterationId != storedIterationId) {
                throw new CheckerActionUnavailableException();
            }

            long authorizationServiceId = requiredPositiveLong(
                    authorization.get("SERVICE_ID"),
                    "Authorization service ID is invalid");

            long confirmationServiceId = requiredPositiveLong(
                    confirmation.get("SERVICE_ID"),
                    "Confirmation service ID is invalid");

            if (authorizationServiceId != confirmationServiceId) {
                throw new SecurityException(
                        "Confirmation service does not match authorization");
            }

            Object authorizationAmountValue = authorization.get("AMOUNT");
            Object confirmationAmountValue = confirmation.get("REQUEST_AMOUNT");

            if (!(authorizationAmountValue instanceof BigDecimal authorizationAmount)
                    || !(confirmationAmountValue instanceof BigDecimal confirmationAmount)
                    || authorizationAmount.compareTo(confirmationAmount) != 0) {

                throw new SecurityException(
                        "Confirmation amount does not match authorization");
            }

            /*
             * Return normally on TPIN failures so failure counters and
             * any lockout/session termination can commit.
             */
            VerificationResult tpinResult =
                    tpinVerificationService.revalidate(
                            pinAuthorization, trustedUserId, sessionId, confirmId, "REJECT");

            if (tpinResult != VerificationResult.VERIFIED) {
                return result(
                        false,
                        confirmId,
                        1,
                        tpinResult.name(),
                        tpinMessage(tpinResult));
            }

            int advanced = confirmationRepository.advanceStage(
                    confirmId, 1, 2);

            if (advanced != 1) {
                throw new IllegalStateException(
                        "Reject confirmation could not advance to Stage 2");
            }

            String makerId = (String) authorization.get("CR_BY");

            if (makerId == null || makerId.isBlank()) {
                throw new IllegalStateException(
                        "Request maker could not be identified");
            }

            /*
             * Oracle performs the authoritative rejection:
             * authorization status, queue, action history and audit.
             */
            rejectWorkflowRepository.rejectRequest(
                    sessionId,
                    authId,
                    remarks,
                    idempotencyKey);

            /*
             * Create notification records using configured templates.
             * Both records are in the same transaction as the rejection.
             */
            insertMakerNotifications(authId, makerId);

            int completed = confirmationRepository.complete(
                    confirmId, authId, 2);

            if (completed != 1) {
                throw new IllegalStateException(
                        "Reject confirmation could not be completed");
            }

            return result(
                    true,
                    confirmId,
                    2,
                    "REJECT_COMPLETED",
                    "Request rejected successfully.");

        } finally {
            if (established) {
                trustedContextService.clear();
            }
        }
    }

    private void insertMakerNotifications(long authId, String makerId) {

        for (String channel : List.of("IN_APP", "PUSH")) {
            jdbcTemplate.update("""
                    INSERT INTO NOTIFICATION (
                        AUTH_ID,
                        RECIPIENT_ID,
                        EVENT_TYPE,
                        DELIVERY_STATUS,
                        CHANNEL
                    )
                    VALUES (?, ?, ?, 'PENDING', ?)
                    """,
                    authId,
                    makerId,
                    NOTIFICATION_EVENT,
                    channel);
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
                || !(userValue instanceof String storedUserId)
                || !(stageValue instanceof Number)
                || !(expiryValue instanceof Timestamp expiresAt)) {

            throw new IllegalStateException(
                    "Reject confirmation contains invalid state data");
        }

        if (((Number) confirmValue).longValue() != confirmId
                || ((Number) sessionValue).longValue() != sessionId
                || !trustedUserId.equals(storedUserId)) {

            throw new SecurityException(
                    "Reject confirmation does not belong to the trusted user and session");
        }

        if (!ACTION_CODE.equals(confirmation.get("ACTION_CODE"))) {
            throw new IllegalStateException(
                    "Confirmation action is not Reject");
        }

        if (((Number) stageValue).intValue() != 1
                || !"IN_PROGRESS".equals(
                        String.valueOf(confirmation.get("REQUEST_STATUS")))) {

            throw new IllegalStateException(
                    "Reject confirmation is not awaiting Stage 2");
        }

        if (!expiresAt.toInstant().isAfter(Instant.now())) {
            throw new IllegalStateException(
                    "Reject confirmation has expired");
        }
    }

    private long requiredPositiveLong(Object value, String message) {
        if (!(value instanceof Number number)
                || number.longValue() <= 0) {
            throw new IllegalStateException(message);
        }

        return number.longValue();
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
