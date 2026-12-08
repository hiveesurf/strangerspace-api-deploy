package com.strangerspace.catalog;

import java.util.List;
import java.util.Set;

public final class Catalog {

    public static final List<String> LANGUAGES = List.of("any", "en", "es", "fr", "de", "pt", "hi", "ja", "ko", "ar", "zh");
    public static final List<String> INTERESTS = List.of(
            "general", "music", "gaming", "technology", "movies", "language", "travel", "culture");
    public static final List<String> CATEGORIES = List.of(
            "general", "music", "gaming", "technology", "entertainment", "language", "travel", "culture");
    public static final Set<String> REASONS = Set.of(
            "HARASSMENT", "THREATS", "SEXUAL_MISCONDUCT", "SUSPECTED_MINOR",
            "SPAM_OR_SCAM", "IMPERSONATION", "ILLEGAL_CONTENT", "OTHER");
    public static final Set<String> SEVERE_REASONS = Set.of("THREATS", "SUSPECTED_MINOR", "ILLEGAL_CONTENT", "SEXUAL_MISCONDUCT");
    public static final Set<String> REACTIONS = Set.of("👍", "❤️", "😂", "🔥", "👏", "😮");

    private Catalog() {
    }

    public static String language(String raw) {
        if (raw == null || raw.isBlank() || "any".equalsIgnoreCase(raw)) {
            return "";
        }
        String value = raw.trim().toLowerCase();
        if (!LANGUAGES.contains(value)) {
            return null;
        }
        return value;
    }

    public static String interest(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String value = raw.trim().toLowerCase();
        return INTERESTS.contains(value) ? value : null;
    }

    public static String category(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim().toLowerCase();
        return CATEGORIES.contains(value) ? value : null;
    }
}
