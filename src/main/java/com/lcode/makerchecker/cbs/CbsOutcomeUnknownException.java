
package com.lcode.makerchecker.cbs;

public class CbsOutcomeUnknownException extends RuntimeException {
    @java.io.Serial
    private static final long serialVersionUID = 1L;


    public CbsOutcomeUnknownException(String message) {
        super(message);
    }

    public CbsOutcomeUnknownException(
            String message,
            Throwable cause) {
        super(message, cause);
    }
}
