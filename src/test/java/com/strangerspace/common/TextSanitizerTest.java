package com.strangerspace.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TextSanitizerTest {

    @Test
    void stripsControlsAndLimitsLength() {
        String cleaned = TextSanitizer.plainMessage("<script>alert(1)</script>\u0000 hello", 20);
        assertFalse(cleaned.contains("\u0000"));
        assertTrue(cleaned.length() <= 20);
    }

    @Test
    void rejectsDisplayNamesWithMarkup() {
        assertFalse(TextSanitizer.validDisplayName("<b>Hi</b>"));
        assertTrue(TextSanitizer.validDisplayName("Quiet Fox"));
    }

    @Test
    void detectsLinks() {
        assertTrue(TextSanitizer.containsLink("see https://example.com"));
        assertFalse(TextSanitizer.containsLink("hello there"));
    }

    @Test
    void quotesJsonSafely() {
        assertEquals("\"a\\\"b\"", JsonTexts.quote("a\"b"));
    }
}
