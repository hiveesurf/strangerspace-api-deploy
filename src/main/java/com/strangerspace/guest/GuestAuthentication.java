package com.strangerspace.guest;

import com.strangerspace.auth.UserAccount;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

public class GuestAuthentication extends AbstractAuthenticationToken {

    private final GuestSession session;
    private final UserAccount user;

    public GuestAuthentication(GuestSession session) {
        this(session, null);
    }

    public GuestAuthentication(GuestSession session, UserAccount user) {
        super(authorities(user));
        this.session = session;
        this.user = user;
        setAuthenticated(true);
    }

    private static List<GrantedAuthority> authorities(UserAccount user) {
        List<GrantedAuthority> authorities = new ArrayList<>(2);
        authorities.add(new SimpleGrantedAuthority("ROLE_GUEST"));
        if (user != null) {
            authorities.add(new SimpleGrantedAuthority("ROLE_USER"));
        }
        return authorities;
    }

    @Override
    public Object getCredentials() {
        return "";
    }

    @Override
    public Object getPrincipal() {
        return session.guestId();
    }

    public GuestSession session() {
        return session;
    }

    public Optional<UserAccount> user() {
        return Optional.ofNullable(user);
    }
}
