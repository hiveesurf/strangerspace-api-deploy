package com.strangerspace.guest;

import com.strangerspace.common.ApiException;
import com.strangerspace.common.Hashes;
import com.strangerspace.common.Ids;
import com.strangerspace.common.RedisKeys;
import com.strangerspace.common.TextSanitizer;
import com.strangerspace.config.AppProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;

@Service
public class GuestSessionService {

    private static final Logger log = LoggerFactory.getLogger(GuestSessionService.class);
    private final StringRedisTemplate redis;
    private final AppProperties properties;
    private final Clock clock;
    private final String pepper;

    public GuestSessionService(StringRedisTemplate redis, AppProperties properties, Clock clock, Environment environment) {
        this.redis = redis;
        this.properties = properties;
        this.clock = clock;
        String configured = properties.getSubjectPepper();
        boolean weak = configured == null || configured.isBlank() || configured.length() < 32 || configured.contains("change-me");
        if (weak && environment.matchesProfiles("prod")) {
            throw new IllegalStateException("GUEST_SUBJECT_PEPPER must be set to a random value of at least 32 characters in the prod profile.");
        }
        if (configured == null || configured.isBlank()) {
            this.pepper = Ids.secret();
            log.warn("guest_subject_pepper_missing action=ephemeral_pepper_generated");
        } else {
            this.pepper = configured;
        }
    }

    public IssuedSession issue() {
        return issue(null);
    }

    /** {@code country} is the coarse ISO country code used only for aggregate online counts. */
    public IssuedSession issue(String country) {
        String guestId = Ids.guestId();
        String secret = Ids.secret();
        Instant created = clock.instant();
        Duration ttl = remainingTtl(created);
        GuestSession session = persist(guestId, secret, DisplayNameGenerator.generate(), created, ttl);
        if (country != null && !country.isBlank()) {
            redis.opsForHash().put(RedisKeys.guestSession(guestId), "country", country);
        }
        return new IssuedSession(session, cookieValue(guestId, secret));
    }

    public Optional<GuestSession> authenticate(String rawCookie) {
        if (rawCookie == null || rawCookie.isBlank() || !rawCookie.contains(".")) {
            return Optional.empty();
        }
        int split = rawCookie.indexOf('.');
        String guestId = rawCookie.substring(0, split);
        String secret = rawCookie.substring(split + 1);
        if (!guestId.startsWith("g_") || secret.length() < 20) {
            return Optional.empty();
        }
        String key = RedisKeys.guestSession(guestId);
        Object secretHash = redis.opsForHash().get(key, "secretHash");
        if (!(secretHash instanceof String hash) || !Hashes.sha256Equals(secret, hash)) {
            return Optional.empty();
        }
        GuestSession session = read(guestId);
        if (session == null) {
            return Optional.empty();
        }
        if (session.createdAt().plus(properties.getGuest().getMaxLifetime()).isBefore(clock.instant())) {
            redis.delete(key);
            return Optional.empty();
        }
        touch(session);
        return Optional.of(session);
    }

    public GuestSession require(String rawCookie) {
        return authenticate(rawCookie).orElseThrow(() ->
                new ApiException(HttpStatus.UNAUTHORIZED, "GUEST_REQUIRED", "A temporary guest session is required."));
    }

