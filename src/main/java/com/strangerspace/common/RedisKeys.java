package com.strangerspace.common;

/**
 * Ephemeral Redis key names. TTLs are applied by the owning service.
 * Message text is never stored under these keys.
 */
public final class RedisKeys {

    private RedisKeys() {
    }

    public static String guestSession(String id) {
        return "guest:session:" + id;
    }

    public static String guestPresence(String id) {
        return "guest:presence:" + id;
    }

    public static String guestActive(String id) {
        return "guest:active:" + id;
    }

    public static String guestQueue(String id) {
        return "guest:queue:" + id;
    }

    public static String matchQueue(String mode, String region) {
        return "match:queue:" + mode + ":" + region;
    }

    public static String matchMeta(String guestId) {
        return "match:meta:" + guestId;
    }

    public static String matchQueued() {
        return "match:queued";
    }

    public static String matchLock(String region) {
        return "match:lock:" + region;
    }

    public static String roomState(String roomId) {
        return "room:state:" + roomId;
    }

    public static String roomMembers(String roomId) {
        return "room:members:" + roomId;
    }

    public static String roomMember(String roomId, String guestId) {
        return "room:member:" + roomId + ":" + guestId;
    }

    public static String roomsOpen() {
        return "room:open";
    }

    public static String guestRoom(String guestId) {
        return "guest:room:" + guestId;
    }

    public static String stream(String id) {
        return "stream:active:" + id;
    }

    public static String streamThumbnail(String id) {
        return "stream:thumbnail:" + id;
    }

    public static String streamViewers(String id) {
        return "stream:viewers:" + id;
    }

    public static String streamDiscovery() {
        return "stream:discovery";
    }

    public static String streamActiveIndex() {
        return "stream:active-index";
    }

    public static String streamCountDirty() {
        return "stream:count-dirty";
    }

    public static String streamReactions(String id) {
        return "stream:reactions:" + id;
    }

    public static String streamReactionsDirty() {
        return "stream:reactions-dirty";
    }

    public static String guestStream(String guestId) {
        return "guest:stream:" + guestId;
    }

    public static String voiceRoom(String id) {
        return "voice:active:" + id;
    }

    public static String voiceMembers(String id) {
        return "voice:members:" + id;
    }

    public static String voiceMember(String roomId, String guestId) {
        return "voice:member:" + roomId + ":" + guestId;
    }

    public static String voiceDiscovery() {
        return "voice:discovery";
    }

    public static String voiceCountDirty() {
        return "voice:count-dirty";
    }

    public static String guestVoice(String guestId) {
        return "guest:voice:" + guestId;
    }

    public static String rate(String subjectHash, String action) {
        return "rate:" + subjectHash + ":" + action;
    }

    public static String ban(String subjectHash) {
        return "ban:active:" + subjectHash;
    }

    public static String block(String subjectHash, String targetHash) {
        return "block:" + subjectHash + ":" + targetHash;
    }

    public static String blockDevice(String deviceRef, String targetDeviceRef) {
        return "block:dev:" + deviceRef + ":" + targetDeviceRef;
    }

    public static String blockNetwork(String networkRef, String targetNetworkRef) {
        return "block:net:" + networkRef + ":" + targetNetworkRef;
    }

    public static String banDevice(String deviceRef) {
        return "ban:dev:" + deviceRef;
    }

    public static String ageAdult(String deviceRef) {
        return "age:adult:" + deviceRef;
    }

    public static String ageLockDevice(String deviceRef) {
        return "age:lock:dev:" + deviceRef;
    }

    public static String ageLockNetwork(String networkRef) {
        return "age:lock:net:" + networkRef;
    }

    public static String networkSalt(String day) {
        return "rate:salt:" + day;
    }

    public static String metricsMinute(long epochMinute) {
        return "metrics:minute:" + epochMinute;
    }

    /** UTC day rollups for the operator analytics charts ({@code YYYY-MM-DD}). */
    public static String metricsDay(String day) {
        return "metrics:day:" + day;
    }

    /** UTC month rollups ({@code YYYY-MM}). */
    public static String metricsMonth(String month) {
        return "metrics:month:" + month;
    }

    /** Lifetime counters that survive API restarts (unlike Micrometer process totals). */
    public static String metricsLifetime() {
        return "metrics:lifetime";
    }

    public static String metricsWait() {
        return "metrics:wait";
    }

    /** Match attempt journey hash (attemptId → fields + last event). */
    public static String matchAttempt(String attemptId) {
        return "match:attempt:" + attemptId;
    }

    /** Append-only event list for one match attempt. */
    public static String matchAttemptEvents(String attemptId) {
        return "match:attempt:" + attemptId + ":events";
    }

    /** Guest → current attemptId while searching or in the resulting call. */
    public static String guestAttempt(String guestId) {
        return "guest:attempt:" + guestId;
    }

    /** First observed absence of presence for a room member (disconnect grace). */
    public static String guestAbsent(String guestId) {
        return "guest:absent:" + guestId;
    }

    public static String adCapEver(String viewerHash, String campaignId) {
        return "ad:cap:" + viewerHash + ":" + campaignId + ":ever";
    }

    public static String adCapDay(String viewerHash, String campaignId, String day) {
        return "ad:cap:" + viewerHash + ":" + campaignId + ":" + day;
    }

    public static String adSession(String sessionHash) {
        return "ad:sess:" + sessionHash;
    }

    /** Hash of {@code imp:CC} and {@code clk:CC} counters for one campaign and UTC day, flushed to Postgres. */
    public static String adDay(String campaignId, String day) {
        return "ad:day:" + campaignId + ":" + day;
    }

    public static String adDirty() {
        return "ad:dirty";
    }

    public static String adUniques(String campaignId, String day) {
        return "ad:uv:" + campaignId + ":" + day;
    }

    public static String adLive(String campaignId) {
        return "ad:live:" + campaignId;
    }

    public static String commentSlow(String streamId, String subjectHash) {
        return "stream:slow:" + streamId + ":" + subjectHash;
    }

    /** Active in-call icebreaker game for a video room. */
    public static String roomGame(String roomId) {
        return "room:game:" + roomId;
    }

    /** Guest id currently linked to a durable bond identity. */
    public static String bondGuest(String bondId) {
        return "bond:guest:" + bondId;
    }

    /** Bond id currently linked to a guest session. */
    public static String guestBond(String guestId) {
        return "guest:bond:" + guestId;
    }

    /** Mutual Connect Again interest for a finished 1:1 room. */
    public static String connectOffer(String roomId) {
        return "connect:offer:" + roomId;
    }

    public static String connectMeta(String roomId) {
        return "connect:meta:" + roomId;
    }

}
