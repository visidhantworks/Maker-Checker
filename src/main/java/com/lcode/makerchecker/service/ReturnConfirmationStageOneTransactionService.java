
package com.lcode.makerchecker.service;

import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import com.lcode.makerchecker.repository.EntityWorkflowConfigRepository;
import com.lcode.makerchecker.repository.ReturnConfirmationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

@Service
public class ReturnConfirmationStageOneTransactionService {

    private final ConfirmationRequestRepository confirmationRepository;
    private final TrustedContextTransactionService trustedContextService;
    private final EntityWorkflowConfigRepository entityWorkflowConfigRepository;
    private final OtpChallengeService otpChallengeService;
    private final ReturnConfirmationRepository returns;

    public ReturnConfirmationStageOneTransactionService(
            ConfirmationRequestRepository confirmationRepository,
            TrustedContextTransactionService trustedContextService,
            EntityWorkflowConfigRepository entityWorkflowConfigRepository,
            OtpChallengeService otpChallengeService,
            ReturnConfirmationRepository returns) {
        this.confirmationRepository = confirmationRepository;
        this.trustedContextService = trustedContextService;
        this.entityWorkflowConfigRepository = entityWorkflowConfigRepository;
        this.otpChallengeService = otpChallengeService;
        this.returns = returns;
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
                    "Invalid Return Stage 1 request");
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

            Map<String, Object> confirmation =
                    confirmationRepository.findByConfirmationIdForUpdate(
                            confirmId);

            validateConfirmation(
                    confirmation, confirmId, sessionId, trustedUserId);
            returns.requireScheduleOpen(confirmation);

            Object amountValue = confirmation.get("REQUEST_AMOUNT");
            if (!(amountValue instanceof BigDecimal amount)
                    || amount.signum() < 0) {
                throw new IllegalStateException(
                        "Stored Return amount is missing or invalid");
            }

            Object serviceValue = confirmation.get("SERVICE_ID");
            if (!(serviceValue instanceof Number serviceNumber)
                    || serviceNumber.longValue() <= 0) {
                throw new IllegalStateException(
                        "Stored Return service ID is invalid");
            }

            BigDecimal threshold =
                    entityWorkflowConfigRepository.findOtpAmountThreshold(
                            entityId);

            if (threshold == null || threshold.signum() < 0) {
                throw new IllegalStateException(
                        "OTP threshold is missing or invalid");
            }

            boolean otpRequired = amount.compareTo(threshold) > 0 || entityWorkflowConfigRepository.isOtpForced(entityId);

            if (otpRequired) {
                if (submittedOtp == null || submittedOtp.isBlank()) {
                    return result(false, confirmId, 0,
                            "OTP_REQUIRED",
                            "OTP is required for this Return");
                }

                OtpChallengeService.VerificationResult verification =
                        otpChallengeService.verify(
                                sessionId,
                                trustedUserId,
                                serviceNumber.longValue(),
                                String.valueOf(confirmation.get("REQUEST_KEY")),
                                "RETURN",
                                submittedOtp);

                if (verification
                        != OtpChallengeService.VerificationResult.VALID) {
                    return result(false, confirmId, 0,
                            verification.name(),
                            "Return OTP verification failed");
                }
            }

            int updated = confirmationRepository.advanceStage(
                    confirmId, 0, 1);

            if (updated != 1) {
                throw new IllegalStateException(
                        "Return confirmation could not advance to Stage 1");
            }

            return result(true, confirmId, 1,
                    "STAGE_1_VERIFIED",
                    otpRequired
                            ? "Return OTP verified; confirmation advanced to Stage 1"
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
                || !(userValue instanceof String storedUser)
                || !(stageValue instanceof Number)
                || !(expiryValue instanceof Timestamp expiresAt)) {
            throw new IllegalStateException(
                    "Return confirmation contains invalid state data");
        }

        if (((Number) confirmValue).longValue() != confirmId
                || ((Number) sessionValue).longValue() != sessionId
                || !trustedUserId.equals(storedUser)) {
            throw new SecurityException(
                    "Return confirmation does not belong to this user and session");
        }

        if (!"RETURN".equals(confirmation.get("ACTION_CODE"))) {
            throw new IllegalStateException(
                    "Confirmation is not a Return confirmation");
        }

        if (((Number) stageValue).intValue() != 0
                || !"IN_PROGRESS".equals(
                        String.valueOf(confirmation.get("REQUEST_STATUS")))) {
            throw new IllegalStateException(
                    "Return confirmation is not awaiting Stage 1");
        }

        if (!expiresAt.toInstant().isAfter(Instant.now())) {
            throw new IllegalStateException(
                    "Return confirmation has expired");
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
