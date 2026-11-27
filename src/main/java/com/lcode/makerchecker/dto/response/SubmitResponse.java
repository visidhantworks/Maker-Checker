package com.lcode.makerchecker.dto.response;

public class SubmitResponse {

    private Long authId;
    private String status;
    private String message;
    private String serverProof;

    public String getServerProof() { return serverProof; }
    public void setServerProof(String serverProof) { this.serverProof = serverProof; }

    public SubmitResponse() {
    }

    public SubmitResponse(Long authId, String status, String message) {
        this.authId = authId;
        this.status = status;
        this.message = message;
    }

    public Long getAuthId() {
        return authId;
    }

    public void setAuthId(Long authId) {
        this.authId = authId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
