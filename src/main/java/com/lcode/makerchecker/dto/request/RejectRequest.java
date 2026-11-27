
package com.lcode.makerchecker.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public class RejectRequest {

    @NotNull
    @Positive
    private Long authId;

    @NotBlank
    @Size(max = 100)
    private String idempotencyKey;

    @NotBlank
    @Size(max = 1000)
    private String remarks;

    public RejectRequest() {
    }

    public RejectRequest(
            Long authId,
            String idempotencyKey,
            String remarks) {
        this.authId = authId;
        this.idempotencyKey = idempotencyKey;
        this.remarks = remarks;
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

    public String getRemarks() {
        return remarks;
    }

    public void setRemarks(String remarks) {
        this.remarks = remarks;
    }
}
