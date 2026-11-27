package com.lcode.makerchecker.dto.request;

/**
 * Input for executing a previously initialized SUBMIT confirmation.
 *
 * The user identity is deliberately not supplied by the client:
 * it must come from the established Oracle trusted context.
 */
public class ConfirmSubmissionRequest {

    private Long confirmId;
    private Long sessionId;
    private String sessionToken;
    @jakarta.validation.constraints.NotBlank
    @jakarta.validation.constraints.Pattern(regexp = com.lcode.makerchecker.service.PinProofTransactionService.PROOF_PATTERN,
            message = "A versioned PIN proof is required")
    private String tpin;
    private SubmitRequest submission;

    public ConfirmSubmissionRequest() {
    }

    public Long getConfirmId() {
        return confirmId;
    }

    public void setConfirmId(Long confirmId) {
        this.confirmId = confirmId;
    }

    public Long getSessionId() {
        return sessionId;
    }

    public void setSessionId(Long sessionId) {
        this.sessionId = sessionId;
    }

    public String getSessionToken() {
        return sessionToken;
    }

    public void setSessionToken(String sessionToken) {
        this.sessionToken = sessionToken;
    }

    public String getTpin() {
        return tpin;
    }

    public void setTpin(String tpin) {
        this.tpin = tpin;
    }

    public SubmitRequest getSubmission() {
        return submission;
    }

    public void setSubmission(SubmitRequest submission) {
        this.submission = submission;
    }
}
