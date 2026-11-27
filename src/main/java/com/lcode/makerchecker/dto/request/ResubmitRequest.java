
package com.lcode.makerchecker.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public class ResubmitRequest {

    @NotNull(message = "Authorization ID is required")
    @Positive(message = "Authorization ID must be positive")
    private Long authId;

    @DecimalMin(
            value = "0.01",
            message = "Amount must be greater than zero"
    )
    @Digits(
            integer = 16,
            fraction = 2,
            message = "Amount must have at most 16 integer digits and 2 decimal places"
    )
    @NotNull(message = "Amount is required")
    private BigDecimal amount;

    @Size(max = 100, message = "Business reference cannot exceed 100 characters")
    private String businessRef;

    @NotBlank(message = "Idempotency key is required")
    @Size(max = 100, message = "Idempotency key cannot exceed 100 characters")
    private String idempotencyKey;

    public ResubmitRequest() {
    }

    public ResubmitRequest(
            Long authId,
            BigDecimal amount,
            String businessRef,
            String idempotencyKey
    ) {
        this.authId = authId;
        this.amount = amount;
        this.businessRef = businessRef;
        this.idempotencyKey = idempotencyKey;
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
}
