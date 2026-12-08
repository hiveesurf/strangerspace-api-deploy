package com.strangerspace.auth;

import com.strangerspace.guest.GuestAuthentication;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

public class UserAuthenticationFilter extends OncePerRequestFilter {

    private final AuthService auth;

    public UserAuthenticationFilter(AuthService auth) {
        this.auth = auth;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        Authentication existing = SecurityContextHolder.getContext().getAuthentication();
        if (existing instanceof GuestAuthentication guestAuthentication && guestAuthentication.user().isEmpty()) {
            String raw = auth.readCookie(request);
            if (raw != null) {
                auth.authenticate(raw).ifPresent(user ->
                        SecurityContextHolder.getContext().setAuthentication(
                                new GuestAuthentication(guestAuthentication.session(), user)
                        )
                );
            }
        }
        filterChain.doFilter(request, response);
    }
}
