package com.strangerspace.media;

import java.time.Instant;

public record IssuedMediaToken(String token, String url, Instant expiresAt, String role) {
}
