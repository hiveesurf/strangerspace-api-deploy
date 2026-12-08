package com.strangerspace.connect;

import com.strangerspace.auth.UserAccounts;
import com.strangerspace.common.ApiException;
import com.strangerspace.common.Hashes;
import com.strangerspace.common.Ids;
import com.strangerspace.common.RedisKeys;
import com.strangerspace.config.AppProperties;
import com.strangerspace.guest.GuestSession;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class BondIdentityService {

    public static final String COOKIE_NAME = "ss_bond";
    private static final Duration COOKIE_MAX_AGE = Duration.ofDays(400);

    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;
    private final AppProperties properties;
    private final Clock clock;

    public BondIdentityService(JdbcTemplate jdbc, StringRedisTemplate redis, AppProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.redis = redis;
        this.properties = properties;
        this.clock = clock;
    }

    /** Ensures a durable bond cookie exists and links it to the current guest session. */
    public String ensureBond(HttpServletRequest request, HttpServletResponse response, GuestSession guest) {
        String existing = readCookie(request);
        Instant now = clock.instant();
        if (existing != null && existing.contains(".")) {
            int split = existing.indexOf('.');
            String bondId = existing.substring(0, split);
            String secret = existing.substring(split + 1);
            if (bondId.startsWith("b_") && secret.length() >= 20 && authenticate(bondId, secret)) {
                jdbc.update("update bond_identities set last_seen_at = ? where id = ?", java.sql.Timestamp.from(now), bondId);
                link(guest, bondId);
                response.addHeader(HttpHeaders.SET_COOKIE, cookie(bondId + "." + secret).toString());
                return bondId;
            }
        }
        String bondId = Ids.bondId();
        String secret = Ids.secret();
        jdbc.update(
                "insert into bond_identities (id, secret_hash, created_at, last_seen_at) values (?, ?, ?, ?)",
                bondId,
                Hashes.sha256(secret),
                java.sql.Timestamp.from(now),
                java.sql.Timestamp.from(now)
        );
        link(guest, bondId);
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(bondId + "." + secret).toString());
        return bondId;
    }

    public String requireBond(GuestSession guest) {
        String bondId = bondIdForGuest(guest.guestId());
        if (bondId == null || bondId.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BOND_REQUIRED", "Refresh the page to continue with Connect Again.");
        }
        refreshLink(guest.guestId(), bondId, guestTtl(guest));
        return bondId;
    }

    /** Connections / Connect Again / Bridge hosts must be signed in; bond is the account bond. */
    public String requireLoggedInBond(GuestSession guest) {
        var user = UserAccounts.currentOptional().orElseThrow(() ->
                new ApiException(HttpStatus.UNAUTHORIZED, "LOGIN_REQUIRED", "Sign in with Google to use Connections."));
        attachGuestToBond(guest, user.bondId());
        return user.bondId();
    }

    public void attachGuestToBond(GuestSession guest, String bondId) {
        link(guest, bondId);
    }

    /** Re-issues the durable bond cookie after an existing account takes over this browser session. */
    public void reissueBondCookie(HttpServletResponse response, String bondId) {
        Instant now = clock.instant();
        String secret = Ids.secret();
        int updated = jdbc.update(
                "update bond_identities set secret_hash = ?, last_seen_at = ? where id = ?",
                Hashes.sha256(secret),
                java.sql.Timestamp.from(now),
                bondId
        );
        if (updated == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "BOND_REQUIRED", "Refresh the page and sign in again.");
        }
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(bondId + "." + secret).toString());
    }

    public String bondIdForGuest(String guestId) {
        if (guestId == null || guestId.isBlank()) {
            return null;
        }
        return redis.opsForValue().get(RedisKeys.guestBond(guestId));
    }

    public String activeGuestIdForBond(String bondId) {
        if (bondId == null || bondId.isBlank()) {
            return null;
        }
        String guestId = redis.opsForValue().get(RedisKeys.bondGuest(bondId));
        if (guestId == null || guestId.isBlank()) {
            return null;
        }
        if (!Boolean.TRUE.equals(redis.hasKey(RedisKeys.guestSession(guestId)))) {
            return null;
        }
        return guestId;
    }

    private void link(GuestSession guest, String bondId) {
        Duration ttl = guestTtl(guest);
        String previousBond = redis.opsForValue().get(RedisKeys.guestBond(guest.guestId()));
        if (previousBond != null && !previousBond.equals(bondId)) {
            String mapped = redis.opsForValue().get(RedisKeys.bondGuest(previousBond));
            if (guest.guestId().equals(mapped)) {
                redis.delete(RedisKeys.bondGuest(previousBond));
            }
        }
        String previousGuest = redis.opsForValue().get(RedisKeys.bondGuest(bondId));
        if (previousGuest != null && !previousGuest.equals(guest.guestId())) {
            redis.delete(RedisKeys.guestBond(previousGuest));
        }
        refreshLink(guest.guestId(), bondId, ttl);
    }

    private void refreshLink(String guestId, String bondId, Duration ttl) {
        Duration safe = ttl == null || ttl.isNegative() || ttl.isZero() ? Duration.ofMinutes(5) : ttl;
        redis.opsForValue().set(RedisKeys.guestBond(guestId), bondId, safe);
        redis.opsForValue().set(RedisKeys.bondGuest(bondId), guestId, safe);
    }

    private boolean authenticate(String bondId, String secret) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select secret_hash from bond_identities where id = ?",
                bondId
        );
        if (rows.isEmpty()) {
            return false;
        }
        Object hash = rows.getFirst().get("secret_hash");
        return hash instanceof String expected && Hashes.sha256Equals(secret, expected);
    }

    private ResponseCookie cookie(String value) {
        return ResponseCookie.from(COOKIE_NAME, value)
                .httpOnly(true)
                .secure(properties.isCookieSecure())
                .sameSite("Lax")
                .path("/")
                .maxAge(COOKIE_MAX_AGE)
                .build();
    }

    private String readCookie(HttpServletRequest request) {
        if (request.getCookies() == null) {
            return null;
        }
        for (Cookie cookie : request.getCookies()) {
            if (COOKIE_NAME.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private Duration guestTtl(GuestSession guest) {
        Duration ttl = Duration.between(clock.instant(), guest.expiresAt());
        return ttl.isNegative() ? Duration.ZERO : ttl;
    }
}
