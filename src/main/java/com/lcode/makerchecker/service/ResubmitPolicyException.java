package com.lcode.makerchecker.service;

public final class ResubmitPolicyException extends RuntimeException {
    @java.io.Serial
    private static final long serialVersionUID = 1L;

    public enum Reason {
        AMOUNT_NOT_EDITABLE("RESUBMIT_AMOUNT_NOT_EDITABLE", "This service does not allow the amount to change on resubmission."),
        REFERENCE_NOT_EDITABLE("RESUBMIT_REFERENCE_NOT_EDITABLE", "The original business reference must stay unchanged."),
        SERVICE_UNAVAILABLE("RESUBMIT_SERVICE_UNAVAILABLE", "This service no longer accepts requests for approval."),
        INVALID_AMOUNT("INVALID_RESUBMISSION_AMOUNT", "Use a positive amount for a financial resubmission.");

        private final String code;
        private final String message;

        Reason(String code, String message) { this.code = code; this.message = message; }
        public String code() { return code; }
        public String message() { return message; }

        public static Reason fromOracleCode(int code) {
            return switch (code) {
                case 20305 -> AMOUNT_NOT_EDITABLE;
                case 20306 -> REFERENCE_NOT_EDITABLE;
                case 20307 -> SERVICE_UNAVAILABLE;
                case 20124 -> INVALID_AMOUNT;
                default -> null;
            };
        }
    }

    private final Reason reason;
    public ResubmitPolicyException(Reason reason) { super(reason.message()); this.reason = reason; }
    public Reason reason() { return reason; }
}
