
package com.lcode.makerchecker.cbs;

public record CbsPostingResponse(
        Status status,
        String cbsReference,
        String errorCode,
        String errorMessage) {

    public enum Status {
        SUCCESS,
        REJECTED
    }

    public CbsPostingResponse {
        if (status == null) {
            throw new IllegalArgumentException(
                    "CBS response status is required");
        }

        if (status == Status.SUCCESS
                && (cbsReference == null || cbsReference.isBlank())) {
            throw new IllegalArgumentException(
                    "Successful posting requires a CBS reference");
        }
    }
}
