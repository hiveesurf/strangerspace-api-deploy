package com.strangerspace.ads;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.ads")
public class AdsProperties {

    private String storageDir = "/data/ads";
    private String geoipDbPath = "";
    private String geoipDevLocation = "";
    private long maxUploadBytes = 2 * 1024 * 1024;
    private Duration candidateCache = Duration.ofSeconds(30);
    private int servePerMinute = 30;
    private int eventsPerMinute = 120;

    public String getStorageDir() {
        return storageDir;
    }

    public void setStorageDir(String storageDir) {
        this.storageDir = storageDir;
    }

    public String getGeoipDbPath() {
        return geoipDbPath;
    }

    public void setGeoipDbPath(String geoipDbPath) {
        this.geoipDbPath = geoipDbPath;
    }

    public String getGeoipDevLocation() {
        return geoipDevLocation;
    }

    public void setGeoipDevLocation(String geoipDevLocation) {
        this.geoipDevLocation = geoipDevLocation;
    }

    public long getMaxUploadBytes() {
        return maxUploadBytes;
    }

    public void setMaxUploadBytes(long maxUploadBytes) {
        this.maxUploadBytes = maxUploadBytes;
    }

    public Duration getCandidateCache() {
        return candidateCache;
    }

    public void setCandidateCache(Duration candidateCache) {
        this.candidateCache = candidateCache;
    }

    public int getServePerMinute() {
        return servePerMinute;
    }

    public void setServePerMinute(int servePerMinute) {
        this.servePerMinute = servePerMinute;
    }

    public int getEventsPerMinute() {
        return eventsPerMinute;
    }

    public void setEventsPerMinute(int eventsPerMinute) {
        this.eventsPerMinute = eventsPerMinute;
    }
}
