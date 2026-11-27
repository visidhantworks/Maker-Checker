package com.lcode.makerchecker.service;

public final class CheckerActionUnavailableException extends IllegalArgumentException {
    @java.io.Serial
    private static final long serialVersionUID = 1L;

    public CheckerActionUnavailableException() {
        super("Reload the request and try again");
    }
}
