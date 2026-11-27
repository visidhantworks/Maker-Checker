
package com.lcode.makerchecker.cbs;

public record CbsPostingRequest(
        long authorizationId,
        String idempotencyKey) {

    public CbsPostingRequest {
        if (authorizationId <= 0) {
            throw new IllegalArgumentException(
                    "Authorization ID must be positive");
        }

        if (idempotencyKey == null
                || idempotencyKey.isBlank()
                || idempotencyKey.length() > 100) {
            throw new IllegalArgumentException(
                    "Invalid CBS idempotency key");
        }
    }
}
