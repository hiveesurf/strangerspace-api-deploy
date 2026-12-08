package com.strangerspace.ads;

import com.strangerspace.admin.OperatorAuthentication;
import com.strangerspace.common.ApiException;
import com.strangerspace.config.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/ads")
public class AdminAdsController {

    private static final List<Map<String, String>> COUNTRY_LIST = Arrays.stream(Locale.getISOCountries())
            .map(code -> Map.of("code", code, "name", Locale.of("", code).getDisplayCountry(Locale.ENGLISH)))
            .sorted(Comparator.comparing(entry -> entry.get("name")))
            .toList();

    private final AdAdminService admin;
    private final AdService ads;
    private final GeoIpService geo;
    private final AppProperties properties;

    public AdminAdsController(AdAdminService admin, AdService ads, GeoIpService geo, AppProperties properties) {
        this.admin = admin;
        this.ads = ads;
        this.geo = geo;
        this.properties = properties;
    }

    @GetMapping
    public List<CampaignView> list() {
        current();
        List<AdCampaign> campaigns = admin.list();
        Map<UUID, AdAdminService.Totals> totals = admin.totals(campaigns);
        return campaigns.stream().map(campaign -> CampaignView.from(campaign, totals.get(campaign.getId()))).toList();
    }

    @GetMapping("/meta")
    public Map<String, Object> meta() {
        current();
        return Map.of("geoAvailable", geo.available(), "adsEnabled", properties.getFeatures().isAdsEnabled(), "countries", COUNTRY_LIST);
    }

    @GetMapping("/queue")
    public List<QueueItem> queue(@RequestParam(required = false) String location) {
        current();
        int position = 0;
        int offset = 0;
        List<QueueItem> items = new java.util.ArrayList<>();
        for (AdCampaign campaign : ads.queueFor(GeoLocation.parse(location))) {
            items.add(new QueueItem(++position, campaign.getId(), campaign.getName(), "/api/v1/ads/assets/" + campaign.getImageKey(),
                    campaign.getPriority(), campaign.getDisplaySeconds(), offset, campaign.getFrequencyMode().name(), campaign.getFrequencyLimit()));
            offset += campaign.getDisplaySeconds();
        }
        return items;
    }

    @PostMapping
    public CampaignView create(@RequestBody AdAdminService.CampaignInput input) {
        AdCampaign campaign = admin.create(input, requireAdmin());
        return CampaignView.from(campaign, admin.totals(List.of(campaign)).get(campaign.getId()));
    }

    @GetMapping("/{id}")
    public CampaignView get(@PathVariable UUID id) {
        current();
        AdCampaign campaign = admin.get(id);
        return CampaignView.from(campaign, admin.totals(List.of(campaign)).get(id));
    }

    @PatchMapping("/{id}")
    public CampaignView update(@PathVariable UUID id, @RequestBody AdAdminService.CampaignInput input) {
        AdCampaign campaign = admin.update(id, input, requireAdmin());
        return CampaignView.from(campaign, admin.totals(List.of(campaign)).get(id));
    }

    @PostMapping("/{id}/status")
    public CampaignView status(@PathVariable UUID id, @RequestBody StatusRequest request) {
        AdCampaign campaign = admin.setStatus(id, request == null ? null : request.status(), requireAdmin());
        return CampaignView.from(campaign, admin.totals(List.of(campaign)).get(id));
    }

    /** Raw image body (not multipart) so the larger size limit applies to this path only. */
    @PostMapping("/{id}/image")
    public CampaignView upload(@PathVariable UUID id, HttpServletRequest request) throws IOException {
        AdCampaign campaign = admin.uploadImage(id, request.getInputStream(), requireAdmin());
        return CampaignView.from(campaign, admin.totals(List.of(campaign)).get(id));
    }

    @DeleteMapping("/{id}")
    public void delete(@PathVariable UUID id) {
        admin.delete(id, requireAdmin());
    }

    @GetMapping("/{id}/stats")
    public AdAdminService.Stats stats(@PathVariable UUID id) {
        current();
        return admin.stats(id);
    }

    private OperatorAuthentication current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof OperatorAuthentication operator) {
            return operator;
        }
        throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Operator authentication is required.");
    }

    private String requireAdmin() {
        OperatorAuthentication operator = current();
        if (!"ADMIN".equals(operator.role())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only administrators can change advertising.");
        }
        return operator.getName();
    }

    public record StatusRequest(String status) {
    }

    public record QueueItem(int position, UUID id, String name, String imageUrl, int priority, int displaySeconds, int startsAtSecond,
                            String frequencyMode, Integer frequencyLimit) {
    }

    public record CampaignView(UUID id, String name, String status, String state, String imageUrl, Integer imageWidth, Integer imageHeight,
                               String altText, String clickUrl, int displaySeconds, int priority, String frequencyMode, Integer frequencyLimit,
                               List<String> targetCountries, List<String> targetRegions, Instant startsAt, Instant endsAt, String createdBy,
                               Instant createdAt, Instant updatedAt, long impressions, long clicks, double ctr, long uniqueViewers,
                               long viewingNow) {
        static CampaignView from(AdCampaign campaign, AdAdminService.Totals totals) {
            AdAdminService.Totals safe = totals == null ? new AdAdminService.Totals(0, 0, 0, 0) : totals;
            return new CampaignView(campaign.getId(), campaign.getName(), campaign.getStatus().name(), state(campaign, Instant.now()),
                    campaign.getImageKey() == null ? null : "/api/v1/ads/assets/" + campaign.getImageKey(),
                    campaign.getImageWidth(), campaign.getImageHeight(), campaign.getAltText(), campaign.getClickUrl(),
                    campaign.getDisplaySeconds(), campaign.getPriority(), campaign.getFrequencyMode().name(), campaign.getFrequencyLimit(),
                    List.of(campaign.getTargetCountries()), List.of(campaign.getTargetRegions()), campaign.getStartsAt(), campaign.getEndsAt(),
                    campaign.getCreatedBy(), campaign.getCreatedAt(), campaign.getUpdatedAt(), safe.impressions(), safe.clicks(), safe.ctr(),
                    safe.uniqueViewers(), safe.viewingNow());
        }

        /** What an operator cares about: is it showing right now, and if not, why. */
        static String state(AdCampaign campaign, Instant now) {
            if (campaign.getStatus() == AdCampaign.Status.DRAFT) {
                return "DRAFT";
            }
            if (campaign.getEndsAt() != null && !now.isBefore(campaign.getEndsAt())) {
                return "ENDED";
            }
            if (campaign.getStatus() == AdCampaign.Status.PAUSED) {
                return "PAUSED";
            }
            if (campaign.getStartsAt() != null && now.isBefore(campaign.getStartsAt())) {
                return "SCHEDULED";
            }
            return "RUNNING";
        }
    }
}
