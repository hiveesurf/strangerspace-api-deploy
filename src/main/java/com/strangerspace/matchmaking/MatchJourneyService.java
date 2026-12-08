package com.strangerspace.matchmaking;

import com.strangerspace.common.Ids;
import com.strangerspace.common.RedisKeys;
import com.strangerspace.config.AppProperties;
import com.strangerspace.observability.AppMetrics;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Records one match attempt journey so operators can see search → match → media, not just enqueue POSTs.
 */
@Service
public class MatchJourneyService {

    public static final String SEARCH_STARTED = "match_search_started";
    public static final String QUEUE_JOINED = "match_queue_joined";
    public static final String MATCH_FOUND = "match_found";
    public static final String CONNECTION_ESTABLISHED = "connection_established";
    public static final String SEARCH_CANCELLED = "match_search_cancelled";
    public static final String MATCH_TIMEOUT = "match_timeout";
    public static final String USER_DISCONNECTED = "user_disconnected";
    public static final String PARTNER_DISCONNECTED = "partner_disconnected";
    public static final String MEDIA_FAILED = "media_failed";

    private static final Duration ATTEMPT_TTL = Duration.ofHours(6);

    private final StringRedisTemplate redis;
    private final AppMetrics metrics;
    private final Clock clock;
    private final AppProperties properties;

    public MatchJourneyService(StringRedisTemplate redis, AppMetrics metrics, Clock clock, AppProperties properties) {
        this.redis = redis;
        this.metrics = metrics;
        this.clock = clock;
        this.properties = properties;
    }

    public String newAttemptId() {
        return "a_" + Ids.randomHex(16);
    }

    public void bindGuest(String guestId, String attemptId) {
        if (guestId == null || attemptId == null || attemptId.isBlank()) {
            return;
        }
        redis.opsForValue().set(RedisKeys.guestAttempt(guestId), attemptId, properties.getMatchmaking().getQueueTtl());
    }

    public String attemptForGuest(String guestId) {
        String value = redis.opsForValue().get(RedisKeys.guestAttempt(guestId));
        return value == null || value.isBlank() ? "" : value;
    }

    public void clearGuest(String guestId) {
        redis.delete(RedisKeys.guestAttempt(guestId));
    }

    public void record(String attemptId, String guestId, String event, Map<String, String> extra) {
        if (attemptId == null || attemptId.isBlank() || event == null || event.isBlank()) {
            return;
        }
        String now = clock.instant().toString();
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("lastEvent", event);
        fields.put("updatedAt", now);
        if (guestId != null && !guestId.isBlank()) {
            fields.put("guestId", guestId);
        }
        if (extra != null) {
            fields.putAll(extra);
        }
        if (!redis.hasKey(RedisKeys.matchAttempt(attemptId))) {
            fields.put("startedAt", now);
            fields.putIfAbsent("attemptId", attemptId);
        }
        redis.opsForHash().putAll(RedisKeys.matchAttempt(attemptId), fields);
        redis.expire(RedisKeys.matchAttempt(attemptId), ATTEMPT_TTL);
        redis.opsForList().rightPush(RedisKeys.matchAttemptEvents(attemptId), now + ":" + event);
        redis.expire(RedisKeys.matchAttemptEvents(attemptId), ATTEMPT_TTL);
        metrics.journeyEvent(event);
    }
}
