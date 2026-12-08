package com.strangerspace.common;

public final class TextSanitizer {

    private TextSanitizer() {
    }

    public static String displayName(String raw) {
        if (raw == null) {
            return "";
        }
        String cleaned = raw.replaceAll("[\\p{Cntrl}]", "").trim().replaceAll("\\s+", " ");
        if (cleaned.length() > 24) {
            cleaned = cleaned.substring(0, 24).trim();
        }
        return cleaned;
    }

    public static boolean validDisplayName(String name) {
        return name != null && name.length() >= 2 && name.length() <= 24 && name.matches("[\\p{L}\\p{N} .'_-]+");
    }

    public static String plainMessage(String raw, int maxLength) {
        if (raw == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        int newlines = 0;
        for (int i = 0; i < raw.length() && builder.length() < maxLength; i++) {
            char ch = raw.charAt(i);
            if (ch == '\n') {
                newlines++;
                if (newlines <= 5) {
                    builder.append('\n');
                }
                continue;
            }
            if (ch == '\r' || ch == '\t') {
                builder.append(' ');
                continue;
            }
            if (Character.isISOControl(ch)) {
                continue;
            }
            builder.append(ch);
        }
        return builder.toString().trim();
    }

    public static boolean containsLink(String text) {
        String lower = text.toLowerCase();
        return lower.contains("http://") || lower.contains("https://") || lower.contains("www.");
    }

    public static String title(String raw, int max) {
        String cleaned = plainMessage(raw, max).replace('\n', ' ');
        return cleaned.length() > max ? cleaned.substring(0, max).trim() : cleaned;
    }
}
