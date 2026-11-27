
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.ApprovalConfirmationRepository;
import com.lcode.makerchecker.repository.ApprovalWorkflowRepository;
import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import org.springframework.dao.PessimisticLockingFailureException;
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
public class ApprovalConfirmationStageTwoTransactionService {

    private final ConfirmationRequestRepository confirmationRepository;
    private final ApprovalConfirmationRepository approvalRepository;
    private final ApprovalWorkflowRepository approvalWorkflowRepository;
    private final TrustedContextTransactionService trustedContextService;
    private final PinProofTransactionService tpinVerificationService;

    public ApprovalConfirmationStageTwoTransactionService(
            ConfirmationRequestRepository confirmationRepository,
            ApprovalConfirmationRepository approvalRepository,
            ApprovalWorkflowRepository approvalWorkflowRepository,
            TrustedContextTransactionService trustedContextService,
            PinProofTransactionService tpinVerificationService) {

        this.confirmationRepository = confirmationRepository;
        this.approvalRepository = approvalRepository;
        this.approvalWorkflowRepository = approvalWorkflowRepository;
        this.trustedContextService = trustedContextService;
        this.tpinVerificationService = tpinVerificationService;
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
                    "Invalid approval Stage 2 request");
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

            if (trustedUserId == null
                    || trustedUserId.isBlank()
                    || trustedSessionValue == null
                    || !matchesSessionId(trustedSessionValue, sessionId)
                    || trustedEntityValue == null) {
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
                    "Stored authorization iteration ID is invalid");

            String idempotencyKey =
                    (String) confirmation.get("IDEMPOTENCY_KEY");

            if (idempotencyKey == null || idempotencyKey.isBlank()) {
                throw new IllegalStateException(
                        "Approval idempotency key is missing");
            }

            // Lock and validate the currently actionable authorization.
            Map<String, Object> authorization =
                    approvalRepository.findActionableAuthorizationForUpdate(
                            authId);

            long currentIterationId = requiredPositiveLong(
                    authorization.get("ITERATION_ID"),
                    "Current authorization iteration is invalid");

            if (currentIterationId != storedIterationId) {
                throw new IllegalStateException(
                        "Approval confirmation refers to a stale iteration");
            }

            long authorizationServiceId = requiredPositiveLong(
                    authorization.get("SERVICE_ID"),
                    "Authorization service ID is invalid");

            long confirmationServiceId = requiredPositiveLong(
                    confirmation.get("SERVICE_ID"),
                    "Confirmation service ID is invalid");

            if (authorizationServiceId != confirmationServiceId) {
                throw new SecurityException(
                        "Confirmation service does not match the authorization");
            }

            Object authorizationAmountValue = authorization.get("AMOUNT");
            Object confirmationAmountValue = confirmation.get("REQUEST_AMOUNT");

            if (!(authorizationAmountValue instanceof BigDecimal authorizationAmount)
                    || !(confirmationAmountValue instanceof BigDecimal confirmationAmount)
                    || authorizationAmount.compareTo(confirmationAmount) != 0) {
                throw new SecurityException(
                        "Confirmation amount does not match the authorization");
            }

            // Return normally on recorded TPIN failures so the failure counter
            // and any lockout/session termination can commit.
            VerificationResult tpinResult =
                    tpinVerificationService.revalidate(
                            pinAuthorization, trustedUserId, sessionId, confirmId, "APPROVE");

            if (tpinResult != VerificationResult.VERIFIED) {
                return result(
                        false,
                        confirmId,
                        1,
                        tpinResult.name(),
                        tpinMessage(tpinResult));
            }

            // Advance the confirmation before executing the operation.
            // Both changes are in this transaction, so an approval failure
            // rolls the stage transition back as well.
            int advanced = confirmationRepository.advanceStage(
                    confirmId, 1, 2);

            if (advanced != 1) {
                throw new IllegalStateException(
                        "Approval confirmation could not advance to Stage 2");
            }

            // The Oracle package performs the authoritative approval updates.
            approvalWorkflowRepository.approveRequest(
                    sessionId, authId, idempotencyKey);

            int completed = confirmationRepository.complete(
                    confirmId, authId, 2);

            if (completed != 1) {
                throw new IllegalStateException(
                        "Approval confirmation could not be completed");
            }

            return result(
                    true,
                    confirmId,
                    2,
                    "APPROVAL_COMPLETED",
                    "Approval operation completed successfully");

        } catch (PessimisticLockingFailureException exception) {
            return result(
                    false,
                    confirmId,
                    1,
                    "RETRY_REQUIRED",
                    "This request is being updated by another checker. Reload and try again.");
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
                || !(userValue instanceof String storedUserId)
                || !(stageValue instanceof Number)
                || !(expiryValue instanceof Timestamp expiresAt)) {
            throw new IllegalStateException(
                    "Approval confirmation contains invalid state data");
        }

        String actionCode =
                String.valueOf(confirmation.get("ACTION_CODE"));
        String status =
                String.valueOf(confirmation.get("REQUEST_STATUS"));

        if (((Number) confirmValue).longValue() != confirmId
                || ((Number) sessionValue).longValue() != sessionId
                || !trustedUserId.equals(storedUserId)) {
            throw new SecurityException(
                    "Approval confirmation does not belong to the trusted user and session");
        }

        if (!"APPROVE".equals(actionCode)) {
            throw new IllegalStateException(
                    "Confirmation action is not an approval");
        }

        if (((Number) stageValue).intValue() != 1
                || !"IN_PROGRESS".equals(status)) {
            throw new IllegalStateException(
                    "Approval confirmation is not awaiting Stage 2");
        }

        if (!expiresAt.toInstant().isAfter(Instant.now())) {
            throw new IllegalStateException(
                    "Approval confirmation has expired");
        }
    }

    private long requiredPositiveLong(Object value, String message) {
        if (!(value instanceof Number number)
                || number.longValue() <= 0) {
            throw new IllegalStateException(message);
        }
        return number.longValue();
    }

    private boolean matchesSessionId(Object value, long expectedSessionId) {
        try {
            return Long.parseLong(value.toString()) == expectedSessionId;
        } catch (NumberFormatException exception) {
            return false;
        }
    }

    private String tpinMessage(VerificationResult result) {
        return switch (result) {
            case INVALID_TPIN -> "Invalid TPIN";
            case LOCKED_OUT -> "TPIN verification is unavailable; the account has been locked";
            case UNAVAILABLE -> "TPIN verification is currently unavailable";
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
