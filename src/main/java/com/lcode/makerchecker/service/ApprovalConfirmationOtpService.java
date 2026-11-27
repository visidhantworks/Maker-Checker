
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import com.lcode.makerchecker.repository.EntityWorkflowConfigRepository;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

@Service
public class ApprovalConfirmationOtpService {

    private final ConfirmationRequestRepository confirmationRepository;
    private final TrustedContextTransactionService trustedContextService;
    private final EntityWorkflowConfigRepository entityWorkflowConfigRepository;
    private final OtpChallengeService otpChallengeService;

    public ApprovalConfirmationOtpService(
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
                    "Invalid approval OTP request");
        }

        boolean established = false;

        try {
            trustedContextService.establish(sessionId, sessionToken);
            established = true;

            Map<String, Object> identity = confirmationRepository.readTrustedIdentity();

            String trustedUserId = (String) identity.get("ACTOR_ID");
            Object trustedSessionValue = identity.get("SESSION_ID");
            Object trustedEntityValue = identity.get("ENTITY_ID");

            if (trustedUserId == null || trustedUserId.isBlank()
                    || trustedSessionValue == null
                    || Long.parseLong(trustedSessionValue.toString()) != sessionId
                    || trustedEntityValue == null) {
                throw new SecurityException(
                        "Trusted session identity does not match the request");
            }

            long trustedEntityId =
                    Long.parseLong(trustedEntityValue.toString());

            if (trustedEntityId <= 0) {
                throw new SecurityException(
                        "Invalid trusted entity identity");
            }

            Map<String, Object> confirmation;

            try {
                confirmation =
                        confirmationRepository.findByConfirmationIdForUpdate(
                                confirmId);
            } catch (EmptyResultDataAccessException ex) {
                return result(false, confirmId,
                        "CONFIRMATION_NOT_FOUND",
                        "Confirmation was not found");
            }

            validateConfirmation(
                    confirmation, confirmId, sessionId, trustedUserId);

            Object amountValue = confirmation.get("REQUEST_AMOUNT");
            if (!(amountValue instanceof BigDecimal amount)
                    || amount.signum() < 0) {
                throw new IllegalStateException(
                        "Stored confirmation amount is missing or invalid");
            }

            Object serviceValue = confirmation.get("SERVICE_ID");
            if (!(serviceValue instanceof Number serviceNumber)
                    || serviceNumber.longValue() <= 0) {
                throw new IllegalStateException(
                        "Stored confirmation service ID is invalid");
            }

            BigDecimal threshold =
                    entityWorkflowConfigRepository.findOtpAmountThreshold(
                            trustedEntityId);

            if (threshold == null || threshold.signum() < 0) {
                throw new IllegalStateException(
                        "OTP amount threshold is missing or invalid");
            }

            if (amount.compareTo(threshold) <= 0 && !entityWorkflowConfigRepository.isOtpForced(trustedEntityId)) {
                return result(true, confirmId,
                        "OTP_NOT_REQUIRED",
                        "OTP is not required for this approval");
            }

            OtpChallengeService.IssueResult issueResult =
                    otpChallengeService.issue(
                            sessionId,
                            trustedUserId,
                            serviceNumber.longValue(),
                            String.valueOf(confirmation.get("REQUEST_KEY")),
                            "APPROVE");

            if (!issueResult.successful()) {
                return result(false, confirmId,
                        "OTP_ISSUE_FAILED",
                        issueResult.message());
            }

            // Never return the OTP itself through this API.
            return result(true, confirmId,
                    "OTP_ISSUED",
                    "Approval OTP challenge created");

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
                || !(stageValue instanceof Number)
                || !(userValue instanceof String storedUserId)) {
            throw new IllegalStateException(
                    "Confirmation contains invalid identity or stage data");
        }

        long storedConfirmId = ((Number) confirmValue).longValue();
        long storedSessionId = ((Number) sessionValue).longValue();
        int currentStage = ((Number) stageValue).intValue();
        String actionCode =
                String.valueOf(confirmation.get("ACTION_CODE"));
        String status =
                String.valueOf(confirmation.get("REQUEST_STATUS"));

        if (storedConfirmId != confirmId
                || storedSessionId != sessionId
                || !trustedUserId.equals(storedUserId)) {
            throw new SecurityException(
                    "Confirmation does not belong to the trusted user and session");
        }

        if (!"APPROVE".equals(actionCode)) {
            throw new IllegalStateException(
                    "Confirmation action is not an approval");
        }

        if (currentStage != 0 || !"IN_PROGRESS".equals(status)) {
            throw new IllegalStateException(
                    "Approval confirmation is not awaiting Stage 1 verification");
        }

        if (!(expiryValue instanceof Timestamp expiresAt)
                || !expiresAt.toInstant().isAfter(Instant.now())) {
            throw new IllegalStateException(
                    "Approval confirmation has expired");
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
        return Collections.unmodifiableMap(response);
    }
}
