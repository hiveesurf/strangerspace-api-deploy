package com.strangerspace.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MediaPermissionTest {

    @Test
    void viewersCannotPublish() {
        MediaPermission viewer = MediaPermission.viewer();
        assertFalse(viewer.canPublish());
        assertFalse(viewer.canPublishData());
        assertTrue(viewer.canSubscribe());
        assertTrue(viewer.sources().isEmpty());
        assertTrue(viewer.hidden());
    }

    @Test
    void onlyPrivateCallsCanExchangeKeysOverData() {
        assertTrue(MediaPermission.privateCallParticipant().canPublishData());
        assertFalse(MediaPermission.callParticipant().canPublishData());
        assertFalse(MediaPermission.broadcaster().canPublishData());
    }

    @Test
    void broadcastersAreVisible() {
        assertFalse(MediaPermission.broadcaster().hidden());
    }

    @Test
    void participantsCanPublishCameraAndMicrophoneOnly() {
        MediaPermission participant = MediaPermission.callParticipant();
        assertTrue(participant.canPublish());
        assertEquals(java.util.List.of("camera", "microphone"), participant.sources());
        assertFalse(participant.canPublishData());
    }

    @Test
    void convertsLiveKitWebSocketUrlToHttp() {
        assertEquals("http://localhost:7880", LiveKitMediaGateway.httpUrl("ws://localhost:7880"));
        assertEquals("https://example.livekit.cloud", LiveKitMediaGateway.httpUrl("wss://example.livekit.cloud"));
    }
}
