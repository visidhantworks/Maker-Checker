
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import com.lcode.makerchecker.repository.EntityWorkflowConfigRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

@Service
public class ApprovalConfirmationStageOneTransactionService {

    private final ConfirmationRequestRepository confirmationRepository;
    private final TrustedContextTransactionService trustedContextService;
    private final EntityWorkflowConfigRepository entityWorkflowConfigRepository;
    private final OtpChallengeService otpChallengeService;

    public ApprovalConfirmationStageOneTransactionService(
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
    public Map<String, Object> verifyAndAdvance(
            long confirmId,
            long sessionId,
            String sessionToken,
            String submittedOtp) {

        if (confirmId <= 0 || sessionId <= 0
                || sessionToken == null || sessionToken.isBlank()) {
            throw new IllegalArgumentException(
                    "Invalid approval confirmation verification request");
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

            if (trustedUserId == null || trustedUserId.isBlank()
                    || trustedSessionValue == null
                    || Long.parseLong(trustedSessionValue.toString()) != sessionId
                    || trustedEntityValue == null) {
                throw new SecurityException(
                        "Trusted session identity does not match the request");
            }

            long trustedEntityId =
                    Long.parseLong(trustedEntityValue.toString());

            Map<String, Object> confirmation =
                    confirmationRepository.findByConfirmationIdForUpdate(confirmId);

            validateConfirmation(
                    confirmation, confirmId, sessionId, trustedUserId);

            Object amountValue = confirmation.get("REQUEST_AMOUNT");
            if (!(amountValue instanceof BigDecimal amount)
                    || amount.signum() < 0) {
                throw new IllegalStateException(
                        "Stored approval amount is missing or invalid");
            }

            Object serviceValue = confirmation.get("SERVICE_ID");
            if (!(serviceValue instanceof Number serviceNumber)
                    || serviceNumber.longValue() <= 0) {
                throw new IllegalStateException(
                        "Stored approval service ID is invalid");
            }

            BigDecimal threshold =
                    entityWorkflowConfigRepository.findOtpAmountThreshold(
                            trustedEntityId);

            if (threshold == null || threshold.signum() < 0) {
                throw new IllegalStateException(
                        "OTP amount threshold is missing or invalid");
            }

            boolean otpRequired = amount.compareTo(threshold) > 0 || entityWorkflowConfigRepository.isOtpForced(trustedEntityId);

            if (otpRequired) {
                if (submittedOtp == null || submittedOtp.isBlank()) {
                    return result(false, confirmId, 0,
                            "OTP_REQUIRED",
                            "OTP is required for this approval");
                }

                OtpChallengeService.VerificationResult verification =
                        otpChallengeService.verify(
                                sessionId,
                                trustedUserId,
                                serviceNumber.longValue(),
                                String.valueOf(confirmation.get("REQUEST_KEY")),
                                "APPROVE",
                                submittedOtp);

                if (verification != OtpChallengeService.VerificationResult.VALID) {
                    return result(false, confirmId, 0,
                            verification.name(),
                            "Approval OTP verification failed");
                }
            }

            int updated = confirmationRepository.advanceStage(
                    confirmId, 0, 1);

            if (updated != 1) {
                throw new IllegalStateException(
                        "Approval confirmation could not advance to Stage 1");
            }

            return result(true, confirmId, 1,
                    "STAGE_1_VERIFIED",
                    otpRequired
                            ? "Approval OTP verified; confirmation advanced to Stage 1"
                            : "OTP not required; confirmation advanced to Stage 1");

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
                    "Approval confirmation does not belong to the trusted user and session");
        }

        if (!"APPROVE".equals(actionCode)) {
            throw new IllegalStateException(
                    "Confirmation action is not an approval");
        }

        if (currentStage != 0 || !"IN_PROGRESS".equals(status)) {
            throw new IllegalStateException(
                    "Approval confirmation is not awaiting Stage 1 verification");
        }

        if (!expiresAt.toInstant().isAfter(Instant.now())) {
            throw new IllegalStateException("Approval confirmation has expired");
        }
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
