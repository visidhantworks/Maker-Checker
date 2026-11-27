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
public class ConfirmationStageOneTransactionService {

    private final ConfirmationRequestRepository confirmationRepository;
    private final TrustedContextTransactionService trustedContextService;
    private final EntityWorkflowConfigRepository entityWorkflowConfigRepository;
    private final OtpChallengeService otpChallengeService;

    public ConfirmationStageOneTransactionService(
            ConfirmationRequestRepository confirmationRepository,
            TrustedContextTransactionService trustedContextService,
            EntityWorkflowConfigRepository entityWorkflowConfigRepository,
            OtpChallengeService otpChallengeService) {
        this.confirmationRepository = confirmationRepository;
        this.trustedContextService = trustedContextService;
        this.entityWorkflowConfigRepository = entityWorkflowConfigRepository;
        this.otpChallengeService = otpChallengeService;
    }

    /**
     * Locks and validates a Stage 0 SUBMIT confirmation.
     * This method is retained for existing validation tests.
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> lockAndValidate(
            long confirmId,
            long sessionId,
            String sessionToken) {

        validateInput(confirmId, sessionId, sessionToken);

        boolean established = false;

        try {
            trustedContextService.establish(sessionId, sessionToken);
            established = true;

            Map<String, Object> identity =
                    confirmationRepository.readTrustedIdentity();

            String trustedUserId = (String) identity.get("ACTOR_ID");
            Object trustedSessionValue = identity.get("SESSION_ID");

            if (trustedUserId == null
                    || trustedUserId.isBlank()
                    || trustedSessionValue == null
                    || Long.parseLong(trustedSessionValue.toString()) != sessionId) {
                throw new SecurityException(
                        "Trusted session identity does not match the request");
            }

            Map<String, Object> confirmation =
                    confirmationRepository.findByConfirmationIdForUpdate(confirmId);

            validateConfirmation(
                    confirmation, confirmId, sessionId, trustedUserId);

            return Collections.unmodifiableMap(new HashMap<>(confirmation));

        } finally {
            if (established) {
                trustedContextService.clear();
            }
        }
    }

    /**
     * Verifies Stage 1 OTP when required and advances stage 0 to stage 1.
     * This method does not execute the underlying business operation.
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> verifyAndAdvance(
            long confirmId,
            long sessionId,
            String sessionToken,
            String submittedOtp) {

        validateInput(confirmId, sessionId, sessionToken);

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
                        "Stored confirmation amount is missing or invalid");
            }

            Object serviceValue = confirmation.get("SERVICE_ID");
            if (!(serviceValue instanceof Number serviceNumber)
                    || serviceNumber.longValue() <= 0) {
                throw new IllegalStateException(
                        "Stored confirmation service ID is invalid");
            }

            long serviceId = serviceNumber.longValue();

            BigDecimal threshold =
                    entityWorkflowConfigRepository.findOtpAmountThreshold(
                            trustedEntityId);

            boolean otpRequired = amount.compareTo(threshold) > 0 || entityWorkflowConfigRepository.isOtpForced(trustedEntityId);

            if (otpRequired) {
                if (submittedOtp == null || submittedOtp.isBlank()) {
                    return result(
                            false, confirmId, 0,
                            "OTP_REQUIRED", "OTP is required for this confirmation");
                }

                OtpChallengeService.VerificationResult verification =
                        otpChallengeService.verify(
                                sessionId,
                                trustedUserId,
                                serviceId,
                                String.valueOf(confirmation.get("REQUEST_KEY")),
                                String.valueOf(confirmation.get("ACTION_CODE")),
                                submittedOtp);

                if (verification != OtpChallengeService.VerificationResult.VALID) {
                    return result(
                            false, confirmId, 0,
                            verification.name(),
                            "OTP verification failed");
                }
            }

            int updated = confirmationRepository.advanceStage(
                    confirmId, 0, 1);

            if (updated != 1) {
                throw new IllegalStateException(
                        "Confirmation could not advance to Stage 1");
            }

            return result(
                    true, confirmId, 1,
                    "STAGE_1_VERIFIED",
                    otpRequired
                            ? "OTP verified; confirmation advanced to Stage 1"
                            : "OTP not required; confirmation advanced to Stage 1");

        } finally {
            if (established) {
                trustedContextService.clear();
            }
        }
    }

    private void validateInput(
            long confirmId,
            long sessionId,
            String sessionToken) {

        if (confirmId <= 0
                || sessionId <= 0
                || sessionToken == null
                || sessionToken.isBlank()) {
            throw new IllegalArgumentException(
                    "Invalid confirmation validation request");
        }
    }

    private void validateConfirmation(
            Map<String, Object> confirmation,
            long confirmId,
            long sessionId,
            String trustedUserId) {

        long storedConfirmId =
                ((Number) confirmation.get("CONFIRM_ID")).longValue();
        long storedSessionId =
                ((Number) confirmation.get("SESSION_ID")).longValue();
        String storedUserId = (String) confirmation.get("USER_ID");
        String actionCode = (String) confirmation.get("ACTION_CODE");
        int currentStage =
                ((Number) confirmation.get("CURRENT_STAGE")).intValue();
        String status =
                String.valueOf(confirmation.get("REQUEST_STATUS"));
        Timestamp expiresAt = (Timestamp) confirmation.get("EXPIRES_AT");

        if (storedConfirmId != confirmId
                || storedSessionId != sessionId
                || !trustedUserId.equals(storedUserId)) {
            throw new SecurityException(
                    "Confirmation does not belong to the trusted user and session");
        }

        if (!"SUBMIT".equals(actionCode)) {
            throw new IllegalStateException(
                    "Confirmation action is not supported by this flow");
        }

        if (currentStage != 0 || !"IN_PROGRESS".equals(status)) {
            throw new IllegalStateException(
                    "Confirmation is not awaiting Stage 1 verification");
        }

        if (expiresAt == null
                || !expiresAt.toInstant().isAfter(Instant.now())) {
            throw new IllegalStateException("Confirmation has expired");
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
