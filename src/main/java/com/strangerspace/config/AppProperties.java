package com.strangerspace.config;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private String allowedOrigins = "http://localhost:3000";
    private boolean cookieSecure = false;
    private String subjectPepper = "";
    private String region = "global";
    private final Guest guest = new Guest();
    private final Matchmaking matchmaking = new Matchmaking();
    private final Room room = new Room();
    private final Media media = new Media();
    private final Streaming streaming = new Streaming();
    private final Moderation moderation = new Moderation();
    private final RateLimit rateLimit = new RateLimit();
    private final Admin admin = new Admin();
    private final Features features = new Features();
    private final Retention retention = new Retention();
    private final Bot bot = new Bot();
    private final Auth auth = new Auth();

    public List<String> originList() {
        return Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .toList();
    }

    public String getAllowedOrigins() {
        return allowedOrigins;
    }

    public void setAllowedOrigins(String allowedOrigins) {
        this.allowedOrigins = allowedOrigins;
    }

    public boolean isCookieSecure() {
        return cookieSecure;
    }

    public void setCookieSecure(boolean cookieSecure) {
        this.cookieSecure = cookieSecure;
    }

    public String getSubjectPepper() {
        return subjectPepper;
    }

    public void setSubjectPepper(String subjectPepper) {
        this.subjectPepper = subjectPepper;
    }

    public String getRegion() {
        return region;
    }

    public void setRegion(String region) {
        this.region = region;
    }

    public Guest getGuest() {
        return guest;
    }

    public Matchmaking getMatchmaking() {
        return matchmaking;
    }

    public Room getRoom() {
        return room;
    }

    public Media getMedia() {
        return media;
    }

    public Streaming getStreaming() {
        return streaming;
    }

    public Moderation getModeration() {
        return moderation;
    }

    public RateLimit getRateLimit() {
        return rateLimit;
    }

    public Admin getAdmin() {
        return admin;
    }

    public Features getFeatures() {
        return features;
    }

    public Retention getRetention() {
        return retention;
    }

    public Bot getBot() {
        return bot;
    }

    public Auth getAuth() {
        return auth;
    }

    public static class Auth {
        private String googleClientId = "";
        private String cookieName = "ss_user";
        private Duration sessionTtl = Duration.ofDays(30);
        /** Integration tests only — issues a signed-in session without Google. */
        private boolean testLoginEnabled = false;

        public String getGoogleClientId() {
            return googleClientId;
        }

        public void setGoogleClientId(String googleClientId) {
            this.googleClientId = googleClientId;
        }

        public String getCookieName() {
            return cookieName;
        }

        public void setCookieName(String cookieName) {
            this.cookieName = cookieName;
        }

        public Duration getSessionTtl() {
            return sessionTtl;
        }

        public void setSessionTtl(Duration sessionTtl) {
            this.sessionTtl = sessionTtl;
        }

        public boolean isTestLoginEnabled() {
            return testLoginEnabled;
        }

        public void setTestLoginEnabled(boolean testLoginEnabled) {
            this.testLoginEnabled = testLoginEnabled;
        }
    }

    public static class Bot {
        private String turnstileSiteKey = "";
        private String turnstileSecret = "";
        private String verifyUrl = "https://challenges.cloudflare.com/turnstile/v0/siteverify";

        public String getTurnstileSiteKey() {
            return turnstileSiteKey;
        }

        public void setTurnstileSiteKey(String turnstileSiteKey) {
            this.turnstileSiteKey = turnstileSiteKey;
        }

        public String getTurnstileSecret() {
            return turnstileSecret;
        }

        public void setTurnstileSecret(String turnstileSecret) {
            this.turnstileSecret = turnstileSecret;
        }

        public String getVerifyUrl() {
            return verifyUrl;
        }

        public void setVerifyUrl(String verifyUrl) {
            this.verifyUrl = verifyUrl;
        }
    }

    public static class Guest {
        private Duration ttl = Duration.ofHours(4);
        private Duration maxLifetime = Duration.ofHours(12);
        private String cookieName = "ss_guest";

        public Duration getTtl() {
            return ttl;
        }

        public void setTtl(Duration ttl) {
            this.ttl = ttl;
        }

        public Duration getMaxLifetime() {
            return maxLifetime;
        }

        public void setMaxLifetime(Duration maxLifetime) {
            this.maxLifetime = maxLifetime;
        }

        public String getCookieName() {
            return cookieName;
        }

        public void setCookieName(String cookieName) {
            this.cookieName = cookieName;
        }
    }

    public static class Matchmaking {
        private Duration queueTtl = Duration.ofMinutes(3);
        private Duration relaxAfter = Duration.ofSeconds(20);
        private Duration claimTtl = Duration.ofSeconds(30);
        private Duration heartbeat = Duration.ofSeconds(45);
        /** How long a guest may wait in queue before the search times out. */
        private Duration searchTimeout = Duration.ofSeconds(90);

        public Duration getQueueTtl() {
            return queueTtl;
        }

        public void setQueueTtl(Duration queueTtl) {
            this.queueTtl = queueTtl;
        }

        public Duration getRelaxAfter() {
            return relaxAfter;
        }

        public void setRelaxAfter(Duration relaxAfter) {
            this.relaxAfter = relaxAfter;
        }

        public Duration getClaimTtl() {
            return claimTtl;
        }

        public void setClaimTtl(Duration claimTtl) {
            this.claimTtl = claimTtl;
        }

        public Duration getHeartbeat() {
            return heartbeat;
        }

        public void setHeartbeat(Duration heartbeat) {
            this.heartbeat = heartbeat;
        }

        public Duration getSearchTimeout() {
            return searchTimeout;
        }

        public void setSearchTimeout(Duration searchTimeout) {
            this.searchTimeout = searchTimeout;
        }
    }

    public static class Room {
        private Duration ttl = Duration.ofHours(2);
        private Duration disconnectGrace = Duration.ofSeconds(25);

        public Duration getTtl() {
            return ttl;
        }

        public void setTtl(Duration ttl) {
            this.ttl = ttl;
        }

        public Duration getDisconnectGrace() {
            return disconnectGrace;
        }

        public void setDisconnectGrace(Duration disconnectGrace) {
            this.disconnectGrace = disconnectGrace;
        }
    }

    public static class Media {
        private String url = "";
        private String apiKey = "";
        private String apiSecret = "";
        private Duration tokenTtl = Duration.ofMinutes(2);

        public boolean configured() {
            return url != null && !url.isBlank() && apiKey != null && !apiKey.isBlank() && apiSecret != null && !apiSecret.isBlank();
        }

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getApiSecret() {
            return apiSecret;
        }

        public void setApiSecret(String apiSecret) {
            this.apiSecret = apiSecret;
        }

        public Duration getTokenTtl() {
            return tokenTtl;
        }

        public void setTokenTtl(Duration tokenTtl) {
            this.tokenTtl = tokenTtl;
        }
    }

    public static class Streaming {
        private boolean broadcastEnabled = true;
        private String ageAssuranceMode = "ACKNOWLEDGEMENT_ONLY";
        private int maxViewers = 1000;
        private Duration reconnectGrace = Duration.ofSeconds(45);
        private int commentMaxLength = 280;
        private int slowModeSeconds = 2;
        private int maxActivePerGuest = 1;

        public boolean isBroadcastEnabled() {
            return broadcastEnabled;
        }

        public void setBroadcastEnabled(boolean broadcastEnabled) {
            this.broadcastEnabled = broadcastEnabled;
        }

        public String getAgeAssuranceMode() {
            return ageAssuranceMode;
        }

        public void setAgeAssuranceMode(String ageAssuranceMode) {
            this.ageAssuranceMode = ageAssuranceMode;
        }

        public int getMaxViewers() {
            return maxViewers;
        }

        public void setMaxViewers(int maxViewers) {
            this.maxViewers = maxViewers;
        }

        public Duration getReconnectGrace() {
            return reconnectGrace;
        }

        public void setReconnectGrace(Duration reconnectGrace) {
            this.reconnectGrace = reconnectGrace;
        }

        public int getCommentMaxLength() {
            return commentMaxLength;
        }

        public void setCommentMaxLength(int commentMaxLength) {
            this.commentMaxLength = commentMaxLength;
        }

        public int getSlowModeSeconds() {
            return slowModeSeconds;
        }

        public void setSlowModeSeconds(int slowModeSeconds) {
            this.slowModeSeconds = slowModeSeconds;
        }

        public int getMaxActivePerGuest() {
            return maxActivePerGuest;
        }

        public void setMaxActivePerGuest(int maxActivePerGuest) {
            this.maxActivePerGuest = maxActivePerGuest;
        }
    }

    public static class Moderation {
        private Duration blockTtl = Duration.ofDays(30);
        private int reportRatePerHour = 8;
        private boolean autoHoldOnSevere = true;
        private Duration autoHoldDuration = Duration.ofHours(1);

        public Duration getBlockTtl() {
            return blockTtl;
        }

        public void setBlockTtl(Duration blockTtl) {
            this.blockTtl = blockTtl;
        }

        public int getReportRatePerHour() {
            return reportRatePerHour;
        }

        public void setReportRatePerHour(int reportRatePerHour) {
            this.reportRatePerHour = reportRatePerHour;
        }

        public boolean isAutoHoldOnSevere() {
            return autoHoldOnSevere;
        }

        public void setAutoHoldOnSevere(boolean autoHoldOnSevere) {
            this.autoHoldOnSevere = autoHoldOnSevere;
        }

        public Duration getAutoHoldDuration() {
            return autoHoldDuration;
        }

        public void setAutoHoldDuration(Duration autoHoldDuration) {
            this.autoHoldDuration = autoHoldDuration;
        }
    }

    public static class RateLimit {
        private int matchPerMinute = 8;
        private int chatPer10s = 6;
        private int commentPer10s = 4;
        private int streamCreatePerHour = 6;
        private int networkMatchPerMinute = 30;
        private int networkGuestCreatePer10m = 10;
        private int stompSendPer10s = 20;
        private int maxSocketsPerGuest = 3;

        public int getNetworkGuestCreatePer10m() {
            return networkGuestCreatePer10m;
        }

        public void setNetworkGuestCreatePer10m(int networkGuestCreatePer10m) {
            this.networkGuestCreatePer10m = networkGuestCreatePer10m;
        }

        public int getStompSendPer10s() {
            return stompSendPer10s;
        }

        public void setStompSendPer10s(int stompSendPer10s) {
            this.stompSendPer10s = stompSendPer10s;
        }

        public int getMaxSocketsPerGuest() {
            return maxSocketsPerGuest;
        }

        public void setMaxSocketsPerGuest(int maxSocketsPerGuest) {
            this.maxSocketsPerGuest = maxSocketsPerGuest;
        }

        public int getMatchPerMinute() {
            return matchPerMinute;
        }

        public void setMatchPerMinute(int matchPerMinute) {
            this.matchPerMinute = matchPerMinute;
        }

        public int getChatPer10s() {
            return chatPer10s;
        }

        public void setChatPer10s(int chatPer10s) {
            this.chatPer10s = chatPer10s;
        }

        public int getCommentPer10s() {
            return commentPer10s;
        }

        public void setCommentPer10s(int commentPer10s) {
            this.commentPer10s = commentPer10s;
        }

        public int getStreamCreatePerHour() {
            return streamCreatePerHour;
        }

        public void setStreamCreatePerHour(int streamCreatePerHour) {
            this.streamCreatePerHour = streamCreatePerHour;
        }

        public int getNetworkMatchPerMinute() {
            return networkMatchPerMinute;
        }

        public void setNetworkMatchPerMinute(int networkMatchPerMinute) {
            this.networkMatchPerMinute = networkMatchPerMinute;
        }
    }

    public static class Admin {
        private boolean requireMfa = false;
        private int loginMaxFailuresPerNetwork = 20;
        private int loginMaxFailuresPerUserAndNetwork = 5;
        private int loginMaxFailuresPerUser = 50;
        private Duration loginFailureWindow = Duration.ofMinutes(15);

        public int getLoginMaxFailuresPerNetwork() {
            return loginMaxFailuresPerNetwork;
        }

        public void setLoginMaxFailuresPerNetwork(int loginMaxFailuresPerNetwork) {
            this.loginMaxFailuresPerNetwork = loginMaxFailuresPerNetwork;
        }

        public int getLoginMaxFailuresPerUserAndNetwork() {
            return loginMaxFailuresPerUserAndNetwork;
        }

        public void setLoginMaxFailuresPerUserAndNetwork(int loginMaxFailuresPerUserAndNetwork) {
            this.loginMaxFailuresPerUserAndNetwork = loginMaxFailuresPerUserAndNetwork;
        }

        public int getLoginMaxFailuresPerUser() {
            return loginMaxFailuresPerUser;
        }

        public void setLoginMaxFailuresPerUser(int loginMaxFailuresPerUser) {
            this.loginMaxFailuresPerUser = loginMaxFailuresPerUser;
        }

        public Duration getLoginFailureWindow() {
            return loginFailureWindow;
        }

        public void setLoginFailureWindow(Duration loginFailureWindow) {
            this.loginFailureWindow = loginFailureWindow;
        }

        public boolean isRequireMfa() {
            return requireMfa;
        }

        public void setRequireMfa(boolean requireMfa) {
            this.requireMfa = requireMfa;
        }
    }

    public static class Features {
        private boolean adsEnabled = false;
        private boolean botProtectionEnabled = false;
        private boolean ageGateEnabled = true;

        public boolean isAgeGateEnabled() {
            return ageGateEnabled;
        }

        public void setAgeGateEnabled(boolean ageGateEnabled) {
            this.ageGateEnabled = ageGateEnabled;
        }

        public boolean isAdsEnabled() {
            return adsEnabled;
        }

        public void setAdsEnabled(boolean adsEnabled) {
            this.adsEnabled = adsEnabled;
        }

        public boolean isBotProtectionEnabled() {
            return botProtectionEnabled;
        }

        public void setBotProtectionEnabled(boolean botProtectionEnabled) {
            this.botProtectionEnabled = botProtectionEnabled;
        }
    }

    public static class Retention {
        private int resolvedReportsDays = 180;
        private int auditDays = 365;
        private int closedActionsDays = 730;

        public int getResolvedReportsDays() {
            return resolvedReportsDays;
        }

        public void setResolvedReportsDays(int resolvedReportsDays) {
            this.resolvedReportsDays = resolvedReportsDays;
        }

        public int getAuditDays() {
            return auditDays;
        }

        public void setAuditDays(int auditDays) {
            this.auditDays = auditDays;
        }

        public int getClosedActionsDays() {
            return closedActionsDays;
        }

        public void setClosedActionsDays(int closedActionsDays) {
            this.closedActionsDays = closedActionsDays;
        }
    }
}
