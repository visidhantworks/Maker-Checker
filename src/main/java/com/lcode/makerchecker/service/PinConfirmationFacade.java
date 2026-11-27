package com.lcode.makerchecker.service;

import com.lcode.makerchecker.dto.request.ConfirmSubmissionRequest;
import com.lcode.makerchecker.dto.response.SubmitResponse;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.HashMap;
import java.util.Map;

/** Security state commits before business execution; an outer transaction is forbidden. */
@Service
@Transactional(propagation = Propagation.NEVER)
public class PinConfirmationFacade {
    private final PinProofTransactionService proofs;
    private final ConfirmationStageTwoTransactionService submissions;
    private final ApprovalConfirmationStageTwoTransactionService approvals;
    private final ReturnConfirmationStageTwoTransactionService returns;
    private final RejectConfirmationStageTwoTransactionService rejections;
    private final ResubmitConfirmationStageTwoTransactionService resubmissions;

    public PinConfirmationFacade(PinProofTransactionService proofs,
            ConfirmationStageTwoTransactionService submissions,
            ApprovalConfirmationStageTwoTransactionService approvals,
            ReturnConfirmationStageTwoTransactionService returns,
            RejectConfirmationStageTwoTransactionService rejections,
            ResubmitConfirmationStageTwoTransactionService resubmissions) {
        this.proofs = proofs;
        this.submissions = submissions;
        this.approvals = approvals;
        this.returns = returns;
        this.rejections = rejections;
        this.resubmissions = resubmissions;
    }

    public SubmitResponse submit(long sessionId, String token, ConfirmSubmissionRequest request) {
        if (request == null || request.getConfirmId() == null) throw new IllegalArgumentException("Confirmation required");
        PinAuthorization authorization = consume(request.getConfirmId(), sessionId, token, "SUBMIT", request.getTpin());
        SubmitResponse response = submissions.execute(sessionId, token, request, authorization);
        response.setServerProof(authorization.serverProof());
        return response;
    }

    public Map<String, Object> approve(long id, long sessionId, String token, String proof) {
        PinAuthorization authorization = consume(id, sessionId, token, "APPROVE", proof);
        return signed(approvals.execute(id, sessionId, token, authorization), authorization);
    }

    public Map<String, Object> returned(long id, long sessionId, String token, String proof) {
        PinAuthorization authorization = consume(id, sessionId, token, "RETURN", proof);
        return signed(returns.execute(id, sessionId, token, authorization), authorization);
    }

    public Map<String, Object> reject(long id, long sessionId, String token, String proof) {
        PinAuthorization authorization = consume(id, sessionId, token, "REJECT", proof);
        return signed(rejections.execute(id, sessionId, token, authorization), authorization);
    }

    public Map<String, Object> resubmit(long id, long sessionId, String token, String proof) {
        PinAuthorization authorization = consume(id, sessionId, token, "RESUBMIT", proof);
        return signed(resubmissions.execute(id, sessionId, token, authorization), authorization);
    }

    private PinAuthorization consume(long id, long sessionId, String token, String action, String proof) {
        // Claim commits independently before verification, including infrastructure/business failures.
        var claim = proofs.claim(id, sessionId, token, action, proof);
        PinProofTransactionService.Outcome outcome = claim.claim() == null
                ? new PinProofTransactionService.Outcome(null, claim.code())
                : proofs.verifyClaim(claim.claim(), token);
        if (outcome.authorization() != null) return outcome.authorization();
        int status = switch (outcome.code()) {
            case "LOCKED_OUT" -> 423;
            case "PIN_RATE_LIMITED" -> 429;
            case "PIN_PROOF_REPLAY", "PIN_PROOF_EXPIRED" -> 409;
            default -> 400;
        };
        throw new PinProtocolException(outcome.code(), status, "PIN confirmation failed; request a fresh challenge or sign in again");
    }

    private Map<String, Object> signed(Map<String, Object> result, PinAuthorization authorization) {
        Map<String, Object> response = new HashMap<>(result);
        response.put("serverProof", authorization.serverProof());
        return response;
    }
}
