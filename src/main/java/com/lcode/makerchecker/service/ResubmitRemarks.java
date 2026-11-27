package com.lcode.makerchecker.service;

final class ResubmitRemarks {
    private ResubmitRemarks() { }

    static String normalize(String value) {
        if (value == null) {
            throw new IllegalArgumentException("Resubmission remarks are required");
        }
        StringBuilder cleaned = new StringBuilder();
        value.codePoints().filter(c -> !Character.isISOControl(c)).forEach(cleaned::appendCodePoint);
        String result = cleaned.toString().trim();
        if (result.isEmpty() || result.length() > 500) {
            throw new IllegalArgumentException("Resubmission remarks must be between 1 and 500 characters");
        }
        if (result.contains("<") || result.contains(">")) {
            throw new IllegalArgumentException("HTML and script content are not allowed");
        }
        return result;
    }
}
