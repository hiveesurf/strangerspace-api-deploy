package com.strangerspace.moderation;

import com.strangerspace.common.Hashes;
import com.strangerspace.common.Ids;
import com.strangerspace.common.RedisKeys;
import com.strangerspace.config.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class NetworkSignal {

    private final StringRedisTemplate redis;
    private final Clock clock;

    public NetworkSignal(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    /**
     * Daily-rotating salted hash of the immediate peer address.
     * Used only for short-lived abuse limits, never as a permanent identity.
     */
    public String hash(HttpServletRequest request) {
        String day = LocalDate.now(clock).toString();
        String saltKey = RedisKeys.networkSalt(day);
        String salt = redis.opsForValue().get(saltKey);
        if (salt == null) {
            redis.opsForValue().setIfAbsent(saltKey, Ids.secret(), Duration.ofDays(2));
            salt = redis.opsForValue().get(saltKey);
        }
        String address = request.getRemoteAddr() == null ? "unknown" : request.getRemoteAddr();
        return Hashes.sha256(salt + "|" + address).substring(0, 32);
    }
}
