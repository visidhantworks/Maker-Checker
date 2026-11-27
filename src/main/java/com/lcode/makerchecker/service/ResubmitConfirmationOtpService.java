
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import com.lcode.makerchecker.repository.EntityWorkflowConfigRepository;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

@Service
public class ResubmitConfirmationOtpService {

    private static final String ACTION_RESUBMIT = "RESUBMIT";

    private final ConfirmationRequestRepository confirmationRepository;
    private final TrustedContextTransactionService trustedContextService;
    private final EntityWorkflowConfigRepository entityWorkflowConfigRepository;
    private final OtpChallengeService otpChallengeService;

    public ResubmitConfirmationOtpService(
            ConfirmationRequestRepository confirmationRepository,
            TrustedContextTransactionService trustedContextService,
            EntityWorkflowConfigRepository entityWorkflowConfigRepository,
            OtpChallengeService otpChallengeService) {

        this.confirmationRepository = confirmationRepository;
        this.trustedContextService = trustedContextService;
        this.entityWorkflowConfigRepository = entityWorkflowConfigRepository;
        this.otpChallengeService = otpChallengeService;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> issueIfRequired(
            long confirmId,
            long sessionId,
            String sessionToken) {

        if (confirmId <= 0 || sessionId <= 0
                || sessionToken == null || sessionToken.isBlank()) {
            throw new IllegalArgumentException(
                    "Invalid Resubmit OTP request");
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

            if (trustedUserId == null || trustedUserId.isBlank()
                    || trustedSession == null
                    || Long.parseLong(trustedSession.toString()) != sessionId
                    || trustedEntity == null) {
                throw new SecurityException(
                        "Trusted session identity does not match the request");
            }

            long entityId = Long.parseLong(trustedEntity.toString());

            if (entityId <= 0) {
                throw new SecurityException(
                        "Invalid trusted entity identity");
            }

            Map<String, Object> confirmation;

            try {
                confirmation =
                        confirmationRepository.findByConfirmationIdForUpdate(
                                confirmId);
            } catch (EmptyResultDataAccessException ex) {
                return result(
                        false,
                        confirmId,
                        "CONFIRMATION_NOT_FOUND",
                        "Confirmation was not found");
            }

            validateConfirmation(
                    confirmation, confirmId, sessionId, trustedUserId);

            Object amountValue = confirmation.get("REQUEST_AMOUNT");

            if (!(amountValue instanceof BigDecimal amount)
                    || amount.signum() < 0) {
                throw new IllegalStateException(
                        "Stored Resubmit amount is missing or invalid");
            }

            Object serviceValue = confirmation.get("SERVICE_ID");

            if (!(serviceValue instanceof Number serviceNumber)
                    || serviceNumber.longValue() <= 0) {
                throw new IllegalStateException(
                        "Stored Resubmit service ID is invalid");
            }

            BigDecimal threshold =
                    entityWorkflowConfigRepository.findOtpAmountThreshold(
                            entityId);

            if (threshold == null || threshold.signum() < 0) {
                throw new IllegalStateException(
                        "OTP threshold is missing or invalid");
            }

            if (amount.compareTo(threshold) <= 0 && !entityWorkflowConfigRepository.isOtpForced(entityId)) {
                return result(
                        true,
                        confirmId,
                        "OTP_NOT_REQUIRED",
                        "OTP is not required for this Resubmit");
            }

            Object requestKeyValue = confirmation.get("REQUEST_KEY");

            if (!(requestKeyValue instanceof String requestKey)
                    || requestKey.isBlank()) {
                throw new IllegalStateException(
                        "Resubmit confirmation request key is missing");
            }

            OtpChallengeService.IssueResult issueResult =
                    otpChallengeService.issue(
                            sessionId,
                            trustedUserId,
                            serviceNumber.longValue(),
                            requestKey,
                            ACTION_RESUBMIT);

            if (!issueResult.successful()) {
                return result(
                        false,
                        confirmId,
                        "OTP_ISSUE_FAILED",
                        issueResult.message());
            }

            // Never return the OTP itself through the API.
            return result(
                    true,
                    confirmId,
                    "OTP_ISSUED",
                    "Resubmit OTP challenge created");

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
                    "Resubmit confirmation does not belong to this user and session");
        }

        if (!ACTION_RESUBMIT.equals(confirmation.get("ACTION_CODE"))) {
            throw new IllegalStateException(
                    "Confirmation is not a Resubmit confirmation");
        }

        if (((Number) stageValue).intValue() != 0
                || !"IN_PROGRESS".equals(
                        String.valueOf(
                                confirmation.get("REQUEST_STATUS")))) {
            throw new IllegalStateException(
                    "Resubmit confirmation is not awaiting Stage 1");
        }

        if (!expiresAt.toInstant().isAfter(Instant.now())) {
            throw new IllegalStateException(
                    "Resubmit confirmation has expired");
        }
    }

    private Map<String, Object> result(
            boolean successful,
            long confirmId,
            String code,
            String message) {

        Map<String, Object> response = new HashMap<>();
        response.put("successful", successful);
        response.put("confirmId", confirmId);
        response.put("code", code);
        response.put("message", message);
        return Map.copyOf(response);
    }
}
