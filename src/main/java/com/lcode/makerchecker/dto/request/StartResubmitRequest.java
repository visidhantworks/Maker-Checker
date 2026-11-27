
package com.lcode.makerchecker.dto.request;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public class StartResubmitRequest {

    @NotNull(message = "Authorization ID is required")
    @Positive(message = "Authorization ID must be positive")
    private Long authId;

    @NotNull(message = "Amount is required")
    @DecimalMin(
            value = "0",
            message = "Amount must not be negative"
    )
    @Digits(
            integer = 16,
            fraction = 2,
            message = "Amount must have at most 16 integer digits and 2 decimal places"
    )
    private BigDecimal amount;

    @Size(
            max = 100,
            message = "Business reference cannot exceed 100 characters"
    )
    private String businessRef;

    @NotBlank(message = "Idempotency key is required")
    @Size(
            max = 100,
            message = "Idempotency key cannot exceed 100 characters"
    )
    private String idempotencyKey;

    @NotBlank(message = "Resubmission remarks are required")
    @Size(max = 500, message = "Resubmission remarks cannot exceed 500 characters")
    private String remarks;

    public StartResubmitRequest() {
    }

    public StartResubmitRequest(
            Long authId,
            BigDecimal amount,
            String businessRef,
            String idempotencyKey,
            String remarks) {
        this.authId = authId;
        this.amount = amount;
        this.businessRef = businessRef;
        this.idempotencyKey = idempotencyKey;
        this.remarks = remarks;
    }

    public Long getAuthId() {
        return authId;
    }

    public void setAuthId(Long authId) {
        this.authId = authId;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public String getBusinessRef() {
        return businessRef;
    }

    public void setBusinessRef(String businessRef) {
        this.businessRef = businessRef;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public void setIdempotencyKey(String idempotencyKey) {
        this.idempotencyKey = idempotencyKey;
    }

    public String getRemarks() { return remarks; }

    public void setRemarks(String remarks) { this.remarks = remarks; }

    @JsonAnySetter
    public void rejectUnsupportedField(String field, Object value) {
        throw new IllegalArgumentException("Unsupported resubmission field");
    }
}
