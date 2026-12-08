package com.strangerspace.auth;

import com.strangerspace.common.ApiException;
import com.strangerspace.guest.GuestAuthentication;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

public final class UserAccounts {

    private UserAccounts() {
    }

    public static Optional<UserAccount> currentOptional() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof GuestAuthentication guestAuthentication) {
            return guestAuthentication.user();
        }
        return Optional.empty();
    }

    public static UserAccount require() {
        return currentOptional().orElseThrow(() ->
                new ApiException(HttpStatus.UNAUTHORIZED, "LOGIN_REQUIRED", "Sign in with Google to continue."));
    }
}
