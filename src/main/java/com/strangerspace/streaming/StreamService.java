package com.strangerspace.streaming;

import com.strangerspace.catalog.Catalog;
import com.strangerspace.common.ApiException;
import com.strangerspace.common.Ids;
import com.strangerspace.common.RedisKeys;
import com.strangerspace.common.TextSanitizer;
import com.strangerspace.config.AppProperties;
import com.strangerspace.guest.GuestSession;
import com.strangerspace.media.IssuedMediaToken;
import com.strangerspace.media.MediaGateway;
import com.strangerspace.media.MediaPermission;
import com.strangerspace.moderation.BlockService;
import com.strangerspace.moderation.RateLimiter;
import com.strangerspace.moderation.RestrictionService;
import com.strangerspace.observability.AppMetrics;
import com.strangerspace.realtime.RealtimeEvent;
import com.strangerspace.realtime.RealtimePublisher;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class StreamService {

    private static final long VIEWER_STALE_MS = 40_000;
    private static final long FLUSH_BATCH = 500;
    private static final int MAX_THUMBNAIL_BYTES = 60_000;
    private static final Duration THUMBNAIL_TTL = Duration.ofSeconds(30);
    private final StringRedisTemplate redis;
    private final AppProperties properties;
    private final Clock clock;
    private final MediaGateway media;
    private final RestrictionService restrictions;
    private final RateLimiter rateLimiter;
    private final BlockService blocks;
    private final RealtimePublisher realtime;
    private final AppMetrics metrics;

    public StreamService(
            StringRedisTemplate redis,
            AppProperties properties,
            Clock clock,
            MediaGateway media,
            RestrictionService restrictions,
            RateLimiter rateLimiter,
            BlockService blocks,
            RealtimePublisher realtime,
            AppMetrics metrics
    ) {
        this.redis = redis;
        this.properties = properties;
        this.clock = clock;
        this.media = media;
        this.restrictions = restrictions;
        this.rateLimiter = rateLimiter;
        this.blocks = blocks;
        this.realtime = realtime;
        this.metrics = metrics;
    }

    /** Allowed viewer caps for a live room (broadcaster does not count). */
    public static final Set<Integer> ALLOWED_CAPACITIES = Set.of(1, 3, 10);

    public StreamView create(GuestSession guest, String title, String categoryRaw, String languageRaw, boolean acknowledgedAdult, boolean acceptedGuidelines, Integer maxViewersRaw) {
        eligibility(guest, acknowledgedAdult, acceptedGuidelines);
        restrictions.assertCanBroadcast(guest.subjectRef());
        rateLimiter.hit(guest.subjectRef(), "stream-create", properties.getRateLimit().getStreamCreatePerHour(), Duration.ofHours(1));
        String existing = redis.opsForValue().get(RedisKeys.guestStream(guest.guestId()));
        if (existing != null && redis.hasKey(RedisKeys.stream(existing))) {
            String status = value(existing, "status");
            if (status != null && !status.equals("ENDED") && !status.equals("FAILED")) {
                throw new ApiException(HttpStatus.CONFLICT, "STREAM_ALREADY_LIVE",
                        "You already have a stream open. End it before starting another.",
                        Map.of("streamId", existing));
            }
        }
        int maxViewers = maxViewersRaw == null ? 10 : maxViewersRaw;
        if (!ALLOWED_CAPACITIES.contains(maxViewers)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Choose a room size of 1, 3, or 10 viewers.");
        }
        String safeTitle = TextSanitizer.title(title, 80);
        String category = Catalog.category(categoryRaw);
        String language = Catalog.language(languageRaw);
        if (safeTitle.length() < 3 || category == null || language == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Add a title, category, and language.");
        }
        String id = Ids.streamId();
        Map<String, String> fields = new HashMap<>();
        fields.put("broadcasterGuestId", guest.guestId());
        fields.put("broadcasterSubject", guest.subjectRef());
        fields.put("displayName", guest.displayName());
        fields.put("title", safeTitle);
        fields.put("category", category);
        fields.put("language", language.isBlank() ? "any" : language);
        fields.put("maxViewers", Integer.toString(maxViewers));
        fields.put("status", "CREATED");
        fields.put("createdAt", clock.instant().toString());
        fields.put("slowMode", Integer.toString(properties.getStreaming().getSlowModeSeconds()));
        redis.opsForHash().putAll(RedisKeys.stream(id), fields);
        redis.expire(RedisKeys.stream(id), properties.getRoom().getTtl());
        redis.opsForZSet().add(RedisKeys.streamActiveIndex(), id, clock.instant().toEpochMilli());
        redis.opsForValue().set(RedisKeys.guestStream(guest.guestId()), id, properties.getRoom().getTtl());
        metrics.streamCreated(maxViewers);
        return view(id, true);
    }

    public IssuedMediaToken start(GuestSession guest, String streamId) {
        StreamView current = requireBroadcaster(guest, streamId);
        transition(streamId, current.status(), "STARTING");
        redis.opsForHash().put(RedisKeys.stream(streamId), "status", "STARTING");
        touch(streamId);
        return media.issue(streamId, guest.subjectRef(), guest.displayName(), MediaPermission.broadcaster(), "BROADCASTER");
    }

    public StreamView confirmLive(GuestSession guest, String streamId) {
        requireBroadcaster(guest, streamId);
        String status = value(streamId, "status");
        if (!media.configured()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "MEDIA_NOT_CONFIGURED",
                    "Live streaming is not configured on this server.");
        }
        if (!media.isPublishing(streamId, guest.subjectRef())) {
            metrics.streamFailure();
            throw new ApiException(HttpStatus.CONFLICT, "PUBLISH_NOT_CONFIRMED",
                    "The stream is not live yet. Start publishing video, then try again.");
        }
        if ("LIVE".equals(status)) {
            return view(streamId, true);
        }
        transition(streamId, status, "LIVE");
        markLive(streamId);
        return view(streamId, true);
    }

    public StreamView end(GuestSession guest, String streamId) {
        requireBroadcaster(guest, streamId);
        return endInternal(streamId, "broadcaster");
    }

    /**
     * A small JPEG preview for the discovery grid. Held in Redis for seconds only, never written to disk.
     */
    public void storeThumbnail(GuestSession guest, String streamId, String base64Jpeg) {
        StreamView current = requireBroadcaster(guest, streamId);
        if (!"LIVE".equals(current.status()) && !"RECONNECTING".equals(current.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "STREAM_NOT_LIVE", "Previews are only shown while the stream is live.");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(base64Jpeg);
        } catch (IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "The preview must be a JPEG image.");
        }
        boolean jpeg = bytes.length > 3 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF;
        if (!jpeg || bytes.length > MAX_THUMBNAIL_BYTES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "The preview must be a JPEG image under 60 KB.");
        }
        redis.opsForValue().set(RedisKeys.streamThumbnail(streamId), base64Jpeg, THUMBNAIL_TTL);
    }

    public byte[] thumbnail(String streamId) {
        String stored = redis.opsForValue().get(RedisKeys.streamThumbnail(streamId));
        if (stored == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "THUMBNAIL_NOT_FOUND", "No preview yet.");
        }
        return Base64.getDecoder().decode(stored);
    }

    public StreamView endByOperator(String streamId) {
        if (!redis.hasKey(RedisKeys.stream(streamId))) {
            throw new ApiException(HttpStatus.NOT_FOUND, "STREAM_NOT_FOUND", "That stream is not available.");
        }
        return endInternal(streamId, "operator");
    }

    public void endIfBroadcaster(String guestId) {
        String streamId = redis.opsForValue().get(RedisKeys.guestStream(guestId));
        if (streamId != null && redis.hasKey(RedisKeys.stream(streamId))) {
            String owner = value(streamId, "broadcasterGuestId");
            if (guestId.equals(owner)) {
                endInternal(streamId, "restricted");
            }
        }
    }

    public IssuedMediaToken joinToken(GuestSession guest, String streamId, String role) {
        String status = value(streamId, "status");
        if (status == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "STREAM_NOT_FOUND", "That stream is not available.");
        }
        if ("BROADCASTER".equals(role)) {
            return start(guest, streamId);
        }
        if (!"VIEWER".equals(role)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Choose a viewer or broadcaster role.");
        }
        if (!"LIVE".equals(status) && !"RECONNECTING".equals(status)) {
            throw new ApiException(HttpStatus.CONFLICT, "STREAM_NOT_LIVE", "This stream is not on the air.");
        }
        if (blocks.blocked(guest.subjectRef(), value(streamId, "broadcasterSubject"))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "BLOCKED", "You cannot join this stream.");
        }
        if (!claimSeat(streamId, guest.guestId())) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "STREAM_CAPACITY", "This room is full.");
        }
        requestCount(streamId);
        return media.issue(streamId, guest.subjectRef(), guest.displayName(), MediaPermission.viewer(), "VIEWER");
    }

    public boolean claimSeat(String streamId, String guestId) {
        long now = clock.instant().toEpochMilli();
        Long admitted = redis.execute(StreamScripts.CLAIM_SEAT, List.of(RedisKeys.streamViewers(streamId)),
                guestId,
                Long.toString(now),
                Long.toString(now - VIEWER_STALE_MS),
                Integer.toString(maxViewersFor(streamId)),
                Long.toString(properties.getRoom().getTtl().toSeconds()));
        return admitted != null && admitted == 1L;
    }

    /** Per-stream cap when set; otherwise the server default (legacy streams / load tests). */
    int maxViewersFor(String streamId) {
        String raw = value(streamId, "maxViewers");
        if (raw != null) {
            try {
                int parsed = Integer.parseInt(raw);
                if (parsed > 0) {
                    return parsed;
                }
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return properties.getStreaming().getMaxViewers();
    }

    public void leave(GuestSession guest, String streamId) {
        redis.opsForZSet().remove(RedisKeys.streamViewers(streamId), guest.guestId());
        requestCount(streamId);
    }

    public void heartbeat(GuestSession guest, String streamId) {
        String owner = value(streamId, "broadcasterGuestId");
        if (guest.guestId().equals(owner)) {
            String status = value(streamId, "status");
            if ("RECONNECTING".equals(status) && media.isPublishing(streamId, guest.subjectRef())) {
                markLive(streamId);
            }
            touch(streamId);
            return;
        }
        if (redis.opsForZSet().score(RedisKeys.streamViewers(streamId), guest.guestId()) != null) {
            redis.opsForZSet().add(RedisKeys.streamViewers(streamId), guest.guestId(), clock.instant().toEpochMilli());
        }
    }

    public List<StreamView> list(String category, String language, String query) {
        Set<String> ids = redis.opsForZSet().reverseRange(RedisKeys.streamDiscovery(), 0, 99);
        List<StreamView> result = new ArrayList<>();
        if (ids == null) {
            return result;
        }
        String needle = query == null ? "" : query.trim().toLowerCase();
        for (String id : ids) {
            StreamView item = view(id, false);
            if (!"LIVE".equals(item.status())) {
                redis.opsForZSet().remove(RedisKeys.streamDiscovery(), id);
                continue;
            }
            if (category != null && !category.isBlank() && !category.equalsIgnoreCase(item.category())) {
                continue;
            }
            if (language != null && !language.isBlank() && !"any".equalsIgnoreCase(language) && !language.equalsIgnoreCase(item.language())) {
                continue;
            }
            if (!needle.isEmpty() && !item.title().toLowerCase().contains(needle) && !item.displayName().toLowerCase().contains(needle)) {
                continue;
            }
            result.add(item);
        }
        return result;
    }

    public StreamView get(String streamId) {
        if (!redis.hasKey(RedisKeys.stream(streamId))) {
            throw new ApiException(HttpStatus.NOT_FOUND, "STREAM_NOT_FOUND", "That stream is not available.");
        }
        return view(streamId, false);
    }

    public boolean isAudience(String streamId, String guestId) {
        if (streamId == null || guestId == null || !Boolean.TRUE.equals(redis.hasKey(RedisKeys.stream(streamId)))) {
            return false;
        }
        if (guestId.equals(value(streamId, "broadcasterGuestId"))) {
            return true;
        }
        return redis.opsForZSet().score(RedisKeys.streamViewers(streamId), guestId) != null;
    }

    public boolean canAccess(String streamId, GuestSession guest) {
        if (!redis.hasKey(RedisKeys.stream(streamId))) {
            return false;
        }
        if (guest.guestId().equals(value(streamId, "broadcasterGuestId"))) {
            return true;
        }
        return redis.opsForZSet().score(RedisKeys.streamViewers(streamId), guest.guestId()) != null;
    }

    public void comment(GuestSession guest, String streamId, String text) {
        if (!canAccess(streamId, guest)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Join the stream before commenting.");
        }
        String status = value(streamId, "status");
        if (!"LIVE".equals(status) && !"RECONNECTING".equals(status)) {
            throw new ApiException(HttpStatus.CONFLICT, "STREAM_NOT_LIVE", "This stream is not taking comments.");
        }
        restrictions.assertCanParticipate(guest.subjectRef());
        if (blocks.blocked(guest.subjectRef(), value(streamId, "broadcasterSubject"))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "BLOCKED", "You cannot comment on this stream.");
        }
        String clean = TextSanitizer.plainMessage(text, properties.getStreaming().getCommentMaxLength());
        if (clean.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Write a comment first.");
        }
        if (TextSanitizer.containsLink(clean)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "COMMENT_REJECTED", "Links are not allowed in live comments.");
        }
        rateLimiter.hit(guest.subjectRef(), "comment", properties.getRateLimit().getCommentPer10s(), Duration.ofSeconds(10));
        Long viewers = redis.opsForZSet().size(RedisKeys.streamViewers(streamId));
        int slowSeconds = StreamLifecycle.slowModeSeconds(viewers == null ? 0 : viewers, properties.getStreaming().getSlowModeSeconds());
        Boolean first = redis.opsForValue().setIfAbsent(
                RedisKeys.commentSlow(streamId, guest.subjectRef()),
                "1",
                Duration.ofSeconds(slowSeconds)
        );
        if (!Boolean.TRUE.equals(first)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "SLOW_MODE", "Slow mode is on. Wait a moment before another comment.");
        }
        realtime.toTopic("/topic/stream." + streamId + ".comments", RealtimeEvent.of("stream.comment", Map.of(
                "eventId", Ids.eventId(),
                "streamId", streamId,
                "senderName", guest.displayName(),
                "participantRef", guest.subjectRef(),
                "text", clean,
                "sentAt", clock.instant().toString()
        )));
    }

    public void reaction(GuestSession guest, String streamId, String emoji) {
        if (!canAccess(streamId, guest) || !Catalog.REACTIONS.contains(emoji)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "That reaction is not available.");
        }
        rateLimiter.hit(guest.subjectRef(), "reaction", 8, Duration.ofSeconds(10));
        String key = RedisKeys.streamReactions(streamId);
        redis.opsForHash().increment(key, emoji, 1);
        redis.expire(key, Duration.ofMinutes(1));
        redis.opsForSet().add(RedisKeys.streamReactionsDirty(), streamId);
    }

    /**
     * Sends one totals event per stream per tick instead of one event per reaction.
     */
    public void flushReactions() {
        List<String> ids = redis.opsForSet().pop(RedisKeys.streamReactionsDirty(), FLUSH_BATCH);
        if (ids == null) {
            return;
        }
        for (String streamId : ids) {
            List<?> flat = redis.execute(StreamScripts.DRAIN_HASH, List.of(RedisKeys.streamReactions(streamId)));
            if (flat == null || flat.isEmpty()) {
                continue;
            }
            Map<String, Long> counts = new HashMap<>();
            for (int i = 0; i + 1 < flat.size(); i += 2) {
                counts.put(String.valueOf(flat.get(i)), Long.parseLong(String.valueOf(flat.get(i + 1))));
            }
            realtime.toTopic("/topic/stream." + streamId + ".comments", RealtimeEvent.of("stream.reactions", Map.of(
                    "streamId", streamId,
                    "counts", counts
            )));
        }
    }

    /**
     * Sends at most one viewer count per stream per tick, however many joins and leaves happened.
     */
    public void flushCounts() {
        List<String> ids = redis.opsForSet().pop(RedisKeys.streamCountDirty(), FLUSH_BATCH);
        if (ids == null) {
            return;
        }
        for (String streamId : ids) {
            publishCount(streamId);
        }
    }

    public void removeComment(GuestSession guest, String streamId, String eventId) {
        requireBroadcaster(guest, streamId);
        if (eventId == null || !eventId.matches("e_[a-f0-9]{16}")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "That comment cannot be removed.");
        }
        realtime.toTopic("/topic/stream." + streamId + ".comments", RealtimeEvent.of("stream.comment_removed", Map.of(
                "streamId", streamId,
                "eventId", eventId
        )));
    }

    public void onTrackPublished(String roomName, String identity) {
        if (roomName == null || !roomName.startsWith("s_")) {
            return;
        }
        if (!identity.equals(value(roomName, "broadcasterSubject"))) {
            return;
        }
        String status = value(roomName, "status");
        if ("STARTING".equals(status) || "RECONNECTING".equals(status)) {
            markLive(roomName);
        }
    }

    public void onBroadcasterLeft(String roomName, String identity) {
        if (roomName == null || !roomName.startsWith("s_") || !identity.equals(value(roomName, "broadcasterSubject"))) {
            return;
        }
        String status = value(roomName, "status");
        if ("LIVE".equals(status)) {
            transition(roomName, status, "RECONNECTING");
            redis.opsForHash().put(RedisKeys.stream(roomName), "status", "RECONNECTING");
            redis.opsForHash().put(RedisKeys.stream(roomName), "reconnectUntil", clock.instant().plus(properties.getStreaming().getReconnectGrace()).toString());
            redis.opsForZSet().remove(RedisKeys.streamDiscovery(), roomName);
            realtime.toTopic("/topic/stream." + roomName, RealtimeEvent.of("stream.reconnecting", Map.of("streamId", roomName)));
        }
    }

    public void sweep() {
        Set<String> live = redis.opsForZSet().range(RedisKeys.streamDiscovery(), 0, 200);
        sweepSet(live);
        Set<String> active = redis.opsForZSet().range(RedisKeys.streamActiveIndex(), 0, -1);
        if (active == null) {
            return;
        }
        for (String id : active) {
            String status = value(id, "status");
            if (status == null || "ENDED".equals(status) || "FAILED".equals(status)) {
                redis.opsForZSet().remove(RedisKeys.streamActiveIndex(), id);
            } else if ("RECONNECTING".equals(status) || "STARTING".equals(status) || "CREATED".equals(status)) {
                considerStale(id, status);
            }
        }
    }

    /** Every stream that has not ended yet, newest first, including ones still starting or reconnecting. */
    public List<OperatorStreamView> operatorList() {
        Set<String> ids = redis.opsForZSet().reverseRange(RedisKeys.streamActiveIndex(), 0, 199);
        List<OperatorStreamView> result = new ArrayList<>();
        if (ids == null) {
            return result;
        }
        for (String id : ids) {
            StreamView item = view(id, false);
            if (item.status() == null || "ENDED".equals(item.status()) || "FAILED".equals(item.status())) {
                continue;
            }
            result.add(new OperatorStreamView(item, value(id, "liveAt"), Boolean.TRUE.equals(redis.hasKey(RedisKeys.streamThumbnail(id)))));
        }
        return result;
    }

    public long liveCount() {
        Long size = redis.opsForZSet().size(RedisKeys.streamDiscovery());
        return size == null ? 0 : size;
    }

    private void sweepSet(Set<String> ids) {
        if (ids == null) {
            return;
        }
        for (String id : ids) {
            considerStale(id, value(id, "status"));
        }
    }

    private void considerStale(String id, String status) {
        if (status == null) {
            redis.opsForZSet().remove(RedisKeys.streamDiscovery(), id);
            return;
        }
        String guestId = value(id, "broadcasterGuestId");
        boolean present = guestId != null && Boolean.TRUE.equals(redis.hasKey(RedisKeys.guestPresence(guestId)));
        if ("LIVE".equals(status) && !present) {
            onBroadcasterLeft(id, value(id, "broadcasterSubject"));
            return;
        }
        if ("RECONNECTING".equals(status)) {
            String until = value(id, "reconnectUntil");
            if (until != null && clock.instant().isAfter(Instant.parse(until))) {
                endInternal(id, "reconnect_timeout");
            } else if (present && media.isPublishing(id, value(id, "broadcasterSubject"))) {
                markLive(id);
            }
        }
        if ("STARTING".equals(status) || "CREATED".equals(status)) {
            String created = value(id, "createdAt");
            if (created != null && clock.instant().isAfter(Instant.parse(created).plus(Duration.ofMinutes(2)))) {
                endInternal(id, "start_timeout");
            }
        }
    }

    private StreamView endInternal(String streamId, String reason) {
        String status = value(streamId, "status");
        if (status == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "STREAM_NOT_FOUND", "That stream is not available.");
        }
        if (!"ENDED".equals(status) && !"FAILED".equals(status)) {
            String target = "restricted".equals(reason) || "start_timeout".equals(reason) ? "FAILED" : "ENDED";
            if (StreamLifecycle.allows(status, "ENDING")) {
                redis.opsForHash().put(RedisKeys.stream(streamId), "status", "ENDING");
                status = "ENDING";
            }
            if (StreamLifecycle.allows(status, target)) {
                redis.opsForHash().put(RedisKeys.stream(streamId), "status", target);
                redis.opsForHash().put(RedisKeys.stream(streamId), "endedAt", clock.instant().toString());
            }
        }
        redis.opsForZSet().remove(RedisKeys.streamDiscovery(), streamId);
        redis.opsForZSet().remove(RedisKeys.streamActiveIndex(), streamId);
        String guestId = value(streamId, "broadcasterGuestId");
        if (guestId != null) {
            redis.delete(RedisKeys.guestStream(guestId));
        }
        redis.delete(RedisKeys.streamViewers(streamId));
        redis.delete(RedisKeys.streamThumbnail(streamId));
        redis.expire(RedisKeys.stream(streamId), Duration.ofMinutes(10));
        realtime.toTopic("/topic/stream." + streamId, RealtimeEvent.of("stream.ended", Map.of("streamId", streamId, "reason", reason)));
        media.deleteRoom(streamId);
        return view(streamId, false);
    }

    private void markLive(String streamId) {
        redis.opsForHash().put(RedisKeys.stream(streamId), "status", "LIVE");
        if (value(streamId, "liveAt") == null) {
            redis.opsForHash().put(RedisKeys.stream(streamId), "liveAt", clock.instant().toString());
            metrics.streamWentLive();
        }
        redis.opsForHash().delete(RedisKeys.stream(streamId), "reconnectUntil");
        redis.opsForZSet().add(RedisKeys.streamDiscovery(), streamId, clock.instant().toEpochMilli());
        touch(streamId);
        realtime.toTopic("/topic/stream." + streamId, RealtimeEvent.of("stream.started", Map.of("streamId", streamId)));
        requestCount(streamId);
    }

    private void requestCount(String streamId) {
        redis.opsForSet().add(RedisKeys.streamCountDirty(), streamId);
    }

    private void transition(String streamId, String from, String to) {
        if (!StreamLifecycle.allows(from, to)) {
            throw new ApiException(HttpStatus.CONFLICT, "STREAM_STATE", "That stream action is not available right now.");
        }
    }

    private StreamView requireBroadcaster(GuestSession guest, String streamId) {
        if (!guest.guestId().equals(value(streamId, "broadcasterGuestId"))) {
            throw new ApiException(HttpStatus.NOT_FOUND, "STREAM_NOT_FOUND", "That stream is not available.");
        }
        return view(streamId, true);
    }

    private void eligibility(GuestSession guest, boolean acknowledgedAdult, boolean acceptedGuidelines) {
        String mode = properties.getStreaming().getAgeAssuranceMode();
        if (!properties.getStreaming().isBroadcastEnabled() || "DISABLED".equalsIgnoreCase(mode)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "BROADCAST_DISABLED", "Public broadcasting is turned off on this server.");
        }
        if (!acknowledgedAdult || !acceptedGuidelines) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ACKNOWLEDGEMENT_REQUIRED",
                    "Confirm the 18+ policy and the community guidelines before going live. A checkbox is not identity verification.");
        }
        if ("PROVIDER_REQUIRED".equalsIgnoreCase(mode)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "AGE_ASSURANCE_REQUIRED",
                    "Public broadcasting stays off until an age-assurance provider is configured for this jurisdiction.");
        }
    }

    private void publishCount(String streamId) {
        pruneViewers(streamId);
        Long count = redis.opsForZSet().size(RedisKeys.streamViewers(streamId));
        realtime.toTopic("/topic/stream." + streamId, RealtimeEvent.of("stream.viewer_count", Map.of(
                "streamId", streamId,
                "viewers", count == null ? 0 : count
        )));
    }

    private void pruneViewers(String streamId) {
        long cutoff = clock.instant().toEpochMilli() - VIEWER_STALE_MS;
        redis.opsForZSet().removeRangeByScore(RedisKeys.streamViewers(streamId), 0, cutoff);
    }

    private void touch(String streamId) {
        redis.expire(RedisKeys.stream(streamId), properties.getRoom().getTtl());
    }

    private String value(String streamId, String field) {
        if (streamId == null) {
            return null;
        }
        Object value = redis.opsForHash().get(RedisKeys.stream(streamId), field);
        return value == null ? null : String.valueOf(value);
    }

    private StreamView view(String streamId, boolean owner) {
        pruneViewers(streamId);
        Long viewers = redis.opsForZSet().size(RedisKeys.streamViewers(streamId));
        int max = maxViewersFor(streamId);
        int count = viewers == null ? 0 : viewers.intValue();
        return new StreamView(
                streamId,
                value(streamId, "title"),
                value(streamId, "category"),
                value(streamId, "language"),
                value(streamId, "displayName"),
                value(streamId, "broadcasterSubject"),
                value(streamId, "status"),
                count,
                max,
                count >= max,
                value(streamId, "createdAt")
        );
    }

    public record StreamView(
            String streamId,
            String title,
            String category,
            String language,
            String displayName,
            String broadcasterRef,
            String status,
            int viewers,
            int maxViewers,
            boolean full,
            String createdAt
    ) {
    }

    public record OperatorStreamView(StreamView stream, String liveAt, boolean hasPreview) {
    }
}