    public GuestSession rename(GuestSession session, String requestedName) {
        String name = TextSanitizer.displayName(requestedName);
        if (!TextSanitizer.validDisplayName(name)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Display names must be 2-24 letters, numbers, or simple punctuation.");
        }
        String key = RedisKeys.guestSession(session.guestId());
        if (Boolean.FALSE.equals(redis.hasKey(key))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "GUEST_EXPIRED", "This guest session has expired.");
        }
        redis.opsForHash().put(key, "displayName", name);
        return new GuestSession(session.guestId(), session.subjectRef(), name, session.createdAt(), session.expiresAt(), session.region());
    }

    public void revoke(String rawCookie) {
        if (rawCookie == null || !rawCookie.contains(".")) {
            return;
        }
        String guestId = rawCookie.substring(0, rawCookie.indexOf('.'));
        Object subject = redis.opsForHash().get(RedisKeys.guestSession(guestId), "subjectRef");
        redis.delete(RedisKeys.guestSession(guestId));
        redis.delete(RedisKeys.guestPresence(guestId));
        if (subject != null) {
            redis.delete("subject:guest:" + subject);
        }
    }

    public void touchPresence(String guestId) {
        redis.opsForValue().set(RedisKeys.guestPresence(guestId), "1", properties.getMatchmaking().getHeartbeat());
        String queueKey = redis.opsForValue().get(RedisKeys.guestQueue(guestId));
        if (queueKey != null) {
            Duration ttl = properties.getMatchmaking().getQueueTtl();
            redis.expire(RedisKeys.guestQueue(guestId), ttl);
            redis.expire(RedisKeys.matchMeta(guestId), ttl);
            redis.expire(queueKey, ttl);
        }
    }

    public boolean presenceAlive(String guestId) {
        return Boolean.TRUE.equals(redis.hasKey(RedisKeys.guestPresence(guestId)));
    }

    public ResponseCookie cookie(String value, Duration maxAge) {
        return ResponseCookie.from(properties.getGuest().getCookieName(), value)
                .httpOnly(true)
                .secure(properties.isCookieSecure())
                .sameSite("Lax")
                .path("/")
                .maxAge(maxAge)
                .build();
    }

    public ResponseCookie clearCookie() {
        return cookie("", Duration.ZERO);
    }

    public String readCookie(jakarta.servlet.http.HttpServletRequest request) {
        if (request.getCookies() == null) {
            return null;
        }
        String name = properties.getGuest().getCookieName();
        for (jakarta.servlet.http.Cookie cookie : request.getCookies()) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private GuestSession persist(String guestId, String secret, String displayName, Instant created, Duration ttl) {
        String key = RedisKeys.guestSession(guestId);
        Instant expires = created.plus(ttl);
        Map<String, String> fields = Map.of(
                "secretHash", Hashes.sha256(secret),
                "displayName", displayName,
                "subjectRef", Hashes.hmac(pepper, guestId),
                "createdAt", created.toString(),
                "region", properties.getRegion()
        );
        redis.opsForHash().putAll(key, fields);
        redis.expire(key, ttl);
        redis.opsForValue().set("subject:guest:" + fields.get("subjectRef"), guestId, ttl);
        touchPresence(guestId);
        return new GuestSession(guestId, fields.get("subjectRef"), displayName, created, expires, properties.getRegion());
    }

    private GuestSession read(String guestId) {
        Map<Object, Object> fields = redis.opsForHash().entries(RedisKeys.guestSession(guestId));
        if (fields.isEmpty()) {
            return null;
        }
        Instant created = Instant.parse(String.valueOf(fields.get("createdAt")));
        Long ttlSeconds = redis.getExpire(RedisKeys.guestSession(guestId));
        Instant expires = ttlSeconds == null || ttlSeconds < 0
                ? created.plus(properties.getGuest().getTtl())
                : clock.instant().plusSeconds(ttlSeconds);
        return new GuestSession(
                guestId,
                String.valueOf(fields.get("subjectRef")),
                String.valueOf(fields.get("displayName")),
                created,
                expires,
                String.valueOf(fields.get("region"))
        );
    }

    private void touch(GuestSession session) {
        Duration ttl = remainingTtl(session.createdAt());
        if (ttl.isZero() || ttl.isNegative()) {
            redis.delete(RedisKeys.guestSession(session.guestId()));
            return;
        }
        redis.expire(RedisKeys.guestSession(session.guestId()), ttl);
        redis.expire("subject:guest:" + session.subjectRef(), ttl);
        touchPresence(session.guestId());
    }

    private Duration remainingTtl(Instant created) {
        Instant now = clock.instant();
        Instant hardStop = created.plus(properties.getGuest().getMaxLifetime());
        Duration untilHardStop = Duration.between(now, hardStop);
        if (untilHardStop.isNegative() || untilHardStop.isZero()) {
            return Duration.ZERO;
        }
        Duration configured = properties.getGuest().getTtl();
        return untilHardStop.compareTo(configured) < 0 ? untilHardStop : configured;
    }

    private String cookieValue(String guestId, String secret) {
        return guestId + "." + secret;
    }

    public record IssuedSession(GuestSession session, String cookieValue) {
    }

    public String subjectFor(String guestId) {
        return Hashes.hmac(pepper, guestId);
    }

    /** Peppered one-way hash for abuse signals (device id, network prefix); the raw value is never stored. */
    public String keyed(String value) {
        return Hashes.hmac(pepper, value);
    }

    /**
     * A single-use credential for the realtime socket. The socket may live on another origin than the page, where
     * the guest cookie is not sent, so the page fetches a ticket over the same-origin API and passes it in the URL.
     */
    public String socketTicket(GuestSession session) {
        String ticket = Ids.secret();
        redis.opsForValue().set("ws:ticket:" + Hashes.sha256(ticket), session.guestId(), SOCKET_TICKET_TTL);
        return ticket;
    }

    public Optional<GuestSession> redeemSocketTicket(String ticket) {
        if (ticket == null || ticket.length() < 20 || ticket.length() > 128) {
            return Optional.empty();
        }
        String guestId = redis.opsForValue().getAndDelete("ws:ticket:" + Hashes.sha256(ticket));
        return lookup(guestId);
    }

    private static final Duration SOCKET_TICKET_TTL = Duration.ofSeconds(60);

    public java.util.Optional<GuestSession> lookup(String guestId) {
        if (guestId == null || !guestId.startsWith("g_")) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.ofNullable(read(guestId));
    }
}
