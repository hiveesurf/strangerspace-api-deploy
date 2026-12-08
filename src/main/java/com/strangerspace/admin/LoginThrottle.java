package com.strangerspace.admin;

import com.strangerspace.common.ApiException;
import com.strangerspace.common.Hashes;
import com.strangerspace.config.AppProperties;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Counts failed operator sign-ins in Redis so the limits hold across every API replica.
 * The username-plus-network limit is the tight one. The per-username limit is loose on purpose,
 * so an attacker cannot lock a real operator out by guessing from many addresses.
 */
@Component
public class LoginThrottle {

    private static final Logger log = LoggerFactory.getLogger(LoginThrottle.class);
    private static final String PREFIX = "admin:login:fail:";

    private final StringRedisTemplate redis;
    private final AppProperties properties;

    public LoginThrottle(StringRedisTemplate redis, AppProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    public void assertAllowed(String username, String networkHash) {
        AppProperties.Admin admin = properties.getAdmin();
        if (count(networkKey(networkHash)) >= admin.getLoginMaxFailuresPerNetwork()
                || count(pairKey(username, networkHash)) >= admin.getLoginMaxFailuresPerUserAndNetwork()
                || count(userKey(username)) >= admin.getLoginMaxFailuresPerUser()) {
            log.warn("admin_login_throttled network={}", networkHash);
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "LOGIN_THROTTLED",
                    "Too many sign-in attempts. Wait " + admin.getLoginFailureWindow().toMinutes() + " minutes and try again.");
        }
    }

    public void recordFailure(String username, String networkHash) {
        Duration window = properties.getAdmin().getLoginFailureWindow();
        for (String key : List.of(networkKey(networkHash), pairKey(username, networkHash), userKey(username))) {
            Long value = redis.opsForValue().increment(key);
            if (value != null && value == 1L) {
                redis.expire(key, window);
            }
        }
        log.warn("admin_login_failed network={}", networkHash);
    }

    public void recordSuccess(String username, String networkHash) {
        redis.delete(List.of(pairKey(username, networkHash), userKey(username)));
    }

    /** A TOTP code is valid for about 90 seconds; refuse a second use of the same code. */
    public boolean claimTotp(String userId, String code) {
        Boolean first = redis.opsForValue().setIfAbsent("admin:totp:used:" + userId + ":" + code, "1", Duration.ofMinutes(3));
        return Boolean.TRUE.equals(first);
    }

    private long count(String key) {
        String value = redis.opsForValue().get(key);
        return value == null ? 0 : Long.parseLong(value);
    }

    private static String networkKey(String networkHash) {
        return PREFIX + "net:" + networkHash;
    }

    private static String userKey(String username) {
        return PREFIX + "user:" + userHash(username);
    }

    private static String pairKey(String username, String networkHash) {
        return PREFIX + "pair:" + userHash(username) + ":" + networkHash;
    }

    private static String userHash(String username) {
        String normalized = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        return Hashes.sha256(normalized).substring(0, 32);
    }
}
