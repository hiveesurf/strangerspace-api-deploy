package com.strangerspace.admin;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The rounded "people online" figure shown on the landing page. The exact count stays on the operator dashboard. */
@RestController
@RequestMapping("/api/v1/stats")
public class PublicStatsController {

    private static final Duration CACHE = Duration.ofSeconds(15);

    private final OperationsStats stats;
    private final Clock clock;
    private volatile long cached;
    private volatile Instant cachedAt = Instant.EPOCH;

    public PublicStatsController(OperationsStats stats, Clock clock) {
        this.stats = stats;
        this.clock = clock;
    }

    @GetMapping("/online")
    public ResponseEntity<Map<String, Long>> online() {
        Instant now = clock.instant();
        if (now.isAfter(cachedAt.plus(CACHE))) {
            cached = roundUp(stats.onlineTotal());
            cachedAt = now;
        }
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(CACHE).cachePublic()).body(Map.of("online", cached));
    }

    /** Smallest of 10, 20, 50, 100, 200, 500, 1000... at or above the count: 7 -> 10, 120 -> 200, 899 -> 1000, 0 stays 0. */
    static long roundUp(long count) {
        if (count <= 0) {
            return 0;
        }
        for (long scale = 10; ; scale *= 10) {
            for (long step : new long[] {1, 2, 5}) {
                if (step * scale >= count) {
                    return step * scale;
                }
            }
        }
    }
}
