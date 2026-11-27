package com.lcode.makerchecker.dto.request;

import java.math.BigDecimal;

public class SubmitRequest {

    private Long serviceId;
    private Long accountId;
    private String businessRef;
    private BigDecimal amount;
    private String idempotencyKey;

    public SubmitRequest() {
    }

    public SubmitRequest(
            Long serviceId,
            Long accountId,
            String businessRef,
            BigDecimal amount,
            String idempotencyKey
    ) {
        this.serviceId = serviceId;
        this.accountId = accountId;
        this.businessRef = businessRef;
        this.amount = amount;
        this.idempotencyKey = idempotencyKey;
    }

    public Long getServiceId() {
        return serviceId;
    }

    public void setServiceId(Long serviceId) {
        this.serviceId = serviceId;
    }

    public Long getAccountId() {
        return accountId;
    }

    public void setAccountId(Long accountId) {
        this.accountId = accountId;
    }

    public String getBusinessRef() {
        return businessRef;
    }

    public void setBusinessRef(String businessRef) {
        this.businessRef = businessRef;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public void setIdempotencyKey(String idempotencyKey) {
        this.idempotencyKey = idempotencyKey;
    }
}