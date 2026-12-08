package com.strangerspace.ads;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AdTargetingTest {

    private static final GeoLocation MUMBAI = GeoLocation.parse("IN/MH/Mumbai");
    private static final GeoLocation BENGALURU = GeoLocation.parse("IN/KA/Bengaluru");
    private static final GeoLocation NEW_YORK = GeoLocation.parse("US/NY/New York");

    @Test
    void everywhereMatchesKnownAndUnknownVisitors() {
        AdCampaign campaign = campaign(50, new String[0], new String[0]);
        assertTrue(AdTargeting.targets(campaign, MUMBAI));
        assertTrue(AdTargeting.targets(campaign, GeoLocation.UNKNOWN));
    }

    @Test
    void countryTargetingMatchesOnlyThatCountry() {
        AdCampaign campaign = campaign(50, new String[]{"IN"}, new String[0]);
        assertTrue(AdTargeting.targets(campaign, MUMBAI));
        assertTrue(AdTargeting.targets(campaign, BENGALURU));
        assertFalse(AdTargeting.targets(campaign, NEW_YORK));
        assertFalse(AdTargeting.targets(campaign, GeoLocation.UNKNOWN), "unknown visitors only see campaigns that run everywhere");
    }

    @Test
    void regionAndCityTargetingNarrowsWithinACountry() {
        AdCampaign region = campaign(50, new String[0], new String[]{"IN/MH"});
        assertTrue(AdTargeting.targets(region, MUMBAI));
        assertFalse(AdTargeting.targets(region, BENGALURU));

        AdCampaign city = campaign(50, new String[0], new String[]{"IN/MH/mumbai"});
        assertTrue(AdTargeting.targets(city, MUMBAI), "city names compare case-insensitively");
        assertFalse(AdTargeting.targets(city, GeoLocation.parse("IN/MH/Pune")));
        assertFalse(AdTargeting.targets(city, GeoLocation.parse("IN/MH")), "a city target needs a known city");
    }

    @Test
    void countriesAndRegionsCombineAsEither() {
        AdCampaign campaign = campaign(50, new String[]{"US"}, new String[]{"IN/KA"});
        assertTrue(AdTargeting.targets(campaign, NEW_YORK));
        assertTrue(AdTargeting.targets(campaign, BENGALURU));
        assertFalse(AdTargeting.targets(campaign, MUMBAI));
    }

    @Test
    void higherPriorityAlwaysComesFirstAndTiesAreShuffled() {
        AdCampaign high = campaign(90, new String[0], new String[0]);
        AdCampaign lowA = campaign(10, new String[0], new String[0]);
        AdCampaign lowB = campaign(10, new String[0], new String[0]);
        boolean sawAFirst = false;
        boolean sawBFirst = false;
        Random random = new Random(7);
        for (int i = 0; i < 50; i++) {
            List<AdCampaign> ordered = AdTargeting.order(List.of(lowA, high, lowB), random);
            assertEquals(high, ordered.getFirst());
            sawAFirst |= ordered.get(1) == lowA;
            sawBFirst |= ordered.get(1) == lowB;
        }
        assertTrue(sawAFirst && sawBFirst, "same-priority campaigns should take turns going first");
    }

    @Test
    void scheduleWindowAndPosterGateLiveness() {
        Instant now = Instant.parse("2026-10-18T10:00:00Z");
        AdCampaign campaign = campaign(50, new String[0], new String[0]);
        assertTrue(campaign.liveAt(now));
        campaign.setStartsAt(now.plusSeconds(60));
        assertFalse(campaign.liveAt(now), "not before the start time");
        campaign.setStartsAt(null);
        campaign.setEndsAt(now);
        assertFalse(campaign.liveAt(now), "the end time is exclusive");
        campaign.setEndsAt(null);
        campaign.setStatus(AdCampaign.Status.PAUSED);
        assertFalse(campaign.liveAt(now));
        campaign.setStatus(AdCampaign.Status.ACTIVE);
        campaign.setImageKey(null);
        assertFalse(campaign.liveAt(now), "a campaign without a poster never runs");
    }

    @Test
    void parsesLocationStrings() {
        assertEquals(new GeoLocation("IN", "MH", "Mumbai"), MUMBAI);
        assertEquals(new GeoLocation("US", null, null), GeoLocation.parse(" us "));
        assertFalse(GeoLocation.parse("").known());
        assertEquals("ZZ", GeoLocation.UNKNOWN.countryOrUnknown());
    }

    private static AdCampaign campaign(int priority, String[] countries, String[] regions) {
        AdCampaign campaign = new AdCampaign();
        campaign.setId(UUID.randomUUID());
        campaign.setStatus(AdCampaign.Status.ACTIVE);
        campaign.setImageKey("a".repeat(32) + ".png");
        campaign.setPriority(priority);
        campaign.setTargetCountries(countries);
        campaign.setTargetRegions(regions);
        return campaign;
    }
}
