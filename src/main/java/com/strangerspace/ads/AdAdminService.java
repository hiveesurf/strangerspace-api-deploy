package com.strangerspace.ads;

import com.strangerspace.admin.AuditEvent;
import com.strangerspace.admin.AuditEventRepository;
import com.strangerspace.common.ApiException;
import com.strangerspace.common.CorrelationFilter;
import com.strangerspace.common.TextSanitizer;
import java.io.InputStream;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdAdminService {

    public static final int STATS_DAYS = 14;
    private static final int PENDING_DAYS = 3;
    private static final int MAX_TARGETS = 60;
    private static final Set<String> COUNTRIES = Set.of(Locale.getISOCountries());
    private static final Pattern REGION = Pattern.compile("^[A-Z]{2}/[A-Z0-9]{1,3}(/[\\p{L}0-9 .'-]{1,60})?$");

    private final AdCampaignRepository campaigns;
    private final AdAssetStore assets;
    private final AdService ads;
    private final AuditEventRepository audit;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public AdAdminService(AdCampaignRepository campaigns, AdAssetStore assets, AdService ads, AuditEventRepository audit, JdbcTemplate jdbc,
                          Clock clock) {
        this.campaigns = campaigns;
        this.assets = assets;
        this.ads = ads;
        this.audit = audit;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public record CampaignInput(String name, String altText, String clickUrl, Integer displaySeconds, Integer priority, String frequencyMode,
                                Integer frequencyLimit, List<String> targetCountries, List<String> targetRegions, Instant startsAt, Instant endsAt) {
    }

    public record Totals(long impressions, long clicks, long uniqueViewers, long viewingNow) {
        public double ctr() {
            return impressions == 0 ? 0 : (double) clicks / impressions;
        }
    }

    public record DayPoint(String day, long impressions, long clicks) {
    }

    public record CountryPoint(String country, long impressions, long clicks) {
    }

    public record Stats(Totals totals, List<DayPoint> series, List<CountryPoint> countries) {
    }

    public List<AdCampaign> list() {
        return campaigns.findAllByOrderByCreatedAtDesc();
    }

    public AdCampaign get(UUID id) {
        return campaigns.findById(id).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Campaign not found."));
    }

    @Transactional
    public AdCampaign create(CampaignInput input, String actor) {
        AdCampaign campaign = new AdCampaign();
        Instant now = clock.instant();
        campaign.setId(UUID.randomUUID());
        campaign.setPlacement(AdCampaign.Placement.LANDING);
        campaign.setStatus(AdCampaign.Status.DRAFT);
        campaign.setCreatedBy(actor);
        campaign.setCreatedAt(now);
        apply(campaign, input);
        campaign.setUpdatedAt(now);
        campaigns.save(campaign);
        record(actor, "ad.created", campaign, summary(campaign));
        return campaign;
    }

    @Transactional
    public AdCampaign update(UUID id, CampaignInput input, String actor) {
        AdCampaign campaign = get(id);
        apply(campaign, input);
        campaign.setUpdatedAt(clock.instant());
        campaigns.save(campaign);
        ads.invalidate();
        record(actor, "ad.updated", campaign, summary(campaign));
        return campaign;
    }

    @Transactional
    public AdCampaign setStatus(UUID id, String status, String actor) {
        AdCampaign campaign = get(id);
        AdCampaign.Status next = parse(AdCampaign.Status.class, status, "status");
        if (next == AdCampaign.Status.ACTIVE && campaign.getImageKey() == null) {
            throw new ApiException(HttpStatus.CONFLICT, "POSTER_REQUIRED", "Upload a poster before starting this campaign.");
        }
        campaign.setStatus(next);
        campaign.setUpdatedAt(clock.instant());
        campaigns.save(campaign);
        ads.invalidate();
        record(actor, next == AdCampaign.Status.ACTIVE ? "ad.started" : "ad.paused", campaign, "status=" + next);
        return campaign;
    }

    @Transactional
    public AdCampaign uploadImage(UUID id, InputStream body, String actor) {
        AdCampaign campaign = get(id);
        AdAssetStore.StoredImage stored = assets.store(body);
        String previous = campaign.getImageKey();
        campaign.setImageKey(stored.key());
        campaign.setImageType(stored.contentType());
        campaign.setImageWidth(stored.width());
        campaign.setImageHeight(stored.height());
        campaign.setUpdatedAt(clock.instant());
        campaigns.save(campaign);
        assets.delete(previous);
        ads.invalidate();
        record(actor, "ad.poster_uploaded", campaign, stored.contentType() + " " + stored.width() + "x" + stored.height());
        return campaign;
    }

    @Transactional
    public void delete(UUID id, String actor) {
        AdCampaign campaign = get(id);
        campaigns.delete(campaign);
        assets.delete(campaign.getImageKey());
        ads.invalidate();
        record(actor, "ad.deleted", campaign, campaign.getName());
    }

    public Map<UUID, Totals> totals(List<AdCampaign> list) {
        Map<UUID, long[]> sums = new HashMap<>();
        jdbc.query("SELECT campaign_id, SUM(impressions), SUM(clicks) FROM ad_daily_stats GROUP BY campaign_id", row -> {
            sums.put(row.getObject(1, UUID.class), new long[]{row.getLong(2), row.getLong(3)});
        });
        Map<UUID, Totals> result = new HashMap<>();
        for (AdCampaign campaign : list) {
            long[] sum = sums.getOrDefault(campaign.getId(), new long[2]);
            long impressions = sum[0];
            long clicks = sum[1];
            for (String day : recentDays(PENDING_DAYS)) {
                long[] pending = pendingTotals(ads.pending(campaign.getId(), day));
                impressions += pending[0];
                clicks += pending[1];
            }
            result.put(campaign.getId(), new Totals(impressions, clicks, ads.uniqueViewers(campaign.getId(), STATS_DAYS),
                    ads.viewingNow(campaign.getId())));
        }
        return result;
    }

    public Stats stats(UUID id) {
        AdCampaign campaign = get(id);
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        LocalDate from = today.minusDays(STATS_DAYS - 1);
        Map<String, long[]> byDay = new LinkedHashMap<>();
        for (int i = STATS_DAYS - 1; i >= 0; i--) {
            byDay.put(today.minusDays(i).toString(), new long[2]);
        }
        Map<String, long[]> byCountry = new HashMap<>();
        jdbc.query("SELECT day, country, impressions, clicks FROM ad_daily_stats WHERE campaign_id = ? AND day >= ?", row -> {
            String day = row.getObject(1, LocalDate.class).toString();
            addDay(byDay, day, row.getLong(3), row.getLong(4));
            addCountry(byCountry, row.getString(2), row.getLong(3), row.getLong(4));
        }, id, from);
        for (String day : recentDays(PENDING_DAYS)) {
            ads.pending(id, day).forEach((field, value) -> {
                String name = String.valueOf(field);
                int split = name.indexOf(':');
                if (split < 0) {
                    return;
                }
                long count = Long.parseLong(String.valueOf(value));
                boolean click = name.startsWith("clk");
                addDay(byDay, day, click ? 0 : count, click ? count : 0);
                addCountry(byCountry, name.substring(split + 1), click ? 0 : count, click ? count : 0);
            });
        }
        List<DayPoint> series = byDay.entrySet().stream()
                .map(entry -> new DayPoint(entry.getKey(), entry.getValue()[0], entry.getValue()[1])).toList();
        List<CountryPoint> countries = byCountry.entrySet().stream()
                .map(entry -> new CountryPoint(entry.getKey(), entry.getValue()[0], entry.getValue()[1]))
                .sorted(Comparator.comparingLong(CountryPoint::impressions).reversed())
                .limit(12)
                .toList();
        return new Stats(totals(List.of(campaign)).get(id), series, countries);
    }

    private void apply(AdCampaign campaign, CampaignInput input) {
        if (input == null) {
            throw invalid("Campaign details are required.");
        }
        String name = TextSanitizer.title(input.name() == null ? "" : input.name(), 120);
        if (name.isBlank()) {
            throw invalid("Give the campaign a name.");
        }
        String alt = TextSanitizer.title(input.altText() == null ? "" : input.altText(), 200);
        if (alt.isBlank()) {
            throw invalid("Describe the poster for screen readers (alt text).");
        }
        campaign.setName(name);
        campaign.setAltText(alt);
        campaign.setClickUrl(clickUrl(input.clickUrl()));
        int seconds = input.displaySeconds() == null ? 8 : input.displaySeconds();
        if (seconds < 3 || seconds > 30) {
            throw invalid("Display time must be between 3 and 30 seconds.");
        }
        campaign.setDisplaySeconds(seconds);
        int priority = input.priority() == null ? 50 : input.priority();
        if (priority < 0 || priority > 100) {
            throw invalid("Priority must be between 0 and 100.");
        }
        campaign.setPriority(priority);
        AdCampaign.Frequency frequency = input.frequencyMode() == null ? AdCampaign.Frequency.EVERY_ROTATION
                : parse(AdCampaign.Frequency.class, input.frequencyMode(), "frequency");
        campaign.setFrequencyMode(frequency);
        if (frequency == AdCampaign.Frequency.MAX_PER_DAY) {
            int limit = input.frequencyLimit() == null ? 3 : input.frequencyLimit();
            if (limit < 1 || limit > 100) {
                throw invalid("Daily limit must be between 1 and 100.");
            }
            campaign.setFrequencyLimit(limit);
        } else {
            campaign.setFrequencyLimit(null);
        }
        campaign.setTargetCountries(countries(input.targetCountries()));
        campaign.setTargetRegions(regions(input.targetRegions()));
        if (input.startsAt() != null && input.endsAt() != null && !input.endsAt().isAfter(input.startsAt())) {
            throw invalid("The end date must be after the start date.");
        }
        campaign.setStartsAt(input.startsAt());
        campaign.setEndsAt(input.endsAt());
    }

    static String clickUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        try {
            URI uri = new URI(trimmed);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getHost().isBlank()
                    || uri.getUserInfo() != null || trimmed.length() > 500) {
                throw invalid("The link must be a full https:// address.");
            }
            return uri.toString();
        } catch (java.net.URISyntaxException exception) {
            throw invalid("The link must be a full https:// address.");
        }
    }

    private static String[] countries(List<String> raw) {
        if (raw == null) {
            return new String[0];
        }
        Set<String> result = new LinkedHashSet<>();
        for (String value : raw) {
            String code = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
            if (!COUNTRIES.contains(code)) {
                throw invalid("Unknown country code: " + value);
            }
            result.add(code);
        }
        if (result.size() > MAX_TARGETS) {
            throw invalid("Target at most " + MAX_TARGETS + " countries.");
        }
        return result.toArray(String[]::new);
    }

    private static String[] regions(List<String> raw) {
        if (raw == null) {
            return new String[0];
        }
        Set<String> result = new LinkedHashSet<>();
        for (String value : raw) {
            GeoLocation parsed = GeoLocation.parse(value);
            String normalized = parsed.country() == null ? "" : String.join("/",
                    Arrays.stream(new String[]{parsed.country(), parsed.region(), parsed.city()}).filter(part -> part != null).toList());
            if (!REGION.matcher(normalized).matches() || !COUNTRIES.contains(parsed.country())) {
                throw invalid("Regions look like IN/MH or IN/MH/Mumbai: " + value);
            }
            result.add(normalized);
        }
        if (result.size() > MAX_TARGETS) {
            throw invalid("Target at most " + MAX_TARGETS + " regions.");
        }
        return result.toArray(String[]::new);
    }

    private List<String> recentDays(int days) {
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        List<String> result = new ArrayList<>();
        for (int i = 0; i < days; i++) {
            result.add(today.minusDays(i).toString());
        }
        return result;
    }

    private static long[] pendingTotals(Map<Object, Object> pending) {
        long[] result = new long[2];
        pending.forEach((field, value) -> result[String.valueOf(field).startsWith("clk") ? 1 : 0] += Long.parseLong(String.valueOf(value)));
        return result;
    }

    private static void addDay(Map<String, long[]> byDay, String day, long impressions, long clicks) {
        long[] pair = byDay.get(day);
        if (pair != null) {
            pair[0] += impressions;
            pair[1] += clicks;
        }
    }

    private static void addCountry(Map<String, long[]> byCountry, String country, long impressions, long clicks) {
        long[] pair = byCountry.computeIfAbsent(country, key -> new long[2]);
        pair[0] += impressions;
        pair[1] += clicks;
    }

    private static String summary(AdCampaign campaign) {
        String where = campaign.getTargetCountries().length == 0 && campaign.getTargetRegions().length == 0 ? "everywhere"
                : String.join(",", campaign.getTargetCountries()) + (campaign.getTargetRegions().length == 0 ? "" : " " + String.join(",", campaign.getTargetRegions()));
        return campaign.getName() + " | " + where + " | " + campaign.getDisplaySeconds() + "s | " + campaign.getFrequencyMode()
                + (campaign.getFrequencyLimit() == null ? "" : "x" + campaign.getFrequencyLimit()) + " | p" + campaign.getPriority();
    }

    private void record(String actor, String action, AdCampaign campaign, String metadata) {
        AuditEvent event = new AuditEvent();
        event.setId(UUID.randomUUID());
        event.setActorReference(actor);
        event.setAction(action);
        event.setTargetReference("ad:" + campaign.getId());
        event.setOccurredAt(clock.instant());
        event.setCorrelationId(CorrelationFilter.current());
        event.setMetadata(metadata == null ? "" : metadata.substring(0, Math.min(metadata.length(), 1000)));
        audit.save(event);
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String raw, String field) {
        try {
            return Enum.valueOf(type, raw.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException exception) {
            throw invalid("Unknown " + field + ": " + raw);
        }
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }
}
