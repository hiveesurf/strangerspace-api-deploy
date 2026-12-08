package com.strangerspace.guest;

import java.time.Instant;

public record GuestSession(
        String guestId,
        String subjectRef,
        String displayName,
        Instant createdAt,
        Instant expiresAt,
        String region
) {
}
