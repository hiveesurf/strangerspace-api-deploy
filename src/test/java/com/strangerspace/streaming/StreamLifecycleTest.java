package com.strangerspace.streaming;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class StreamLifecycleTest {

    @Test
    void liveIsDiscoverableOnlyAfterStart() {
        assertTrue(StreamLifecycle.allows("CREATED", "STARTING"));
        assertTrue(StreamLifecycle.allows("STARTING", "LIVE"));
        assertFalse(StreamLifecycle.allows("CREATED", "LIVE"));
    }

    @Test
    void endIsIdempotent() {
        assertTrue(StreamLifecycle.allows("LIVE", "ENDING"));
        assertTrue(StreamLifecycle.allows("ENDING", "ENDED"));
        assertTrue(StreamLifecycle.allows("ENDED", "ENDED"));
        assertFalse(StreamLifecycle.allows("ENDED", "LIVE"));
    }

    @Test
    void reconnectCanReturnToLive() {
        assertTrue(StreamLifecycle.allows("LIVE", "RECONNECTING"));
        assertTrue(StreamLifecycle.allows("RECONNECTING", "LIVE"));
        assertTrue(StreamLifecycle.allows("RECONNECTING", "ENDED"));
    }

    @Test
    void slowModeGrowsWithAudience() {
        assertEquals(2, StreamLifecycle.slowModeSeconds(10, 2));
        assertEquals(5, StreamLifecycle.slowModeSeconds(250, 2));
        assertEquals(10, StreamLifecycle.slowModeSeconds(1000, 2));
        assertEquals(1, StreamLifecycle.slowModeSeconds(0, 0));
    }
}
