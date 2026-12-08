package com.strangerspace.ads;

import com.strangerspace.common.Hashes;
import com.strangerspace.common.RedisKeys;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Chooses which posters a visitor sees and records what they saw. Frequency caps and live counters live in Redis
 * keyed by hashed anonymous identifiers; only per-day, per-country totals are persisted.
 */
@Service
public class AdService {

    private static final Logger log = LoggerFactory.getLogger(AdService.class);
    private static final Pattern CLIENT_ID = Pattern.compile("^[A-Za-z0-9_-]{16,64}$");
    private static final Duration LIVE_WINDOW = Duration.ofSeconds(30);
    private static final Duration SESSION_TTL = Duration.ofHours(12);
    private static final Duration EVER_TTL = Duration.ofDays(365);
    private static final Duration UNIQUES_TTL = Duration.ofDays(40);
    private static final Duration DAY_TTL = Duration.ofDays(3);

    private final AdCampaignRepository campaigns;
    private final StringRedisTemplate redis;
    private final JdbcTemplate jdbc;
    private final AdsProperties properties;
    private final Clock clock;
    private volatile List<AdCampaign> cached = List.of();
    private volatile Instant cachedAt = Instant.EPOCH;

    public AdService(AdCampaignRepository campaigns, StringRedisTemplate redis, JdbcTemplate jdbc, AdsProperties properties, Clock clock) {
        this.campaigns = campaigns;
        this.redis = redis;
        this.jdbc = jdbc;
        this.properties = properties;
        this.clock = clock;
    }

    /** Hashed anonymous identity of the visitor's device and browser session. Raw ids are never stored. */
    public record Viewer(String device, String session) {
    }

    public record ServedAd(UUID id, String imageUrl, String alt, String clickUrl, int displaySeconds, int width, int height,
                           String repeat, Integer remaining) {
    }

    public Viewer viewer(String deviceHeader, String sessionHeader, String fallback) {
        String device = valid(deviceHeader) ? hash("d|" + deviceHeader) : hash("n|" + fallback);
        String session = valid(sessionHeader) ? hash("s|" + sessionHeader) : device;
        return new Viewer(device, session);
    }

