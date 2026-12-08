package com.strangerspace.auth;

import com.strangerspace.ads.GeoIpService;
import com.strangerspace.ads.GeoLocation;
import com.strangerspace.common.ApiException;
import com.strangerspace.common.Hashes;
import com.strangerspace.common.Ids;
import com.strangerspace.config.AppProperties;
import com.strangerspace.common.TextSanitizer;
import com.strangerspace.connect.BondIdentityService;
import com.strangerspace.guest.GuestSession;
import com.strangerspace.guest.GuestSessionService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    private final JdbcTemplate jdbc;
    private final BondIdentityService bonds;
    private final GoogleIdTokenVerifierService googleTokens;
    private final GeoIpService geo;
    private final GuestSessionService guests;
    private final AppProperties properties;
    private final Clock clock;

    public AuthService(
            JdbcTemplate jdbc,
            BondIdentityService bonds,
            GoogleIdTokenVerifierService googleTokens,
            GeoIpService geo,
            GuestSessionService guests,
            AppProperties properties,
            Clock clock
    ) {
        this.jdbc = jdbc;
        this.bonds = bonds;
        this.googleTokens = googleTokens;
        this.geo = geo;
        this.guests = guests;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public UserView loginWithGoogle(
            GuestSession guest,
            String idToken,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        GoogleIdTokenVerifierService.GoogleProfile profile = googleTokens.verify(idToken);
        return issueSession(guest, profile.sub(), profile.email(), profile.emailVerified(), profile.name(), profile.picture(), request, response);
    }

    @Transactional
    public UserView loginForTest(
            GuestSession guest,
            String email,
            String displayName,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        if (!properties.getAuth().isTestLoginEnabled()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found.");
        }
        String safeEmail = email == null || email.isBlank() ? "test-" + guest.guestId() + "@example.invalid" : email.trim().toLowerCase();
        String sub = "test:" + Hashes.sha256(safeEmail);
        String name = displayName == null || displayName.isBlank() ? guest.displayName() : truncate(displayName, 120);
        return issueSession(guest, sub, safeEmail, true, name, null, request, response);
    }

    public Optional<UserAccount> authenticate(String rawCookie) {
        if (rawCookie == null || rawCookie.isBlank() || !rawCookie.contains(".")) {
            return Optional.empty();
        }
        int split = rawCookie.indexOf('.');
        String sessionId = rawCookie.substring(0, split);
        String secret = rawCookie.substring(split + 1);
        if (!sessionId.startsWith("us_") || secret.length() < 20) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                select s.id as session_id, s.secret_hash, s.expires_at,
                       u.id, u.google_sub, u.email, u.email_verified, u.display_name, u.avatar_url,
                       u.bond_id, u.created_at, u.last_login_at
                from user_sessions s
                join user_accounts u on u.id = s.user_id
                where s.id = ?
                """,
                sessionId
        );
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> row = rows.getFirst();
        Object hash = row.get("secret_hash");
        if (!(hash instanceof String expected) || !Hashes.sha256Equals(secret, expected)) {
            return Optional.empty();
        }
        Instant expiresAt = ((java.sql.Timestamp) row.get("expires_at")).toInstant();
        if (!now.isBefore(expiresAt)) {
            jdbc.update("delete from user_sessions where id = ?", sessionId);
            return Optional.empty();
        }
        return Optional.of(mapUser(row));
    }

    public Optional<UserAccount> currentFromRequest(HttpServletRequest request) {
        return authenticate(readCookie(request));
    }

    public UserView me(GuestSession guest) {
        UserAccount user = UserAccounts.require();
        bonds.attachGuestToBond(guest, user.bondId());
        return view(user);
    }

    @Transactional
    public UserView rename(GuestSession guest, String requestedName) {
        UserAccount user = UserAccounts.require();
        String name = TextSanitizer.displayName(requestedName);
        if (!TextSanitizer.validDisplayName(name)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Display names must be 2-24 letters, numbers, or simple punctuation.");
        }
        jdbc.update("update user_accounts set display_name = ? where id = ?", name, user.id());
        guests.rename(guest, name);
        bonds.attachGuestToBond(guest, user.bondId());
        return new UserView(user.id(), user.email(), name, user.avatarUrl(), true);
    }

    public void logout(HttpServletRequest request, HttpServletResponse response) {
        String raw = readCookie(request);
        if (raw != null && raw.contains(".")) {
            String sessionId = raw.substring(0, raw.indexOf('.'));
            if (sessionId.startsWith("us_")) {
                jdbc.update("delete from user_sessions where id = ?", sessionId);
            }
        }
        response.addHeader(HttpHeaders.SET_COOKIE, clearCookie().toString());
    }

    public String readCookie(HttpServletRequest request) {
        if (request.getCookies() == null) {
            return null;
        }
        String name = properties.getAuth().getCookieName();
        for (Cookie cookie : request.getCookies()) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private UserView issueSession(
            GuestSession guest,
            String googleSub,
            String email,
            boolean emailVerified,
            String displayName,
            String avatarUrl,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        Instant now = clock.instant();
        GeoLocation location = geo.locate(request.getRemoteAddr());
        String country = truncate(location.countryOrUnknown(), 8);
        String region = truncate(location.region(), 64);
        String city = truncate(location.city(), 120);
        List<Map<String, Object>> existing = jdbc.queryForList(
                "select id, bond_id from user_accounts where google_sub = ?",
                googleSub
        );
        String userId;
        String bondId;
        boolean signup = existing.isEmpty();
        // Public display name is the guest nickname, never the Google profile name.
        String safeName = truncate(guest.displayName(), 120);
        if (safeName == null || safeName.isBlank()) {
            safeName = truncate(displayName, 120);
        }
        String safeEmail = truncate(email, 320);
        String safeAvatar = truncate(avatarUrl, 500);
        if (signup) {
            bondId = bonds.ensureBond(request, response, guest);
            userId = Ids.userId();
            jdbc.update(
                    """
                    insert into user_accounts
                    (id, google_sub, email, email_verified, display_name, avatar_url, bond_id,
                     country, region, city, login_count, created_at, last_login_at)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?)
                    """,
                    userId,
                    googleSub,
                    safeEmail,
                    emailVerified,
                    safeName,
                    safeAvatar,
                    bondId,
                    country,
                    region,
                    city,
                    java.sql.Timestamp.from(now),
                    java.sql.Timestamp.from(now)
            );
        } else {
            userId = String.valueOf(existing.getFirst().get("id"));
            bondId = String.valueOf(existing.getFirst().get("bond_id"));
            jdbc.update(
                    """
                    update user_accounts
                    set email = ?, email_verified = ?, avatar_url = ?,
                        country = coalesce(?, country), region = coalesce(?, region), city = coalesce(?, city),
                        login_count = login_count + 1, last_login_at = ?
                    where id = ?
                    """,
                    safeEmail,
                    emailVerified,
                    safeAvatar,
                    country,
                    region,
                    city,
                    java.sql.Timestamp.from(now),
                    userId
            );
            bonds.attachGuestToBond(guest, bondId);
            bonds.reissueBondCookie(response, bondId);
        }

        LocalDate day = LocalDate.ofInstant(now, ZoneOffset.UTC);
        jdbc.update(
                """
                insert into user_login_events (user_id, logged_in_at, day, country, region, city, is_signup)
                values (?, ?, ?, ?, ?, ?, ?)
                """,
                userId,
                java.sql.Timestamp.from(now),
                java.sql.Date.valueOf(day),
                country,
                region,
                city,
                signup
        );

        Duration ttl = properties.getAuth().getSessionTtl();
        Instant expires = now.plus(ttl);
        String sessionId = Ids.userSessionId();
        String secret = Ids.secret();
        jdbc.update(
                "insert into user_sessions (id, user_id, secret_hash, created_at, expires_at) values (?, ?, ?, ?, ?)",
                sessionId,
                userId,
                Hashes.sha256(secret),
                java.sql.Timestamp.from(now),
                java.sql.Timestamp.from(expires)
        );
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(sessionId + "." + secret, ttl).toString());

        UserAccount account = new UserAccount(
                userId,
                googleSub,
                safeEmail,
                emailVerified,
                safeName,
                safeAvatar,
                bondId,
                now,
                now
        );
        return view(account);
    }

    private ResponseCookie cookie(String value, Duration maxAge) {
        return ResponseCookie.from(properties.getAuth().getCookieName(), value)
                .httpOnly(true)
                .secure(properties.isCookieSecure())
                .sameSite("Lax")
                .path("/")
                .maxAge(maxAge)
                .build();
    }

    private ResponseCookie clearCookie() {
        return cookie("", Duration.ZERO);
    }

    private static UserAccount mapUser(Map<String, Object> row) {
        return new UserAccount(
                String.valueOf(row.get("id")),
                String.valueOf(row.get("google_sub")),
                row.get("email") == null ? null : String.valueOf(row.get("email")),
                Boolean.TRUE.equals(row.get("email_verified")),
                row.get("display_name") == null ? null : String.valueOf(row.get("display_name")),
                row.get("avatar_url") == null ? null : String.valueOf(row.get("avatar_url")),
                String.valueOf(row.get("bond_id")),
                ((java.sql.Timestamp) row.get("created_at")).toInstant(),
                ((java.sql.Timestamp) row.get("last_login_at")).toInstant()
        );
    }

    private static UserView view(UserAccount user) {
        return new UserView(user.id(), user.email(), user.displayName(), user.avatarUrl(), true);
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    public record UserView(String id, String email, String displayName, String avatarUrl, boolean signedIn) {
    }
}
