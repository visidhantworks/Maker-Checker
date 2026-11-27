package com.lcode.makerchecker.validation;

/** Plain-text rules for Return and Reject decision remarks. */
public final class DecisionRemarks {
    private DecisionRemarks() { }

    public static String normalize(String value) {
        if (value == null) throw invalidLength();

        StringBuilder cleaned = new StringBuilder();
        value.codePoints().filter(codePoint -> !Character.isISOControl(codePoint))
                .forEach(cleaned::appendCodePoint);
        String remarks = cleaned.toString().trim();
        if (remarks.contains("<") || remarks.contains(">")) {
            throw new InvalidException("HTML and script content are not allowed in remarks.");
        }
        if (remarks.length() < 10 || remarks.length() > 500) throw invalidLength();
        return remarks;
    }

    private static InvalidException invalidLength() {
        return new InvalidException("Remarks must contain 10 to 500 characters.");
    }

    public static final class InvalidException extends IllegalArgumentException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        private InvalidException(String message) {
            super(message);
        }
    }
}