    /** Drops the cached campaign list; inside a transaction this waits for the commit so readers never re-cache stale rows. */
    public void invalidate() {
        cachedAt = Instant.EPOCH;
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cachedAt = Instant.EPOCH;
                }
            });
        }
    }

    /** Campaigns that could run right now on the landing page, before location and caps. */
    public List<AdCampaign> candidates() {
        Instant now = clock.instant();
        if (Duration.between(cachedAt, now).compareTo(properties.getCandidateCache()) >= 0) {
            cached = List.copyOf(campaigns.findByPlacementAndStatus(AdCampaign.Placement.LANDING, AdCampaign.Status.ACTIVE));
            cachedAt = now;
        }
        return cached.stream().filter(campaign -> campaign.liveAt(now)).toList();
    }

    /** Ordered rotation for a location, ignoring per-visitor caps. Used by the operator queue preview. */
    public List<AdCampaign> queueFor(GeoLocation location) {
        return AdTargeting.order(candidates().stream().filter(campaign -> AdTargeting.targets(campaign, location)).toList(),
                ThreadLocalRandom.current());
    }

    public List<ServedAd> serve(GeoLocation location, Viewer viewer) {
        String day = today();
        List<ServedAd> served = new ArrayList<>();
        for (AdCampaign campaign : queueFor(location)) {
            String id = campaign.getId().toString();
            String repeat = "loop";
            Integer remaining = null;
            switch (campaign.getFrequencyMode()) {
                case ONCE_PER_SESSION -> {
                    if (Boolean.TRUE.equals(redis.opsForSet().isMember(RedisKeys.adSession(viewer.session()), id))) {
                        continue;
                    }
                    repeat = "once";
                    remaining = 1;
                }
                case ONCE_EVER -> {
                    if (Boolean.TRUE.equals(redis.hasKey(RedisKeys.adCapEver(viewer.device(), id)))) {
                        continue;
                    }
                    repeat = "once";
                    remaining = 1;
                }
                case MAX_PER_DAY -> {
                    int limit = campaign.getFrequencyLimit() == null ? 1 : campaign.getFrequencyLimit();
                    String shown = redis.opsForValue().get(RedisKeys.adCapDay(viewer.device(), id, day));
                    int left = limit - (shown == null ? 0 : Integer.parseInt(shown));
                    if (left <= 0) {
                        continue;
                    }
                    repeat = "limited";
                    remaining = left;
                }
                default -> {
                    // EVERY_ROTATION: no cap
                }
            }
            served.add(new ServedAd(campaign.getId(), "/api/v1/ads/assets/" + campaign.getImageKey(), campaign.getAltText(),
                    campaign.getClickUrl(), campaign.getDisplaySeconds(),
                    campaign.getImageWidth() == null ? 0 : campaign.getImageWidth(),
                    campaign.getImageHeight() == null ? 0 : campaign.getImageHeight(), repeat, remaining));
        }
        return served;
    }

    /** Returns false when the campaign is not currently running, so stale clients cannot inflate numbers. */
    public boolean impression(UUID campaignId, GeoLocation location, Viewer viewer) {
        Optional<AdCampaign> found = running(campaignId);
        if (found.isEmpty()) {
            return false;
        }
        AdCampaign campaign = found.get();
        String id = campaignId.toString();
        String day = today();
        switch (campaign.getFrequencyMode()) {
            case ONCE_PER_SESSION -> {
                Long added = redis.opsForSet().add(RedisKeys.adSession(viewer.session()), id);
                redis.expire(RedisKeys.adSession(viewer.session()), SESSION_TTL);
                if (added == null || added == 0) {
                    return false;
                }
            }
            case ONCE_EVER -> {
                if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(RedisKeys.adCapEver(viewer.device(), id), "1", EVER_TTL))) {
                    return false;
                }
            }
            case MAX_PER_DAY -> {
                String key = RedisKeys.adCapDay(viewer.device(), id, day);
                Long shown = redis.opsForValue().increment(key);
                if (shown != null && shown == 1L) {
                    redis.expire(key, Duration.ofHours(26));
                }
                int limit = campaign.getFrequencyLimit() == null ? 1 : campaign.getFrequencyLimit();
                if (shown != null && shown > limit) {
                    return false;
                }
            }
            default -> {
                // EVERY_ROTATION: no cap
            }
        }
        count(id, day, "imp:" + location.countryOrUnknown());
        redis.opsForHyperLogLog().add(RedisKeys.adUniques(id, day), viewer.device());
        redis.expire(RedisKeys.adUniques(id, day), UNIQUES_TTL);
        markLive(id, viewer);
        return true;
    }

    public boolean click(UUID campaignId, GeoLocation location) {
        if (running(campaignId).isEmpty()) {
            return false;
        }
        count(campaignId.toString(), today(), "clk:" + location.countryOrUnknown());
        return true;
    }

    public void heartbeat(Collection<UUID> campaignIds, Viewer viewer) {
        List<UUID> running = candidates().stream().map(AdCampaign::getId).toList();
        campaignIds.stream().filter(running::contains).limit(10).forEach(id -> markLive(id.toString(), viewer));
    }

    public long viewingNow(UUID campaignId) {
        String key = RedisKeys.adLive(campaignId.toString());
        redis.opsForZSet().removeRangeByScore(key, 0, clock.millis() - LIVE_WINDOW.toMillis());
        Long size = redis.opsForZSet().zCard(key);
        return size == null ? 0 : size;
    }

    public long uniqueViewers(UUID campaignId, int days) {
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        String[] keys = new String[days];
        for (int i = 0; i < days; i++) {
            keys[i] = RedisKeys.adUniques(campaignId.toString(), today.minusDays(i).toString());
        }
        Long count = redis.opsForHyperLogLog().size(keys);
        return count == null ? 0 : count;
    }

    /** Impressions and clicks not yet written to Postgres, keyed by {@code imp:CC} / {@code clk:CC}. */
    public Map<Object, Object> pending(UUID campaignId, String day) {
        return redis.opsForHash().entries(RedisKeys.adDay(campaignId.toString(), day));
    }

    /**
     * Moves Redis day counters into {@code ad_daily_stats}. Each key is renamed before reading so increments that
     * arrive during the flush land in a fresh key and are picked up next time.
     */
    public void flush() {
        var dirty = redis.opsForSet().members(RedisKeys.adDirty());
        if (dirty == null) {
            return;
        }
        for (String entry : dirty) {
            redis.opsForSet().remove(RedisKeys.adDirty(), entry);
            int split = entry.indexOf('|');
            if (split < 0) {
                continue;
            }
            String campaignId = entry.substring(0, split);
            String day = entry.substring(split + 1);
            String source = RedisKeys.adDay(campaignId, day);
            String staging = source + ":flush:" + UUID.randomUUID();
            try {
                if (!Boolean.TRUE.equals(redis.renameIfAbsent(source, staging))) {
                    continue;
                }
            } catch (Exception missing) {
                continue;
            }
            Map<Object, Object> counters = redis.opsForHash().entries(staging);
            try {
                write(UUID.fromString(campaignId), LocalDate.parse(day), counters);
                redis.delete(staging);
            } catch (org.springframework.dao.DataIntegrityViolationException deleted) {
                redis.delete(staging);
            } catch (RuntimeException exception) {
                log.warn("ad_flush_failed campaign={} reason={}", campaignId, exception.getClass().getSimpleName());
                mergeBack(source, counters);
                redis.delete(staging);
                redis.opsForSet().add(RedisKeys.adDirty(), entry);
            }
        }
    }

    private void write(UUID campaignId, LocalDate day, Map<Object, Object> counters) {
        Map<String, long[]> byCountry = new java.util.HashMap<>();
        counters.forEach((field, value) -> {
            String name = String.valueOf(field);
            int split = name.indexOf(':');
            if (split < 0) {
                return;
            }
            long[] pair = byCountry.computeIfAbsent(name.substring(split + 1), key -> new long[2]);
            pair[name.startsWith("clk") ? 1 : 0] += Long.parseLong(String.valueOf(value));
        });
        for (Map.Entry<String, long[]> row : byCountry.entrySet()) {
            jdbc.update("""
                    INSERT INTO ad_daily_stats (campaign_id, day, country, impressions, clicks) VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT (campaign_id, day, country)
                    DO UPDATE SET impressions = ad_daily_stats.impressions + EXCLUDED.impressions,
                                  clicks = ad_daily_stats.clicks + EXCLUDED.clicks
                    """, campaignId, day, row.getKey(), row.getValue()[0], row.getValue()[1]);
        }
    }

    private void mergeBack(String source, Map<Object, Object> counters) {
        counters.forEach((field, value) -> redis.opsForHash().increment(source, String.valueOf(field), Long.parseLong(String.valueOf(value))));
        redis.expire(source, DAY_TTL);
    }

    private void count(String campaignId, String day, String field) {
        String key = RedisKeys.adDay(campaignId, day);
        redis.opsForHash().increment(key, field, 1);
        redis.expire(key, DAY_TTL);
        redis.opsForSet().add(RedisKeys.adDirty(), campaignId + "|" + day);
    }

    private void markLive(String campaignId, Viewer viewer) {
        String key = RedisKeys.adLive(campaignId);
        redis.opsForZSet().add(key, viewer.device(), clock.millis());
        redis.expire(key, LIVE_WINDOW.multipliedBy(2));
    }

    private Optional<AdCampaign> running(UUID campaignId) {
        return candidates().stream().filter(campaign -> Objects.equals(campaign.getId(), campaignId)).findFirst();
    }

    private String today() {
        return LocalDate.now(clock.withZone(ZoneOffset.UTC)).toString();
    }

    private static boolean valid(String value) {
        return value != null && CLIENT_ID.matcher(value).matches();
    }

    private static String hash(String value) {
        return Hashes.sha256("ad|" + value).substring(0, 32);
    }
}
