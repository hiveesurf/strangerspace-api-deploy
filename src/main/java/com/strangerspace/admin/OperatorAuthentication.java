package com.strangerspace.admin;

import java.util.List;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

public class OperatorAuthentication extends AbstractAuthenticationToken {

    // Stored in Redis-backed HTTP sessions shared by every API replica.
    private static final long serialVersionUID = 1L;

    private final String username;
    private final String role;

    public OperatorAuthentication(String username, String role) {
        super(List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        this.username = username;
        this.role = role;
        setAuthenticated(true);
    }

    @Override
    public Object getCredentials() {
        return "";
    }

    @Override
    public Object getPrincipal() {
        return username;
    }

    public String role() {
        return role;
    }
}
