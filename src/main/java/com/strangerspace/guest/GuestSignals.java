package com.strangerspace.guest;

import com.strangerspace.common.ApiException;
import com.strangerspace.common.Ids;
import com.strangerspace.common.RedisKeys;
import com.strangerspace.config.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;

/**
 * Abuse signals that outlive a guest session: a browser device id (cookie mirrored in localStorage) and the
 * client network. Both are stored only as peppered hashes with a TTL. They carry the age gate, user blocks and
 * moderator restrictions across cookie resets. Network-wide effects stay short because many people can share
 * one address (mobile carriers, campuses).
 */
@Service
public class GuestSignals {

    public static final String DEVICE_COOKIE = "ll_device";
    public static final String DEVICE_HEADER = "X-Device-Id";

    static final Duration DEVICE_COOKIE_AGE = Duration.ofDays(400);
    static final Duration ADULT_DEVICE = Duration.ofDays(365);
    static final Duration UNDERAGE_DEVICE = Duration.ofDays(30);
    static final Duration UNDERAGE_NETWORK = Duration.ofHours(24);
    static final Duration BLOCK_DEVICE = Duration.ofDays(30);
    static final Duration BLOCK_NETWORK = Duration.ofDays(7);
    static final Duration BAN_DEVICE_MAX = Duration.ofDays(30);

    private static final Pattern DEVICE_ID = Pattern.compile("^[A-Za-z0-9_-]{16,64}$");

    public enum AgeStatus { ADULT, REQUIRED, LOCKED }

    public record Refs(String device, String network) {
    }

    private final StringRedisTemplate redis;
    private final GuestSessionService sessions;
    private final AppProperties properties;
    private final Clock clock;

    public GuestSignals(StringRedisTemplate redis, GuestSessionService sessions, AppProperties properties, Clock clock) {
        this.redis = redis;
        this.sessions = sessions;
        this.properties = properties;
        this.clock = clock;
    }

    /** Cookie first, then the localStorage copy the browser sends; a fresh id when neither is usable. */
    public String resolveDeviceId(HttpServletRequest request) {
        if (request.getCookies() != null) {
            for (jakarta.servlet.http.Cookie cookie : request.getCookies()) {
                if (DEVICE_COOKIE.equals(cookie.getName()) && valid(cookie.getValue())) {
                    return cookie.getValue();
                }
            }
        }
        String header = request.getHeader(DEVICE_HEADER);
        return valid(header) ? header : Ids.secret().replaceAll("[^A-Za-z0-9_-]", "").substring(0, 32);
    }

    public ResponseCookie deviceCookie(String deviceId) {
        return ResponseCookie.from(DEVICE_COOKIE, deviceId)
                .httpOnly(true)
                .secure(properties.isCookieSecure())
                .sameSite("Lax")
                .path("/")
                .maxAge(DEVICE_COOKIE_AGE)
                .build();
    }

    /** Records the device and network of a new session and carries over an earlier adult confirmation. */
    public void attach(GuestSession session, String deviceId, HttpServletRequest request) {
        String device = sessions.keyed("device|" + deviceId);
        String network = networkRef(request);
        String key = RedisKeys.guestSession(session.guestId());
        redis.opsForHash().put(key, "deviceRef", device);
        redis.opsForHash().put(key, "networkRef", network);
        if (Boolean.TRUE.equals(redis.hasKey(RedisKeys.ageAdult(device))) && !locked(device, network, true)) {
            redis.opsForHash().put(key, "age", AgeStatus.ADULT.name());
        }
    }

    /** People move between networks (wifi to mobile); keep the latest one for blocks and the age gate. */
    public void refreshNetwork(GuestSession session, HttpServletRequest request) {
        redis.opsForHash().put(RedisKeys.guestSession(session.guestId()), "networkRef", networkRef(request));
    }

    public AgeStatus ageStatus(GuestSession session) {
        Refs refs = refs(session.guestId()).orElse(new Refs("", ""));
        boolean adultDevice = !refs.device().isEmpty() && Boolean.TRUE.equals(redis.hasKey(RedisKeys.ageAdult(refs.device())));
        if (locked(refs.device(), refs.network(), adultDevice)) {
            return AgeStatus.LOCKED;
        }
        Object age = redis.opsForHash().get(RedisKeys.guestSession(session.guestId()), "age");
        return AgeStatus.ADULT.name().equals(age) ? AgeStatus.ADULT : AgeStatus.REQUIRED;
    }

