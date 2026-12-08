package com.strangerspace.media;

public interface MediaGateway {

    boolean configured();

    IssuedMediaToken issue(String roomName, String identity, String displayName, MediaPermission permission, String role);

    boolean isPublishing(String roomName, String identity);

    void deleteRoom(String roomName);

    /** Disconnects one participant from the media room; the token they hold stops working for that room. */
    default void removeParticipant(String roomName, String identity) {
    }
}
