package com.strangerspace.ads;

import java.util.Locale;

/**
 * Coarse visitor location. Country is an ISO 3166-1 alpha-2 code, region is the subdivision code (for example MH),
 * city is the English name. Any part may be null.
 */
public record GeoLocation(String country, String region, String city) {

    public static final String UNKNOWN_COUNTRY = "ZZ";
    public static final GeoLocation UNKNOWN = new GeoLocation(null, null, null);

    public static GeoLocation of(String country, String region, String city) {
        return new GeoLocation(upper(country), upper(region), blankToNull(city));
    }

    /** Parses {@code CC}, {@code CC/REGION} or {@code CC/REGION/City}. */
    public static GeoLocation parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return UNKNOWN;
        }
        String[] parts = raw.trim().split("/", 3);
        return of(parts[0], parts.length > 1 ? parts[1] : null, parts.length > 2 ? parts[2] : null);
    }

    public boolean known() {
        return country != null;
    }

    public String countryOrUnknown() {
        return country == null ? UNKNOWN_COUNTRY : country;
    }

    private static String upper(String value) {
        String trimmed = blankToNull(value);
        return trimmed == null ? null : trimmed.toUpperCase(Locale.ROOT);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