    public AgeStatus confirmAge(GuestSession session, String birthDateRaw) {
        AgeStatus current = ageStatus(session);
        if (current != AgeStatus.REQUIRED) {
            return current;
        }
        LocalDate birthDate;
        try {
            birthDate = LocalDate.parse(birthDateRaw == null ? "" : birthDateRaw.trim());
        } catch (RuntimeException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Enter your date of birth.");
        }
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        int years = Period.between(birthDate, today).getYears();
        if (birthDate.isAfter(today) || years > 120) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Enter your real date of birth.");
        }
        Refs refs = refs(session.guestId()).orElse(new Refs("", ""));
        String key = RedisKeys.guestSession(session.guestId());
        if (years < 18) {
            if (!refs.device().isEmpty()) {
                redis.opsForValue().set(RedisKeys.ageLockDevice(refs.device()), "1", UNDERAGE_DEVICE);
            }
            if (!refs.network().isEmpty()) {
                redis.opsForValue().set(RedisKeys.ageLockNetwork(refs.network()), "1", UNDERAGE_NETWORK);
            }
            redis.opsForHash().put(key, "age", AgeStatus.LOCKED.name());
            return AgeStatus.LOCKED;
        }
        redis.opsForHash().put(key, "age", AgeStatus.ADULT.name());
        if (!refs.device().isEmpty()) {
            redis.opsForValue().set(RedisKeys.ageAdult(refs.device()), "1", ADULT_DEVICE);
        }
        return AgeStatus.ADULT;
    }

    public void assertAdult(GuestSession session) {
        if (!properties.getFeatures().isAgeGateEnabled()) {
            return;
        }
        switch (ageStatus(session)) {
            case ADULT -> { }
            case LOCKED -> throw new ApiException(HttpStatus.FORBIDDEN, "AGE_LOCKED", "LateTalk is for adults only. This browser cannot start chats right now.");
            case REQUIRED -> throw new ApiException(HttpStatus.FORBIDDEN, "AGE_REQUIRED", "Confirm your date of birth to continue.");
        }
    }

    /** Extends a person-to-person block to both devices and, for a shorter time, both networks. */
    public void block(String subjectRef, String targetRef) {
        Optional<Refs> mine = refsForSubject(subjectRef);
        Optional<Refs> theirs = refsForSubject(targetRef);
        if (mine.isEmpty() || theirs.isEmpty()) {
            return;
        }
        pair(RedisKeys.blockDevice(mine.get().device(), theirs.get().device()), BLOCK_DEVICE, mine.get().device(), theirs.get().device());
        pair(RedisKeys.blockNetwork(mine.get().network(), theirs.get().network()), BLOCK_NETWORK, mine.get().network(), theirs.get().network());
    }

    public boolean blocked(String subjectRef, String targetRef) {
        Optional<Refs> a = refsForSubject(subjectRef);
        Optional<Refs> b = refsForSubject(targetRef);
        if (a.isEmpty() || b.isEmpty()) {
            return false;
        }
        return exists(a.get().device(), b.get().device(), true) || exists(a.get().network(), b.get().network(), false);
    }

    /** Applies a moderator restriction to the person's device too, so a new cookie does not lift it. */
    public void banDevice(String subjectRef, String actionType, Duration ttl) {
        refsForSubject(subjectRef).ifPresent(refs -> {
            if (!refs.device().isEmpty()) {
                Duration capped = ttl == null || ttl.compareTo(BAN_DEVICE_MAX) > 0 ? BAN_DEVICE_MAX : ttl;
                redis.opsForValue().set(RedisKeys.banDevice(refs.device()), actionType, capped);
            }
        });
    }

    public void unbanDevice(String subjectRef) {
        refsForSubject(subjectRef).ifPresent(refs -> redis.delete(RedisKeys.banDevice(refs.device())));
    }

    /** The restriction type recorded against this subject's device, if any. */
    public Optional<String> deviceBan(String subjectRef) {
        return refsForSubject(subjectRef)
                .filter(refs -> !refs.device().isEmpty())
                .map(refs -> redis.opsForValue().get(RedisKeys.banDevice(refs.device())));
    }

    public Optional<Refs> refsForSubject(String subjectRef) {
        if (subjectRef == null) {
            return Optional.empty();
        }
        String guestId = redis.opsForValue().get("subject:guest:" + subjectRef);
        return guestId == null ? Optional.empty() : refs(guestId);
    }

    private Optional<Refs> refs(String guestId) {
        Object device = redis.opsForHash().get(RedisKeys.guestSession(guestId), "deviceRef");
        Object network = redis.opsForHash().get(RedisKeys.guestSession(guestId), "networkRef");
        if (device == null && network == null) {
            return Optional.empty();
        }
        return Optional.of(new Refs(device == null ? "" : device.toString(), network == null ? "" : network.toString()));
    }

    /** A device that already proved adult is not caught by a network lock someone else on that network triggered. */
    private boolean locked(String device, String network, boolean adultDevice) {
        if (!device.isEmpty() && Boolean.TRUE.equals(redis.hasKey(RedisKeys.ageLockDevice(device)))) {
            return true;
        }
        return !adultDevice && !network.isEmpty() && Boolean.TRUE.equals(redis.hasKey(RedisKeys.ageLockNetwork(network)));
    }

    private void pair(String key, Duration ttl, String a, String b) {
        if (a.isEmpty() || b.isEmpty() || a.equals(b)) {
            return;
        }
        redis.opsForValue().set(key, "1", ttl);
    }

    private boolean exists(String a, String b, boolean device) {
        if (a.isEmpty() || b.isEmpty() || a.equals(b)) {
            return false;
        }
        String forward = device ? RedisKeys.blockDevice(a, b) : RedisKeys.blockNetwork(a, b);
        String backward = device ? RedisKeys.blockDevice(b, a) : RedisKeys.blockNetwork(b, a);
        return Boolean.TRUE.equals(redis.hasKey(forward)) || Boolean.TRUE.equals(redis.hasKey(backward));
    }

    private String networkRef(HttpServletRequest request) {
        return sessions.keyed("net|" + networkPrefix(request.getRemoteAddr()));
    }

    /** IPv4 address as is; IPv6 cut to its /64, since one household or phone rotates through the rest. */
    static String networkPrefix(String address) {
        if (address == null || address.isBlank()) {
            return "unknown";
        }
        if (!address.contains(":")) {
            return address;
        }
        String[] parts = address.split(":", -1);
        StringBuilder prefix = new StringBuilder();
        for (int i = 0; i < Math.min(4, parts.length); i++) {
            prefix.append(parts[i].isEmpty() ? "0" : parts[i]).append(':');
        }
        return prefix.append("/64").toString();
    }

    private static boolean valid(String deviceId) {
        return deviceId != null && DEVICE_ID.matcher(deviceId).matches();
    }
}
