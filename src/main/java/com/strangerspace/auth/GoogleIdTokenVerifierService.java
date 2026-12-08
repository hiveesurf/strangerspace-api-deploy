package com.strangerspace.auth;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.strangerspace.common.ApiException;
import com.strangerspace.config.AppProperties;
import java.util.Collections;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class GoogleIdTokenVerifierService {

    private final AppProperties properties;
    private volatile GoogleIdTokenVerifier verifier;

    public GoogleIdTokenVerifierService(AppProperties properties) {
        this.properties = properties;
    }

    public GoogleProfile verify(String idToken) {
        String clientId = properties.getAuth().getGoogleClientId();
        if (clientId == null || clientId.isBlank()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "GOOGLE_AUTH_DISABLED", "Google sign-in is not configured.");
        }
        if (idToken == null || idToken.isBlank() || idToken.length() > 4096) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "That Google sign-in token is not valid.");
        }
        try {
            GoogleIdToken token = verifier().verify(idToken);
            if (token == null) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "GOOGLE_TOKEN_INVALID", "Google sign-in failed. Try again.");
            }
            GoogleIdToken.Payload payload = token.getPayload();
            String sub = payload.getSubject();
            if (sub == null || sub.isBlank()) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "GOOGLE_TOKEN_INVALID", "Google sign-in failed. Try again.");
            }
            String email = payload.getEmail();
            boolean verified = Boolean.TRUE.equals(payload.getEmailVerified());
            String name = stringClaim(payload, "name");
            String picture = stringClaim(payload, "picture");
            return new GoogleProfile(sub, email, verified, name, picture);
        } catch (ApiException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "GOOGLE_TOKEN_INVALID", "Google sign-in failed. Try again.");
        }
    }

    private GoogleIdTokenVerifier verifier() {
        GoogleIdTokenVerifier current = verifier;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (verifier == null) {
                verifier = new GoogleIdTokenVerifier.Builder(new NetHttpTransport(), GsonFactory.getDefaultInstance())
                        .setAudience(Collections.singletonList(properties.getAuth().getGoogleClientId().trim()))
                        .build();
            }
            return verifier;
        }
    }

    private static String stringClaim(GoogleIdToken.Payload payload, String key) {
        Object value = payload.get(key);
        return value == null ? null : String.valueOf(value);
    }

    public record GoogleProfile(String sub, String email, boolean emailVerified, String name, String picture) {
    }
}
