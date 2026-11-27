package com.lcode.makerchecker.service;

public final class ChatRateLimitException extends RuntimeException {
    @java.io.Serial
    private static final long serialVersionUID = 1L;

    public ChatRateLimitException() {
        super("You can send up to 10 messages per minute on this request. Try again shortly.");
    }
}
