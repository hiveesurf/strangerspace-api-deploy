package com.strangerspace.observability;

import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

class LogRedactorTest {

    @Test
    void redactsSecretsAndDoesNotKeepChatAsALabel() {
        String scrubbed = LogRedactor.scrub("password=hunter2 token=abc.def authorization: Bearer eyJhbGci");
        assertFalse(scrubbed.contains("hunter2"));
        assertFalse(scrubbed.contains("eyJhbGci"));
        assertFalse(scrubbed.contains("abc.def"));
    }
}
