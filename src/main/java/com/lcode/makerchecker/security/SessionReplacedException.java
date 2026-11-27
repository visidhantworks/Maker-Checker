package com.lcode.makerchecker.security;

public final class SessionReplacedException extends RuntimeException {
    @java.io.Serial
    private static final long serialVersionUID = 1L;

    public static final String CODE = "SESSION_REPLACED";
    private static final String NOTICE = "You were signed out because another sign-in replaced this session.";

    public SessionReplacedException() {
        super(NOTICE);
    }
}
