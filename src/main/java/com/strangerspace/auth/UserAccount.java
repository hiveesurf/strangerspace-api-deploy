package com.strangerspace.auth;

import java.time.Instant;

public record UserAccount(
        String id,
        String googleSub,
        String email,
        boolean emailVerified,
        String displayName,
        String avatarUrl,
        String bondId,
        Instant createdAt,
        Instant lastLoginAt
) {
}
