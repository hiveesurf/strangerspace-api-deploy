package com.strangerspace.matchmaking;

import java.time.Instant;

public record QueuedGuest(
        String guestId,
        String subjectRef,
        String displayName,
        MatchMode mode,
        String language,
        String interest,
        Instant enqueuedAt,
        String attemptId
) {
    public QueuedGuest(
            String guestId,
            String subjectRef,
            String displayName,
            MatchMode mode,
            String language,
            String interest,
            Instant enqueuedAt
    ) {
        this(guestId, subjectRef, displayName, mode, language, interest, enqueuedAt, "");
    }
}
