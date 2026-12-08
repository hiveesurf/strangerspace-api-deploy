package com.strangerspace.moderation;

import com.strangerspace.common.ApiException;
import com.strangerspace.common.RedisKeys;
import com.strangerspace.observability.AppMetrics;
import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class RateLimiter {

    private final StringRedisTemplate redis;
    private final AppMetrics metrics;

    public RateLimiter(StringRedisTemplate redis, AppMetrics metrics) {
        this.redis = redis;
        this.metrics = metrics;
    }

    public void hit(String subjectHash, String action, int limit, Duration window) {
        if (subjectHash == null || subjectHash.isBlank()) {
            return;
        }
        String key = RedisKeys.rate(subjectHash, action);
        Long count = redis.opsForValue().increment(key);
        if (count != null && count == 1L) {
            redis.expire(key, window);
        }
        if (count != null && count > limit) {
            metrics.rateLimited();
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Too many requests. Try again shortly.");
        }
    }
}
