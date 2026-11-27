package com.lcode.makerchecker.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public class ApproveRequest {

    @NotNull
    @Positive
    private Long authId;

    @NotBlank
    @Size(max = 100)
    private String idempotencyKey;

    public ApproveRequest() {
    }

    public ApproveRequest(Long authId, String idempotencyKey) {
        this.authId = authId;
        this.idempotencyKey = idempotencyKey;
    }

    public Long getAuthId() {
        return authId;
    }

    public void setAuthId(Long authId) {
        this.authId = authId;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public void setIdempotencyKey(String idempotencyKey) {
        this.idempotencyKey = idempotencyKey;
    }
}