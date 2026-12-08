package com.strangerspace.observability;

public final class LogRedactor {

    private LogRedactor() {
    }

    public static String scrub(String message) {
        if (message == null) {
            return "";
        }
        return message
                .replaceAll("(?i)(api[-_]?secret|password|token|cookie|authorization)[=:][^\\s,]+", "$1=[redacted]")
                .replaceAll("(?i)bearer\\s+[A-Za-z0-9._\\-]+", "bearer [redacted]");
    }
}
