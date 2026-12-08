package com.strangerspace.media;

import java.util.List;

public record MediaPermission(
        boolean canPublish,
        boolean canSubscribe,
        boolean canPublishData,
        boolean hidden,
        List<String> sources
) {
    public static MediaPermission callParticipant() {
        return new MediaPermission(true, true, false, false, List.of("camera", "microphone"));
    }

    /**
     * One-to-one calls may publish data so the two browsers can exchange end-to-end encryption keys.
     */
    public static MediaPermission privateCallParticipant() {
        return new MediaPermission(true, true, true, false, List.of("camera", "microphone"));
    }

    public static MediaPermission broadcaster() {
        return new MediaPermission(true, true, false, false, List.of("camera", "microphone"));
    }

    /**
     * Hidden so a large audience does not generate a participant event per viewer for every other viewer.
     */
    public static MediaPermission viewer() {
        return new MediaPermission(false, true, false, true, List.of());
    }

    /** Topic voice rooms: everyone may talk; camera is not granted. */
    public static MediaPermission voiceParticipant() {
        return new MediaPermission(true, true, false, false, List.of("microphone"));
    }
}
