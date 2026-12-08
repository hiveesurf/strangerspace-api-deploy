package com.strangerspace.ads;

import com.maxmind.db.CHMCache;
import com.maxmind.geoip2.DatabaseReader;
import com.maxmind.geoip2.model.CityResponse;
import com.maxmind.geoip2.model.CountryResponse;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Offline IP to location lookup backed by a MaxMind GeoLite2 City or Country database.
 * Raw addresses are never stored; only the resulting country, region and city are used.
 */
@Service
public class GeoIpService {

    private static final Logger log = LoggerFactory.getLogger(GeoIpService.class);
    /** Literal addresses only, so {@link InetAddress#getByName} never performs a DNS lookup. */
    private static final java.util.regex.Pattern IP_LITERAL = java.util.regex.Pattern.compile("^[0-9A-Fa-f:.]{2,45}$");

    private final DatabaseReader reader;
    private final boolean cityDatabase;
    private final GeoLocation devLocation;

    public GeoIpService(AdsProperties properties) {
        this.devLocation = GeoLocation.parse(properties.getGeoipDevLocation());
        DatabaseReader opened = null;
        boolean city = false;
        String path = properties.getGeoipDbPath();
        if (path != null && !path.isBlank()) {
            File file = new File(path);
            if (file.isFile()) {
                try {
                    opened = new DatabaseReader.Builder(file).withCache(new CHMCache()).build();
                    city = opened.getMetadata().getDatabaseType().contains("City");
                    log.info("geoip_loaded type={}", opened.getMetadata().getDatabaseType());
                } catch (IOException exception) {
                    log.warn("geoip_unavailable reason={}", exception.getClass().getSimpleName());
                }
            } else {
                log.warn("geoip_unavailable reason=missing_file");
            }
        }
        this.reader = opened;
        this.cityDatabase = city;
    }

    public boolean available() {
        return reader != null || devLocation.known();
    }

    public GeoLocation locate(String address) {
        if (devLocation.known()) {
            return devLocation;
        }
        if (reader == null || address == null || address.isBlank()) {
            return GeoLocation.UNKNOWN;
        }
        try {
            boolean ipv4 = address.matches("^\\d{1,3}(\\.\\d{1,3}){3}$");
            if (!ipv4 && !(address.contains(":") && IP_LITERAL.matcher(address).matches())) {
                return GeoLocation.UNKNOWN;
            }
            InetAddress inet = InetAddress.getByName(address);
            if (inet.isLoopbackAddress() || inet.isSiteLocalAddress() || inet.isLinkLocalAddress() || inet.isAnyLocalAddress()) {
                return GeoLocation.UNKNOWN;
            }
            if (cityDatabase) {
                Optional<CityResponse> city = reader.tryCity(inet);
                return city.map(response -> {
                    String region = response.getMostSpecificSubdivision() == null
                            ? null
                            : response.getMostSpecificSubdivision().getIsoCode();
                    String cityName = response.getCity() == null ? null : response.getCity().getName();
                    String country = response.getCountry() == null ? null : response.getCountry().getIsoCode();
                    return GeoLocation.of(country, region, cityName);
                }).orElse(GeoLocation.UNKNOWN);
            }
            Optional<CountryResponse> country = reader.tryCountry(inet);
            return country.map(response -> GeoLocation.of(
                    response.getCountry() == null ? null : response.getCountry().getIsoCode(), null, null)).orElse(GeoLocation.UNKNOWN);
        } catch (Exception exception) {
            return GeoLocation.UNKNOWN;
        }
    }

    @PreDestroy
    void close() throws IOException {
        if (reader != null) {
            reader.close();
        }
    }
}
