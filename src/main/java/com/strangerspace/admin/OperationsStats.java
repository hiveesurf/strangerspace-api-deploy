package com.strangerspace.admin;

import com.strangerspace.common.RedisKeys;
import com.strangerspace.config.AppProperties;
import com.strangerspace.matchmaking.MatchMode;
import com.strangerspace.moderation.AbuseReportRepository;
import com.strangerspace.moderation.ActionStatus;
import com.strangerspace.moderation.ModerationActionRepository;
import com.strangerspace.moderation.ReportStatus;
import com.strangerspace.observability.AppMetrics;
import com.strangerspace.streaming.StreamService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;

/**
 * Point-in-time numbers for the operator dashboard. Everything here is aggregate: no guest identities leave this class.
 */
@Service
public class OperationsStats {

    private static final int SERIES_MINUTES = 60;
    private static final int ANALYTICS_DAYS = 30;
    private static final int ANALYTICS_MONTHS = 12;
    private static final Duration WAIT_WINDOW = Duration.ofHours(1);
    private static final Duration MEDIA_PROBE_CACHE = Duration.ofSeconds(15);

    private final StringRedisTemplate redis;
    private final AppProperties properties;
    private final StreamService streams;
    private final AbuseReportRepository reports;
    private final ModerationActionRepository actions;
    private final AppMetrics metrics;
    private final Clock clock;
    private final Instant startedAt;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(1500)).build();
    private volatile Instant mediaCheckedAt = Instant.EPOCH;
    private volatile Map<String, Object> mediaHealth = Map.of();

    public OperationsStats(StringRedisTemplate redis, AppProperties properties, StreamService streams, AbuseReportRepository reports,
                           ModerationActionRepository actions, AppMetrics metrics, Clock clock) {
        this.redis = redis;
        this.properties = properties;
        this.streams = streams;
        this.reports = reports;
        this.actions = actions;
        this.metrics = metrics;
        this.clock = clock;
        this.startedAt = clock.instant();
    }

    /** Guests present right now, without the per-country lookups the dashboard needs. */
    public long onlineTotal() {
        long count = 0;
        try (Cursor<String> cursor = redis.scan(ScanOptions.scanOptions().match(RedisKeys.guestPresence("") + "*").count(1000).build())) {
            while (cursor.hasNext()) {
                cursor.next();
                count++;
            }
        }
        return count;
    }

    public Map<String, Object> snapshot() {
        Instant now = clock.instant();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("generatedAt", now.toString());
        result.put("startedAt", startedAt.toString());
        Map<String, Long> byCountry = onlineByCountry();
        result.put("online", byCountry.values().stream().mapToLong(Long::longValue).sum());
        result.put("onlineByCountry", byCountry);
        result.put("queues", queues(now));
        result.put("rooms", rooms());
        List<StreamService.OperatorStreamView> live = streams.operatorList();
        result.put("liveStreams", live.stream().filter(item -> "LIVE".equals(item.stream().status())).count());
        result.put("liveViewers", live.stream().mapToInt(item -> item.stream().viewers()).sum());
        result.put("wait", waits(now));
        result.put("series", series(now));
        result.put("totals", metrics.totals());
        result.put("moderation", Map.of(
                "openReports", reports.count((root, query, builder) -> builder.equal(root.get("status"), ReportStatus.OPEN)),
                "inReview", reports.count((root, query, builder) -> builder.equal(root.get("status"), ReportStatus.IN_REVIEW)),
                "reports24h", reports.countByCreatedAtAfter(now.minus(Duration.ofHours(24))),
                "activeRestrictions", actions.findAllActive(now, PageRequest.of(0, 1)).getTotalElements()
        ));
        result.put("health", health());
        return result;
    }

    /**
     * Historical usage for the Analytics tab: daily and monthly bars, lifetime totals,
     * plus a live snapshot of video / voice / streams right now.
     */
    public Map<String, Object> analytics() {
        Instant now = clock.instant();
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        YearMonth thisMonth = YearMonth.from(today);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("generatedAt", now.toString());
        result.put("timezone", "UTC");
        Map<String, Long> totals = metrics.lifetimeTotals();
        result.put("totals", totals);
        result.put("today", metrics.dayTotals(today));
        result.put("thisMonth", metrics.monthTotals(thisMonth));
        result.put("daily", dailySeries(today));
        result.put("monthly", monthlySeries(thisMonth));
        result.put("funnel", matchFunnel(totals));
        result.put("goals", Map.of(
                "medianWaitMs", 15_000,
                "searchToMatchRate", 0.80,
                "matchToConnectRate", 0.90
        ));
        List<StreamService.OperatorStreamView> liveStreams = streams.operatorList();
        result.put("live", Map.of(
                "video", rooms(),
                "voice", voiceRooms(),
                "streams", Map.of(
                        "live", liveStreams.stream().filter(item -> "LIVE".equals(item.stream().status())).count(),
                        "viewers", liveStreams.stream().mapToInt(item -> item.stream().viewers()).sum()
                )
        ));
        return result;
    }

    /** Honest match funnel: unique attempts → match → media, plus cancel/timeout/safety rates. */
    private Map<String, Object> matchFunnel(Map<String, Long> totals) {
        long attempts = totals.getOrDefault("match_search_started", 0L);
        long queueJoins = totals.getOrDefault("match_queue_joined", 0L);
        long found = totals.getOrDefault("match_found", 0L);
        long connected = totals.getOrDefault("connection_established", 0L);
        long cancelled = totals.getOrDefault("match_search_cancelled", 0L);
        long timedOut = totals.getOrDefault("match_timeout", 0L);
        long mediaFailed = totals.getOrDefault("media_failed", 0L);
        long requeues = totals.getOrDefault("requeues", 0L);
        long rooms = totals.getOrDefault("matches", 0L);
        long reports = totals.getOrDefault("reports", 0L);
        long blocks = totals.getOrDefault("blocks", 0L);
        Map<String, Object> funnel = new LinkedHashMap<>();
        funnel.put("attempts", attempts);
        funnel.put("queueJoins", queueJoins);
        funnel.put("matchFound", found);
        funnel.put("connectionEstablished", connected);
        funnel.put("cancelled", cancelled);
        funnel.put("timedOut", timedOut);
        funnel.put("mediaFailed", mediaFailed);
        funnel.put("requeues", requeues);
        funnel.put("roomsFormed", rooms);
        funnel.put("searchToMatchRate", rate(found, attempts));
        funnel.put("matchToConnectRate", rate(connected, found));
        funnel.put("cancelRate", rate(cancelled, attempts));
        funnel.put("timeoutRate", rate(timedOut, attempts));
        funnel.put("reportsPer100Calls", rooms == 0 ? 0.0 : Math.round(reports * 10000.0 / rooms) / 100.0);
        funnel.put("blocks", blocks);
        funnel.put("readyScreenViewed", totals.getOrDefault("ready_screen_viewed", 0L));
        funnel.put("ageConfirmed", totals.getOrDefault("age_confirmed", 0L));
        funnel.put("permissionGranted", totals.getOrDefault("permission_granted", 0L));
        funnel.put("permissionDenied", totals.getOrDefault("permission_denied", 0L));
        funnel.put("firstSearchStarted", totals.getOrDefault("first_search_started", 0L));
        funnel.put("wait", waits(clock.instant()));
        return funnel;
    }

    private static double rate(long numerator, long denominator) {
        if (denominator <= 0) {
            return 0.0;
        }
        return Math.round(numerator * 10000.0 / denominator) / 10000.0;
    }

    private List<Map<String, Object>> dailySeries(LocalDate today) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (int offset = ANALYTICS_DAYS - 1; offset >= 0; offset--) {
            LocalDate day = today.minusDays(offset);
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("day", day.toString());
            point.putAll(metrics.dayTotals(day));
            result.add(point);
        }
        return result;
    }

    private List<Map<String, Object>> monthlySeries(YearMonth thisMonth) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (int offset = ANALYTICS_MONTHS - 1; offset >= 0; offset--) {
            YearMonth month = thisMonth.minusMonths(offset);
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("month", month.toString());
            point.putAll(metrics.monthTotals(month));
            result.add(point);
        }
        return result;
    }

    private Map<String, Object> voiceRooms() {
        Map<String, Integer> byCapacity = new LinkedHashMap<>();
        byCapacity.put("2", 0);
        byCapacity.put("4", 0);
        byCapacity.put("8", 0);
        int people = 0;
        int total = 0;
        Set<String> open = redis.opsForZSet().range(RedisKeys.voiceDiscovery(), 0, 499);
        if (open != null) {
            for (String roomId : open) {
                Object status = redis.opsForHash().get(RedisKeys.voiceRoom(roomId), "status");
                if (!"OPEN".equals(String.valueOf(status))) {
                    continue;
                }
                total++;
                Object capacity = redis.opsForHash().get(RedisKeys.voiceRoom(roomId), "maxParticipants");
                if (capacity != null) {
                    byCapacity.merge(String.valueOf(capacity), 1, Integer::sum);
                }
                Long members = redis.opsForZSet().size(RedisKeys.voiceMembers(roomId));
                people += members == null ? 0 : members.intValue();
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("people", people);
        result.put("byCapacity", byCapacity);
        return result;
    }

    private Map<String, Object> queues(Instant now) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (MatchMode mode : MatchMode.values()) {
            Set<ZSetOperations.TypedTuple<String>> entries = redis.opsForZSet()
                    .rangeWithScores(RedisKeys.matchQueue(mode.name(), properties.getRegion()), 0, 499);
            int waiting = 0;
            long oldest = 0;
            if (entries != null) {
                for (ZSetOperations.TypedTuple<String> entry : entries) {
                    if (entry.getValue() == null || !Boolean.TRUE.equals(redis.hasKey(RedisKeys.guestPresence(entry.getValue())))) {
                        continue;
                    }
                    waiting++;
                    if (entry.getScore() != null) {
                        long age = now.toEpochMilli() - entry.getScore().longValue();
                        oldest = Math.max(oldest, age);
                    }
                }
            }
            result.put(mode.name(), Map.of("waiting", waiting, "size", mode.size(), "oldestMs", oldest));
        }
        return result;
    }

    private Map<String, Object> rooms() {
        Map<String, Integer> byMode = new LinkedHashMap<>();
        for (MatchMode mode : MatchMode.values()) {
            byMode.put(mode.name(), 0);
        }
        int people = 0;
        Set<String> open = redis.opsForSet().members(RedisKeys.roomsOpen());
        if (open != null) {
            for (String roomId : open) {
                Object mode = redis.opsForHash().get(RedisKeys.roomState(roomId), "mode");
                if (mode != null) {
                    byMode.merge(String.valueOf(mode), 1, Integer::sum);
                }
                Long members = redis.opsForSet().size(RedisKeys.roomMembers(roomId));
                people += members == null ? 0 : members.intValue();
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", open == null ? 0 : open.size());
        result.put("people", people);
        result.put("byMode", byMode);
        return result;
    }

    private Map<String, Object> waits(Instant now) {
        List<String> raw = redis.opsForList().range(RedisKeys.metricsWait(), 0, -1);
        long cutoff = now.minus(WAIT_WINDOW).toEpochMilli();
        List<Long> samples = new ArrayList<>();
        if (raw != null) {
            for (String entry : raw) {
                int split = entry.indexOf(':');
                if (split < 0) {
                    continue;
                }
                try {
                    if (Long.parseLong(entry.substring(0, split)) >= cutoff) {
                        samples.add(Long.parseLong(entry.substring(split + 1)));
                    }
                } catch (NumberFormatException ignored) {
                    // skip malformed sample
                }
            }
        }
        samples.sort(Long::compare);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("samples", samples.size());
        result.put("avgMs", samples.isEmpty() ? 0 : Math.round(samples.stream().mapToLong(Long::longValue).average().orElse(0)));
        result.put("p50Ms", percentile(samples, 0.5));
        result.put("p90Ms", percentile(samples, 0.9));
        result.put("maxMs", samples.isEmpty() ? 0 : samples.getLast());
        return result;
    }

    private static long percentile(List<Long> sorted, double rank) {
        if (sorted.isEmpty()) {
            return 0;
        }
        int index = (int) Math.ceil(rank * sorted.size()) - 1;
        return sorted.get(Math.min(Math.max(index, 0), sorted.size() - 1));
    }

    private List<Map<String, Object>> series(Instant now) {
        long currentMinute = now.toEpochMilli() / 60_000;
        List<Map<String, Object>> result = new ArrayList<>();
        for (long minute = currentMinute - SERIES_MINUTES + 1; minute <= currentMinute; minute++) {
            Map<Object, Object> bucket = redis.opsForHash().entries(RedisKeys.metricsMinute(minute));
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("at", Instant.ofEpochMilli(minute * 60_000).toString());
            for (String field : List.of("requests", "matches", "reports", "rateLimited", "matchFailed")) {
                Object value = bucket.get(field);
                point.put(field, value == null ? 0 : Long.parseLong(String.valueOf(value)));
            }
            result.add(point);
        }
        return result;
    }

    private Map<String, Object> health() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("redis", probe(() -> redis.execute((org.springframework.data.redis.core.RedisCallback<String>) connection -> connection.ping())));
        result.put("database", probe(() -> actions.findByStatusOrderByIssuedAtDesc(ActionStatus.ACTIVE, PageRequest.of(0, 1))));
        result.put("media", media());
        return result;
    }

    private Map<String, Object> media() {
        if (!properties.getMedia().configured()) {
            return Map.of("ok", false, "detail", "not configured");
        }
        Instant now = clock.instant();
        if (Duration.between(mediaCheckedAt, now).compareTo(MEDIA_PROBE_CACHE) < 0 && !mediaHealth.isEmpty()) {
            return mediaHealth;
        }
        String url = properties.getMedia().getUrl().replaceFirst("^ws", "http");
        Map<String, Object> probed = probe(() -> {
            HttpResponse<Void> response = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(2)).GET().build(),
                    HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() >= 500) {
                throw new IllegalStateException("HTTP " + response.statusCode());
            }
            return response;
        });
        mediaHealth = probed;
        mediaCheckedAt = now;
        return probed;
    }

    /** Present guests grouped by the coarse country recorded at session creation, largest first. */
    private Map<String, Long> onlineByCountry() {
        List<String> guestIds = new ArrayList<>();
        String prefix = RedisKeys.guestPresence("");
        try (Cursor<String> cursor = redis.scan(ScanOptions.scanOptions().match(prefix + "*").count(1000).build())) {
            while (cursor.hasNext()) {
                guestIds.add(cursor.next().substring(prefix.length()));
            }
        }
        Map<String, Long> counts = new java.util.HashMap<>();
        if (!guestIds.isEmpty()) {
            List<Object> countries = redis.executePipelined((org.springframework.data.redis.core.RedisCallback<Object>) connection -> {
                byte[] field = "country".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                for (String guestId : guestIds) {
                    connection.hashCommands().hGet(RedisKeys.guestSession(guestId).getBytes(java.nio.charset.StandardCharsets.UTF_8), field);
                }
                return null;
            });
            for (Object country : countries) {
                String code = country == null ? "ZZ" : String.valueOf(country);
                counts.merge(code, 1L, Long::sum);
            }
        }
        Map<String, Long> sorted = new LinkedHashMap<>();
        counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .forEach(entry -> sorted.put(entry.getKey(), entry.getValue()));
        return sorted;
    }

    private interface Check {
        Object run() throws Exception;
    }

    private static Map<String, Object> probe(Check check) {
        long started = System.nanoTime();
        try {
            check.run();
            return Map.of("ok", true, "latencyMs", (System.nanoTime() - started) / 1_000_000);
        } catch (Exception exception) {
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return Map.of("ok", false, "detail", exception.getClass().getSimpleName());
        }
    }
}
