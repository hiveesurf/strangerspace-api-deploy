package com.strangerspace.realtime;

import com.strangerspace.config.AppProperties;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Caps concurrent STOMP sessions per guest across all API instances.
 * Entries expire on their own so a crashed instance cannot lock a guest out for longer than the window.
 */
@Component
public class SocketLimiter {

    private static final Duration WINDOW = Duration.ofHours(2);

    /**
     * KEYS[1] sockets zset. ARGV: sessionId, nowMillis, cutoffMillis, max, ttlSeconds.
     */
    private static final DefaultRedisScript<Long> CLAIM = new DefaultRedisScript<>("""
            redis.call('ZREMRANGEBYSCORE', KEYS[1], 0, ARGV[3])
            if not redis.call('ZSCORE', KEYS[1], ARGV[1]) and redis.call('ZCARD', KEYS[1]) >= tonumber(ARGV[4]) then
              return 0
            end
            redis.call('ZADD', KEYS[1], ARGV[2], ARGV[1])
            redis.call('EXPIRE', KEYS[1], ARGV[5])
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;
    private final AppProperties properties;
    private final Clock clock;

    public SocketLimiter(StringRedisTemplate redis, AppProperties properties, Clock clock) {
        this.redis = redis;
        this.properties = properties;
        this.clock = clock;
    }

    public boolean claim(String guestId, String sessionId) {
        long now = clock.instant().toEpochMilli();
        Long ok = redis.execute(CLAIM, List.of(key(guestId)),
                sessionId,
                Long.toString(now),
                Long.toString(now - WINDOW.toMillis()),
                Integer.toString(properties.getRateLimit().getMaxSocketsPerGuest()),
                Long.toString(WINDOW.toSeconds()));
        return ok != null && ok == 1L;
    }

    public void release(String guestId, String sessionId) {
        redis.opsForZSet().remove(key(guestId), sessionId);
    }

    private static String key(String guestId) {
        return "guest:sockets:" + guestId;
    }
}
