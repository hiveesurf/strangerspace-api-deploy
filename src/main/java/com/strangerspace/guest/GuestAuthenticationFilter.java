package com.strangerspace.guest;

import com.strangerspace.common.ApiException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

public class GuestAuthenticationFilter extends OncePerRequestFilter {

    private final GuestSessionService sessions;

    public GuestAuthenticationFilter(GuestSessionService sessions) {
        this.sessions = sessions;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        Authentication existing = SecurityContextHolder.getContext().getAuthentication();
        boolean adminRequest = request.getRequestURI().startsWith("/api/v1/admin");
        if (adminRequest && isOperator(existing)) {
            filterChain.doFilter(request, response);
            return;
        }
        String raw = sessions.readCookie(request);
        if (raw != null) {
            var session = sessions.authenticate(raw);
            if (session.isPresent() && !isOperator(existing)) {
                SecurityContextHolder.getContext().setAuthentication(new GuestAuthentication(session.get()));
            }
        }
        filterChain.doFilter(request, response);
    }

    public static GuestSession current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof GuestAuthentication guestAuthentication) {
            return guestAuthentication.session();
        }
        throw new ApiException(HttpStatus.UNAUTHORIZED, "GUEST_REQUIRED", "A temporary guest session is required.");
    }

    private boolean isOperator(Authentication authentication) {
        if (authentication == null) {
            return false;
        }
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            if ("ROLE_ADMIN".equals(authority.getAuthority()) || "ROLE_MODERATOR".equals(authority.getAuthority())) {
                return true;
            }
        }
        return false;
    }
}
