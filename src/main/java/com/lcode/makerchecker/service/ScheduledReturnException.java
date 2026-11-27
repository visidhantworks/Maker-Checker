package com.lcode.makerchecker.service;

public final class ScheduledReturnException extends RuntimeException {
    @java.io.Serial
    private static final long serialVersionUID = 1L;

    public static final String CODE = "SCHEDULED_EXECUTION_DATE_PASSED";
    public static final String MESSAGE = "This request cannot be returned because its scheduled execution time has passed.";

    public ScheduledReturnException() {
        super(MESSAGE);
    }
}
