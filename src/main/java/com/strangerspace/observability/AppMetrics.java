package com.strangerspace.observability;

import com.strangerspace.common.RedisKeys;
import com.strangerspace.matchmaking.MatchMode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class AppMetrics {

    /** Per-minute activity buckets kept only long enough to draw the operator charts. */
    public static final Duration ACTIVITY_RETENTION = Duration.ofHours(2);
    /** Daily rollups kept for about 14 months so month charts stay complete. */
    public static final Duration DAY_RETENTION = Duration.ofDays(420);
    /** Monthly rollups kept for several years. */
    public static final Duration MONTH_RETENTION = Duration.ofDays(1200);

    public static final List<String> ANALYTICS_FIELDS = List.of(
            "requests", "requeues", "matches", "matchFailed", "reports", "rateLimited",
            "videoOneToOne", "videoGroup3", "videoGroup4",
            "streamsCreated", "streamsLive",
            "streamCap1", "streamCap3", "streamCap10",
            "voiceCreated", "voiceCap2", "voiceCap4", "voiceCap8",
            // Match attempt journey (unique attempts, not every POST)
            "match_search_started", "match_queue_joined", "match_found",
            "connection_established", "match_search_cancelled", "match_timeout",
            "user_disconnected", "partner_disconnected", "media_failed",
            // Onboarding / safety funnel
            "ready_screen_viewed", "age_confirmed", "permission_granted", "permission_denied",
            "first_search_started", "blocks",
            // Connect Again + Bridge Rooms
            "connect_postcall_shown", "connect_again_selected", "connect_mutual", "connect_expired", "connect_withdrawn",
            "reconnect_invite_sent", "reconnect_accepted", "reconnect_declined",
            "connection_removed", "connection_blocked",
            "bridge_requested", "bridge_accepted", "bridge_declined", "bridge_cancelled",
            "bridge_created", "bridge_closed", "bridge_friend_invite", "bridge_friend_joined"
    );

    private static final int WAIT_SAMPLES = 500;

    private final Counter matchRequests;
    private final Counter matchSuccess;
    private final Counter matchFailed;
    private final Counter mediaTokenFailures;
    private final Counter reports;
    private final Counter rateLimited;
    private final Counter streamFailures;
    private final Timer queueWait;
    private final StringRedisTemplate redis;
    private final Clock clock;

    public AppMetrics(MeterRegistry registry, StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
        this.matchRequests = registry.counter("match.requests");
        this.matchSuccess = registry.counter("match.success");
        this.matchFailed = registry.counter("match.failed");
        this.mediaTokenFailures = registry.counter("media.token.failures");
        this.reports = registry.counter("moderation.reports");
        this.rateLimited = registry.counter("ratelimit.rejected");
        this.streamFailures = registry.counter("stream.failures");
        this.queueWait = registry.timer("match.queue.wait");
        registry.gauge("rooms.open", redis, template -> {
            Long size = template.opsForSet().size(RedisKeys.roomsOpen());
            return size == null ? 0d : size.doubleValue();
        });
        registry.gauge("streams.live", redis, template -> {
            Long size = template.opsForZSet().size(RedisKeys.streamDiscovery());
            return size == null ? 0d : size.doubleValue();
        });
    }

    public void matchRequest() {
        matchRequests.increment();
        bump("requests");
    }

    /** Identical prefs while already queued — does not count as a new search attempt. */
    public void matchRequeue() {
        bump("requeues");
    }

    public void journeyEvent(String event) {
        if (event == null || event.isBlank()) {
            return;
        }
        bump(event);
    }

    /** Connect Again / Bridge Room funnel counters (snake_case field names). */
    public void connectEvent(String event) {
        if (event == null || event.isBlank()) {
            return;
        }
        bump(event);
    }

    public void block() {
        bump("blocks");
    }

    public void matchSuccess() {
        matchSuccess.increment();
    }

    /** One room formed; records how long each member waited in the queue. */
    public void roomFormed(MatchMode mode, Iterable<Duration> waits) {
        bump("matches");
        bump(videoField(mode));
        long now = clock.millis();
        for (Duration wait : waits) {
            queueWait.record(wait.toMillis(), TimeUnit.MILLISECONDS);
            safely(() -> redis.opsForList().leftPush(RedisKeys.metricsWait(), now + ":" + wait.toMillis()));
        }
        safely(() -> redis.opsForList().trim(RedisKeys.metricsWait(), 0, WAIT_SAMPLES - 1));
    }

    public void matchFailed() {
        matchFailed.increment();
        bump("matchFailed");
    }

    public void mediaTokenFailure() {
        mediaTokenFailures.increment();
    }

    public void report() {
        reports.increment();
        bump("reports");
    }

    public void rateLimited() {
        rateLimited.increment();
        bump("rateLimited");
    }

    public void streamFailure() {
        streamFailures.increment();
    }

    public void streamCreated(int maxViewers) {
        bump("streamsCreated");
        bump(streamCapField(maxViewers));
    }

    /** Counted once when a stream first reaches LIVE. */
    public void streamWentLive() {
        bump("streamsLive");
    }

    public void voiceRoomCreated(int maxParticipants) {
        bump("voiceCreated");
        bump(voiceCapField(maxParticipants));
    }

    public Timer queueWait() {
        return queueWait;
    }

    /** Process-lifetime Micrometer totals (reset on API restart). Prefer {@link #lifetimeTotals()} for dashboards. */
    public Map<String, Long> totals() {
        Map<String, Long> totals = new LinkedHashMap<>();
        totals.put("matchRequests", (long) matchRequests.count());
        totals.put("matchFailed", (long) matchFailed.count());
        totals.put("rateLimited", (long) rateLimited.count());
        totals.put("reports", (long) reports.count());
        totals.put("mediaTokenFailures", (long) mediaTokenFailures.count());
        totals.put("streamFailures", (long) streamFailures.count());
        return totals;
    }

    /** Durable counters stored in Redis. */
    public Map<String, Long> lifetimeTotals() {
        return readBucket(RedisKeys.metricsLifetime());
    }

    public Map<String, Long> dayTotals(LocalDate day) {
        return readBucket(RedisKeys.metricsDay(day.toString()));
    }

    public Map<String, Long> monthTotals(YearMonth month) {
        return readBucket(RedisKeys.metricsMonth(month.toString()));
    }

    private Map<String, Long> readBucket(String key) {
        Map<Object, Object> raw = redis.opsForHash().entries(key);
        Map<String, Long> result = new LinkedHashMap<>();
        for (String field : ANALYTICS_FIELDS) {
            Object value = raw.get(field);
            result.put(field, value == null ? 0L : Long.parseLong(String.valueOf(value)));
        }
        return result;
    }

    private void bump(String field) {
        if (field == null) {
            return;
        }
        safely(() -> {
            String minuteKey = RedisKeys.metricsMinute(clock.millis() / 60_000);
            redis.opsForHash().increment(minuteKey, field, 1);
            redis.expire(minuteKey, ACTIVITY_RETENTION);

            LocalDate day = LocalDate.now(clock.withZone(ZoneOffset.UTC));
            String dayKey = RedisKeys.metricsDay(day.toString());
            redis.opsForHash().increment(dayKey, field, 1);
            redis.expire(dayKey, DAY_RETENTION);

            YearMonth month = YearMonth.from(day);
            String monthKey = RedisKeys.metricsMonth(month.toString());
            redis.opsForHash().increment(monthKey, field, 1);
            redis.expire(monthKey, MONTH_RETENTION);

            redis.opsForHash().increment(RedisKeys.metricsLifetime(), field, 1);
        });
    }

    private static String videoField(MatchMode mode) {
        if (mode == null) {
            return null;
        }
        return switch (mode) {
            case ONE_TO_ONE -> "videoOneToOne";
            case GROUP_3 -> "videoGroup3";
            case GROUP_4 -> "videoGroup4";
        };
    }

    private static String streamCapField(int maxViewers) {
        return switch (maxViewers) {
            case 1 -> "streamCap1";
            case 3 -> "streamCap3";
            case 10 -> "streamCap10";
            default -> null;
        };
    }

    private static String voiceCapField(int maxParticipants) {
        return switch (maxParticipants) {
            case 2 -> "voiceCap2";
            case 4 -> "voiceCap4";
            case 8 -> "voiceCap8";
            default -> null;
        };
    }

    private static void safely(Runnable task) {
        try {
            task.run();
        } catch (RuntimeException ignored) {
            // Charts are best effort; a Redis hiccup must never fail a user request.
        }
    }
}
