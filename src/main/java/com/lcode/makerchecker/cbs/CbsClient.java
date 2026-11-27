package com.lcode.makerchecker.cbs;

public interface CbsClient {

    CbsPostingResponse post(CbsPostingRequest request);

    /** Only authoritative terminal outcomes are returned; absence/not-found is not a confirmed rejection. */
    default java.util.Optional<CbsPostingResponse> lookup(String idempotencyKey) {
        return java.util.Optional.empty();
    }

    default boolean demo() { return false; }
}
