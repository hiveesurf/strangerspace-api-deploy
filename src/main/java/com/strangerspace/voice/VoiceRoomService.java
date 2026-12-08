package com.strangerspace.voice;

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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class VoiceRoomService {

    public static final Set<Integer> ALLOWED_CAPACITIES = Set.of(2, 4, 8);
    private static final long MEMBER_STALE_MS = 40_000;
    private static final long FLUSH_BATCH = 200;

    private final StringRedisTemplate redis;
    private final AppProperties properties;
    private final Clock clock;
    private final MediaGateway media;
    private final RestrictionService restrictions;
    private final RateLimiter rateLimiter;
    private final BlockService blocks;
    private final RealtimePublisher realtime;
    private final AppMetrics metrics;

    public VoiceRoomService(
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

    public VoiceRoomView create(
            GuestSession guest,
            String topicRaw,
            String categoryRaw,
            String languageRaw,
            boolean acknowledgedAdult,
            boolean acceptedGuidelines,
            Integer maxParticipantsRaw
    ) {
        if (!acknowledgedAdult || !acceptedGuidelines) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ACKNOWLEDGEMENT_REQUIRED",
                    "Confirm the 18+ policy and the community guidelines before starting a voice room.");
        }
        restrictions.assertCanParticipate(guest.subjectRef());
        rateLimiter.hit(guest.subjectRef(), "voice-create", properties.getRateLimit().getStreamCreatePerHour(), Duration.ofHours(1));
        assertNotBusy(guest);

        int maxParticipants = maxParticipantsRaw == null ? 4 : maxParticipantsRaw;
        if (!ALLOWED_CAPACITIES.contains(maxParticipants)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Choose a room size of 2, 4, or 8 people.");
        }
        String topic = TextSanitizer.title(topicRaw, 80);
        String category = Catalog.category(categoryRaw);
        String language = Catalog.language(languageRaw);
        if (topic.length() < 3 || category == null || language == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Add a topic, category, and language.");
        }

        String id = Ids.voiceRoomId();
        Map<String, String> fields = new HashMap<>();
        fields.put("creatorGuestId", guest.guestId());
        fields.put("creatorSubject", guest.subjectRef());
        fields.put("displayName", guest.displayName());
        fields.put("topic", topic);
        fields.put("category", category);
        fields.put("language", language.isBlank() ? "any" : language);
        fields.put("maxParticipants", Integer.toString(maxParticipants));
        fields.put("status", "OPEN");
        fields.put("createdAt", clock.instant().toString());
        redis.opsForHash().putAll(RedisKeys.voiceRoom(id), fields);
        redis.expire(RedisKeys.voiceRoom(id), properties.getRoom().getTtl());
        redis.opsForZSet().add(RedisKeys.voiceDiscovery(), id, clock.instant().toEpochMilli());

        if (!claimSeat(id, guest.guestId())) {
            redis.delete(RedisKeys.voiceRoom(id));
            redis.opsForZSet().remove(RedisKeys.voiceDiscovery(), id);
            throw new ApiException(HttpStatus.CONFLICT, "VOICE_CAPACITY", "Could not reserve your seat in the new room.");
        }
        rememberMember(id, guest);
        redis.opsForValue().set(RedisKeys.guestVoice(guest.guestId()), id, properties.getRoom().getTtl());
        publishCount(id);
        metrics.voiceRoomCreated(maxParticipants);
        return view(id);
    }

    public IssuedMediaToken joinToken(GuestSession guest, String roomId) {
        String status = value(roomId, "status");
        if (status == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "VOICE_NOT_FOUND", "That voice room is not available.");
        }
        if (!"OPEN".equals(status)) {
            throw new ApiException(HttpStatus.CONFLICT, "VOICE_ENDED", "This voice room has ended.");
        }
        restrictions.assertCanParticipate(guest.subjectRef());
        assertNotBusyElsewhere(guest, roomId);
        assertNotBlocked(guest, roomId);

        if (!claimSeat(roomId, guest.guestId())) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "VOICE_CAPACITY", "This voice room is full.");
        }
        rememberMember(roomId, guest);
        redis.opsForValue().set(RedisKeys.guestVoice(guest.guestId()), roomId, properties.getRoom().getTtl());
        touch(roomId);
        requestCount(roomId);
        return media.issue(roomId, guest.subjectRef(), guest.displayName(), MediaPermission.voiceParticipant(), "VOICE");
    }

    public void leave(GuestSession guest, String roomId) {
        redis.opsForZSet().remove(RedisKeys.voiceMembers(roomId), guest.guestId());
        redis.delete(RedisKeys.voiceMember(roomId, guest.guestId()));
        String bound = redis.opsForValue().get(RedisKeys.guestVoice(guest.guestId()));
        if (roomId.equals(bound)) {
            redis.delete(RedisKeys.guestVoice(guest.guestId()));
        }
        pruneMembers(roomId);
        Long remaining = redis.opsForZSet().size(RedisKeys.voiceMembers(roomId));
        if (remaining == null || remaining == 0) {
            endInternal(roomId, "empty");
            return;
        }
        requestCount(roomId);
    }

    public void heartbeat(GuestSession guest, String roomId) {
        if (redis.opsForZSet().score(RedisKeys.voiceMembers(roomId), guest.guestId()) != null) {
            redis.opsForZSet().add(RedisKeys.voiceMembers(roomId), guest.guestId(), clock.instant().toEpochMilli());
            touch(roomId);
        }
    }

    public List<VoiceRoomView> list(String category, String language, String query) {
        Set<String> ids = redis.opsForZSet().reverseRange(RedisKeys.voiceDiscovery(), 0, 99);
        List<VoiceRoomView> result = new ArrayList<>();
        if (ids == null) {
            return result;
        }
        String needle = query == null ? "" : query.trim().toLowerCase();
        for (String id : ids) {
            VoiceRoomView item = view(id);
            if (!"OPEN".equals(item.status())) {
                redis.opsForZSet().remove(RedisKeys.voiceDiscovery(), id);
                continue;
            }
            if (category != null && !category.isBlank() && !category.equalsIgnoreCase(item.category())) {
                continue;
            }
            if (language != null && !language.isBlank() && !"any".equalsIgnoreCase(language) && !language.equalsIgnoreCase(item.language())) {
                continue;
            }
            if (!needle.isEmpty()
                    && !item.topic().toLowerCase().contains(needle)
                    && !item.displayName().toLowerCase().contains(needle)) {
                continue;
            }
            result.add(item);
        }
        return result;
    }

    public VoiceRoomView get(String roomId) {
        if (!redis.hasKey(RedisKeys.voiceRoom(roomId))) {
            throw new ApiException(HttpStatus.NOT_FOUND, "VOICE_NOT_FOUND", "That voice room is not available.");
        }
        return view(roomId);
    }

    public boolean isMember(String roomId, String guestId) {
        return roomId != null && guestId != null
                && redis.opsForZSet().score(RedisKeys.voiceMembers(roomId), guestId) != null;
    }

    public boolean claimSeat(String roomId, String guestId) {
        long now = clock.instant().toEpochMilli();
        Long admitted = redis.execute(
                VoiceScripts.CLAIM_SEAT,
                List.of(RedisKeys.voiceMembers(roomId)),
                guestId,
                Long.toString(now),
                Long.toString(now - MEMBER_STALE_MS),
                Integer.toString(maxParticipantsFor(roomId)),
                Long.toString(properties.getRoom().getTtl().toSeconds())
        );
        return admitted != null && admitted == 1L;
    }

    public void sweep() {
        Set<String> ids = redis.opsForZSet().range(RedisKeys.voiceDiscovery(), 0, 200);
        if (ids == null) {
            return;
        }
        for (String id : ids) {
            pruneMembers(id);
            Long size = redis.opsForZSet().size(RedisKeys.voiceMembers(id));
            if (size == null || size == 0) {
                endInternal(id, "stale_empty");
            } else {
                requestCount(id);
            }
        }
    }

    public void flushCounts() {
        List<String> ids = redis.opsForSet().pop(RedisKeys.voiceCountDirty(), FLUSH_BATCH);
        if (ids == null) {
            return;
        }
        for (String roomId : ids) {
            if ("OPEN".equals(value(roomId, "status"))) {
                publishCount(roomId);
            }
        }
    }

    private void endInternal(String roomId, String reason) {
        String status = value(roomId, "status");
        if (status == null || "ENDED".equals(status)) {
            redis.opsForZSet().remove(RedisKeys.voiceDiscovery(), roomId);
            return;
        }
        redis.opsForHash().put(RedisKeys.voiceRoom(roomId), "status", "ENDED");
        redis.opsForHash().put(RedisKeys.voiceRoom(roomId), "endedAt", clock.instant().toString());
        redis.opsForZSet().remove(RedisKeys.voiceDiscovery(), roomId);

        Set<String> members = redis.opsForZSet().range(RedisKeys.voiceMembers(roomId), 0, -1);
        if (members != null) {
            for (String guestId : members) {
                String bound = redis.opsForValue().get(RedisKeys.guestVoice(guestId));
                if (roomId.equals(bound)) {
                    redis.delete(RedisKeys.guestVoice(guestId));
                }
                redis.delete(RedisKeys.voiceMember(roomId, guestId));
            }
        }
        redis.delete(RedisKeys.voiceMembers(roomId));
        redis.expire(RedisKeys.voiceRoom(roomId), Duration.ofMinutes(10));
        realtime.toTopic("/topic/voice." + roomId, RealtimeEvent.of("voice.ended", Map.of("roomId", roomId, "reason", reason)));
        media.deleteRoom(roomId);
    }

    private void assertNotBusy(GuestSession guest) {
        String meet = redis.opsForValue().get(RedisKeys.guestRoom(guest.guestId()));
        if (meet != null && Boolean.TRUE.equals(redis.hasKey(RedisKeys.roomState(meet)))) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_IN_CALL", "Leave your current call before joining a voice room.");
        }
        String existing = redis.opsForValue().get(RedisKeys.guestVoice(guest.guestId()));
        if (existing != null && "OPEN".equals(value(existing, "status"))) {
            throw new ApiException(HttpStatus.CONFLICT, "VOICE_ALREADY_IN",
                    "You are already in a voice room. Leave it before starting another.",
                    Map.of("roomId", existing));
        }
    }

    private void assertNotBusyElsewhere(GuestSession guest, String roomId) {
        String meet = redis.opsForValue().get(RedisKeys.guestRoom(guest.guestId()));
        if (meet != null && Boolean.TRUE.equals(redis.hasKey(RedisKeys.roomState(meet)))) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_IN_CALL", "Leave your current call before joining a voice room.");
        }
        String existing = redis.opsForValue().get(RedisKeys.guestVoice(guest.guestId()));
        if (existing != null && !existing.equals(roomId) && "OPEN".equals(value(existing, "status"))) {
            throw new ApiException(HttpStatus.CONFLICT, "VOICE_ALREADY_IN",
                    "You are already in another voice room.",
                    Map.of("roomId", existing));
        }
    }

    private void assertNotBlocked(GuestSession guest, String roomId) {
        Set<String> members = redis.opsForZSet().range(RedisKeys.voiceMembers(roomId), 0, -1);
        if (members == null) {
            return;
        }
        for (String otherGuestId : members) {
            if (otherGuestId.equals(guest.guestId())) {
                continue;
            }
            Object subject = redis.opsForHash().get(RedisKeys.voiceMember(roomId, otherGuestId), "subjectRef");
            if (subject != null && blocks.blocked(guest.subjectRef(), String.valueOf(subject))) {
                throw new ApiException(HttpStatus.FORBIDDEN, "BLOCKED", "You cannot join this voice room.");
            }
        }
        String creator = value(roomId, "creatorSubject");
        if (creator != null && blocks.blocked(guest.subjectRef(), creator)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "BLOCKED", "You cannot join this voice room.");
        }
    }

    private void rememberMember(String roomId, GuestSession guest) {
        Map<String, String> meta = new HashMap<>();
        meta.put("displayName", guest.displayName());
        meta.put("subjectRef", guest.subjectRef());
        redis.opsForHash().putAll(RedisKeys.voiceMember(roomId, guest.guestId()), meta);
        redis.expire(RedisKeys.voiceMember(roomId, guest.guestId()), properties.getRoom().getTtl());
    }

    private void requestCount(String roomId) {
        redis.opsForSet().add(RedisKeys.voiceCountDirty(), roomId);
    }

    private void publishCount(String roomId) {
        pruneMembers(roomId);
        Long count = redis.opsForZSet().size(RedisKeys.voiceMembers(roomId));
        realtime.toTopic("/topic/voice." + roomId, RealtimeEvent.of("voice.member_count", Map.of(
                "roomId", roomId,
                "participants", count == null ? 0 : count
        )));
    }

    private void pruneMembers(String roomId) {
        long cutoff = clock.instant().toEpochMilli() - MEMBER_STALE_MS;
        Set<String> removed = redis.opsForZSet().rangeByScore(RedisKeys.voiceMembers(roomId), 0, cutoff);
        redis.opsForZSet().removeRangeByScore(RedisKeys.voiceMembers(roomId), 0, cutoff);
        if (removed != null) {
            for (String guestId : removed) {
                redis.delete(RedisKeys.voiceMember(roomId, guestId));
                String bound = redis.opsForValue().get(RedisKeys.guestVoice(guestId));
                if (roomId.equals(bound)) {
                    redis.delete(RedisKeys.guestVoice(guestId));
                }
            }
        }
    }

    private void touch(String roomId) {
        redis.expire(RedisKeys.voiceRoom(roomId), properties.getRoom().getTtl());
    }

    private int maxParticipantsFor(String roomId) {
        String raw = value(roomId, "maxParticipants");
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
        return 4;
    }

    private String value(String roomId, String field) {
        if (roomId == null) {
            return null;
        }
        Object value = redis.opsForHash().get(RedisKeys.voiceRoom(roomId), field);
        return value == null ? null : String.valueOf(value);
    }

    private VoiceRoomView view(String roomId) {
        pruneMembers(roomId);
        Long participants = redis.opsForZSet().size(RedisKeys.voiceMembers(roomId));
        int max = maxParticipantsFor(roomId);
        int count = participants == null ? 0 : participants.intValue();
        return new VoiceRoomView(
                roomId,
                value(roomId, "topic"),
                value(roomId, "category"),
                value(roomId, "language"),
                value(roomId, "displayName"),
                value(roomId, "creatorSubject"),
                value(roomId, "status"),
                count,
                max,
                count >= max,
                value(roomId, "createdAt")
        );
    }

    public record VoiceRoomView(
            String roomId,
            String topic,
            String category,
            String language,
            String displayName,
            String creatorRef,
            String status,
            int participants,
            int maxParticipants,
            boolean full,
            String createdAt
    ) {
    }
}
