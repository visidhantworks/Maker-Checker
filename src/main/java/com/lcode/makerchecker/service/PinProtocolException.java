package com.lcode.makerchecker.service;

public final class PinProtocolException extends IllegalStateException {
    @java.io.Serial
    private static final long serialVersionUID = 1L;

    private final String code;
    private final int status;

    public PinProtocolException(String code, int status, String message) {
        super(message);
        this.code = code;
        this.status = status;
    }

    public String getCode() { return code; }
    public int getStatus() { return status; }
}
