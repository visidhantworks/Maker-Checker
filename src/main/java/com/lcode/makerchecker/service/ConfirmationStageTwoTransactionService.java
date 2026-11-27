package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.ConfirmSubmissionRequest;
import com.lcode.makerchecker.dto.request.SubmitRequest;
import com.lcode.makerchecker.dto.response.SubmitResponse;
import com.lcode.makerchecker.repository.ConfirmationRequestRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;

/**
 * Stage 2 is the only stage allowed to execute a confirmed operation.
 *
 * The controller supplies the session details from the authenticated request,
 * rather than accepting them from the client body.
 */
@Service
public class ConfirmationStageTwoTransactionService {

    private final ConfirmationRequestRepository confirmationRepository;
    private final TrustedContextTransactionService trustedContextService;
    private final PinProofTransactionService tpinVerificationService;
    private final SubmissionCreationService submissionCreationService;

    public ConfirmationStageTwoTransactionService(
            ConfirmationRequestRepository confirmationRepository,
            TrustedContextTransactionService trustedContextService,
            PinProofTransactionService tpinVerificationService,
            SubmissionCreationService submissionCreationService) {
        this.confirmationRepository = confirmationRepository;
        this.trustedContextService = trustedContextService;
        this.tpinVerificationService = tpinVerificationService;
        this.submissionCreationService = submissionCreationService;
    }

    @Transactional(rollbackFor = Exception.class)
    public SubmitResponse execute(
            long sessionId,
            String sessionToken,
            ConfirmSubmissionRequest request,
            PinAuthorization pinAuthorization) {

        if (request == null
                || request.getConfirmId() == null
                || request.getConfirmId() <= 0
                || sessionId <= 0
                || sessionToken == null
                || sessionToken.isBlank()
                || request.getSubmission() == null
                || pinAuthorization == null) {
            throw new IllegalArgumentException(
                    "Invalid Stage 2 confirmation request");
        }

        boolean established = false;

        try {
            trustedContextService.establish(sessionId, sessionToken);
            established = true;

            Map<String, Object> identity =
                    confirmationRepository.readTrustedIdentity();
            String trustedUserId = (String) identity.get("ACTOR_ID");
            Object trustedSessionId = identity.get("SESSION_ID");

            if (trustedUserId == null || trustedUserId.isBlank()
                    || trustedSessionId == null
                    || Long.parseLong(trustedSessionId.toString()) != sessionId) {
                throw new SecurityException("Trusted session identity does not match the request");
            }

            Map<String, Object> confirmation =
                    confirmationRepository.findByConfirmationIdForUpdate(
                            request.getConfirmId());
            validateConfirmation(confirmation, request, sessionId, trustedUserId);

            if (tpinVerificationService.revalidate(pinAuthorization, trustedUserId, sessionId,
                    request.getConfirmId(), "SUBMIT") != TpinVerificationTransactionService.VerificationResult.VERIFIED) {
                throw new SecurityException("PIN authorization is no longer valid");
            }

            int advanced = confirmationRepository.advanceStage(
                    request.getConfirmId(), 1, 2);
            if (advanced != 1) {
                throw new IllegalStateException("Confirmation could not advance to Stage 2");
            }

            SubmitResponse response = submissionCreationService.createConfirmedSubmission(
                    request.getSubmission(), request.getConfirmId());

            int completed = confirmationRepository.complete(
                    request.getConfirmId(), response.getAuthId(), 2);
            if (completed != 1) {
                throw new IllegalStateException("Confirmation could not be completed");
            }

            return response;
        } finally {
            if (established) {
                trustedContextService.clear();
            }
        }
    }

    private void validateConfirmation(
            Map<String, Object> confirmation,
            ConfirmSubmissionRequest request,
            long sessionId,
            String trustedUserId) {

        SubmitRequest submission = request.getSubmission();
        Timestamp expiresAt = (Timestamp) confirmation.get("EXPIRES_AT");

        if (((Number) confirmation.get("SESSION_ID")).longValue() != sessionId
                || !trustedUserId.equals(confirmation.get("USER_ID"))
                || !"SUBMIT".equals(confirmation.get("ACTION_CODE"))
                || ((Number) confirmation.get("CURRENT_STAGE")).intValue() != 1
                || !"IN_PROGRESS".equals(confirmation.get("REQUEST_STATUS"))
                || expiresAt == null || !expiresAt.toInstant().isAfter(Instant.now())) {
            throw new IllegalStateException("Confirmation is not ready for Stage 2 execution");
        }

        if (submission.getServiceId() == null
                || submission.getServiceId() <= 0
                || submission.getAccountId() == null
                || submission.getAccountId() <= 0
                || submission.getBusinessRef() == null
                || submission.getBusinessRef().isBlank()
                || submission.getAmount() == null
                || submission.getAmount().signum() < 0
                || ((Number) confirmation.get("SERVICE_ID")).longValue()
                        != submission.getServiceId()
                || submission.getAmount().compareTo(
                        (java.math.BigDecimal) confirmation.get("REQUEST_AMOUNT")) != 0
                || !fingerprint(submission).equals(confirmation.get("REQUEST_KEY"))) {
            throw new SecurityException("Stage 2 submission does not match the confirmed request");
        }
    }

    private String fingerprint(SubmitRequest request) {
        String canonical = request.getServiceId() + "|"
                + request.getAccountId() + "|"
                + request.getBusinessRef().trim() + "|"
                + request.getAmount().stripTrailingZeros().toPlainString();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }
}
