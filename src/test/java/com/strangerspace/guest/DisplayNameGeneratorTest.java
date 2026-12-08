package com.strangerspace.guest;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.strangerspace.common.TextSanitizer;
import org.junit.jupiter.api.Test;

class DisplayNameGeneratorTest {

    @Test
    void namesAreSafeAndShort() {
        for (int i = 0; i < 30; i++) {
            String name = DisplayNameGenerator.generate();
            assertTrue(TextSanitizer.validDisplayName(name));
        }
    }
}
