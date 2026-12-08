package com.strangerspace.ads;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

/** Pure targeting and ordering rules, kept free of I/O so they are easy to test. */
public final class AdTargeting {

    private AdTargeting() {
    }

    /**
     * A campaign with no countries and no regions runs everywhere. Otherwise the visitor must be in one of the
     * countries, or match a region entry of the form {@code CC/REGION} or {@code CC/REGION/City}.
     * Visitors whose location is unknown only see campaigns that run everywhere.
     */
    public static boolean targets(AdCampaign campaign, GeoLocation location) {
        String[] countries = campaign.getTargetCountries() == null ? new String[0] : campaign.getTargetCountries();
        String[] regions = campaign.getTargetRegions() == null ? new String[0] : campaign.getTargetRegions();
        if (countries.length == 0 && regions.length == 0) {
            return true;
        }
        if (!location.known()) {
            return false;
        }
        for (String country : countries) {
            if (location.country().equalsIgnoreCase(country)) {
                return true;
            }
        }
        for (String raw : regions) {
            GeoLocation target = GeoLocation.parse(raw);
            if (!location.country().equals(target.country())) {
                continue;
            }
            boolean regionOk = target.region() == null || target.region().equals(location.region());
            boolean cityOk = target.city() == null || (location.city() != null && target.city().equalsIgnoreCase(location.city()));
            if (regionOk && cityOk) {
                return true;
            }
        }
        return false;
    }

    /** Highest priority first; campaigns sharing a priority are shuffled so none is always first. */
    public static List<AdCampaign> order(List<AdCampaign> campaigns, RandomGenerator random) {
        Map<Integer, List<AdCampaign>> byPriority = new LinkedHashMap<>();
        campaigns.stream()
                .sorted(Comparator.comparingInt(AdCampaign::getPriority).reversed())
                .forEach(campaign -> byPriority.computeIfAbsent(campaign.getPriority(), key -> new ArrayList<>()).add(campaign));
        List<AdCampaign> ordered = new ArrayList<>(campaigns.size());
        for (List<AdCampaign> group : byPriority.values()) {
            Collections.shuffle(group, random);
            ordered.addAll(group);
        }
        return ordered;
    }
}
