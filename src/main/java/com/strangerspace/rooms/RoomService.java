package com.strangerspace.rooms;

import com.strangerspace.common.ApiException;
import com.strangerspace.common.Ids;
import com.strangerspace.common.RedisKeys;
import com.strangerspace.config.AppProperties;
import com.strangerspace.connect.ConnectAgainService;
import com.strangerspace.guest.GuestSession;
import com.strangerspace.matchmaking.MatchJourneyService;
import com.strangerspace.matchmaking.MatchMode;
import com.strangerspace.matchmaking.QueuedGuest;
import com.strangerspace.media.IssuedMediaToken;
import com.strangerspace.media.MediaGateway;
import com.strangerspace.media.MediaPermission;
import com.strangerspace.games.RoomGameService;
import com.strangerspace.realtime.RealtimeEvent;
import com.strangerspace.realtime.RealtimePublisher;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class RoomService {

    private final StringRedisTemplate redis;
    private final AppProperties properties;
    private final Clock clock;
    private final MediaGateway media;
    private final RealtimePublisher realtime;
    private final RoomGameService roomGames;
    private final MatchJourneyService journey;
    private final ConnectAgainService connectAgain;

    public RoomService(
            StringRedisTemplate redis,
            AppProperties properties,
            Clock clock,
            MediaGateway media,
            RealtimePublisher realtime,
            @Lazy RoomGameService roomGames,
            MatchJourneyService journey,
            @Lazy ConnectAgainService connectAgain
    ) {
        this.redis = redis;
        this.properties = properties;
        this.clock = clock;
        this.media = media;
        this.realtime = realtime;
        this.roomGames = roomGames;
        this.journey = journey;
        this.connectAgain = connectAgain;
    }

    public String create(MatchMode mode, List<QueuedGuest> members) {
        return createPaired(mode, members, "MATCH");
    }

    /**
     * Opens a video room for matchmade, reconnect, or bridge participants.
     * {@code kind} is {@code MATCH}, {@code RECONNECT}, or {@code BRIDGE}.
     */
    public String createPaired(MatchMode mode, List<QueuedGuest> members, String kind) {
        String roomId = Ids.roomId();
        String roomKind = kind == null || kind.isBlank() ? "MATCH" : kind.trim().toUpperCase();
        Map<String, String> state = new HashMap<>();
        state.put("mode", mode.name());
        state.put("kind", roomKind);
        state.put("status", "OPEN");
        state.put("createdAt", clock.instant().toString());
        state.put("expected", Integer.toString(mode.size()));
        redis.opsForHash().putAll(RedisKeys.roomState(roomId), state);
        redis.expire(RedisKeys.roomState(roomId), properties.getRoom().getTtl());
        redis.opsForSet().add(RedisKeys.roomsOpen(), roomId);
        for (QueuedGuest member : members) {
            addMember(roomId, member.guestId(), member.displayName(), member.subjectRef());
            redis.opsForValue().set(RedisKeys.guestActive(member.guestId()), roomId, properties.getRoom().getTtl());
        }
        List<Map<String, String>> names = members.stream()
                .map(member -> Map.of("displayName", member.displayName()))
                .toList();
        for (QueuedGuest member : members) {
            if ("MATCH".equals(roomKind)) {
                Map<String, Object> found = new HashMap<>();
                found.put("roomId", roomId);
                found.put("mode", mode.name());
                found.put("participants", names);
                found.put("attemptId", member.attemptId() == null ? "" : member.attemptId());
                realtime.toGuest(member.guestId(), RealtimeEvent.of("match.found", found));
            }
            Map<String, Object> created = new HashMap<>();
            created.put("roomId", roomId);
            created.put("mode", mode.name());
            created.put("kind", roomKind);
            realtime.toGuest(member.guestId(), RealtimeEvent.of("room.created", created));
        }
        return roomId;
    }

    /** Admit a guest into an open room up to the room's expected capacity (friend join for Bridge). */
    public void admit(GuestSession guest, String roomId) {
        Map<Object, Object> state = requireOpenOrExisting(roomId);
        if (!"OPEN".equals(String.valueOf(state.get("status")))) {
            throw new ApiException(HttpStatus.CONFLICT, "ROOM_CLOSED", "That room is no longer open.");
        }
        if (isMember(roomId, guest.guestId())) {
            redis.opsForValue().set(RedisKeys.guestActive(guest.guestId()), roomId, properties.getRoom().getTtl());
            return;
        }
        String busy = activeRoom(guest.guestId());
        if (busy != null && !busy.equals(roomId)) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_IN_ROOM", "Leave your current call before joining another.");
        }
        int expected = expectedCapacity(state);
        Long size = redis.opsForSet().size(RedisKeys.roomMembers(roomId));
        if (size != null && size >= expected) {
            throw new ApiException(HttpStatus.CONFLICT, "ROOM_FULL", "That room is full.");
        }
        addMember(roomId, guest.guestId(), guest.displayName(), guest.subjectRef());
        redis.opsForValue().set(RedisKeys.guestActive(guest.guestId()), roomId, properties.getRoom().getTtl());
        realtime.toTopic("/topic/room." + roomId, RealtimeEvent.of("room.participant_joined", Map.of(
                "roomId", roomId,
                "displayName", guest.displayName()
        )));
    }

    public RoomStatusView status(GuestSession guest, String roomId) {
        Map<Object, Object> state = requireOpenOrExisting(roomId);
        if (!isMember(roomId, guest.guestId())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ROOM_NOT_FOUND", "That room is not available.");
        }
        return toView(roomId, state, guest.guestId());
    }

    public IssuedMediaToken joinToken(GuestSession guest, String roomId) {
        Map<Object, Object> state = requireOpenOrExisting(roomId);
        if (!"OPEN".equals(String.valueOf(state.get("status"))) || !isMember(roomId, guest.guestId())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ROOM_NOT_FOUND", "That room is not available.");
        }
        MediaPermission permission = MatchMode.ONE_TO_ONE.name().equals(String.valueOf(state.get("mode")))
                ? MediaPermission.privateCallParticipant()
                : MediaPermission.callParticipant();
        return media.issue(roomId, guest.subjectRef(), guest.displayName(), permission, "PARTICIPANT");
    }

    public void forceLeave(String guestId) {
        String roomId = activeRoom(guestId);
        if (roomId == null) {
            return;
        }
        Object name = redis.opsForHash().get(RedisKeys.roomMember(roomId, guestId), "displayName");
        Object subject = redis.opsForHash().get(RedisKeys.roomMember(roomId, guestId), "subjectRef");
        leave(new GuestSession(
                guestId,
                subject == null ? "" : String.valueOf(subject),
                name == null ? "Guest" : String.valueOf(name),
                clock.instant(),
                clock.instant(),
                properties.getRegion()
        ), roomId);
        if (subject != null) {
            media.removeParticipant(roomId, String.valueOf(subject));
        }
    }

    public void leave(GuestSession guest, String roomId) {
        if (!isMember(roomId, guest.guestId())) {
            releaseGuest(guest.guestId());
            return;
        }
        connectAgain.preserveWindow(roomId);
        String attemptId = journey.attemptForGuest(guest.guestId());
        removeMember(roomId, guest);
        if (!attemptId.isBlank()) {
            journey.record(attemptId, guest.guestId(), MatchJourneyService.USER_DISCONNECTED, Map.of("roomId", roomId));
        }
        Long remaining = redis.opsForSet().size(RedisKeys.roomMembers(roomId));
        boolean close = shouldClose(roomId, remaining);
        realtime.toTopic("/topic/room." + roomId, RealtimeEvent.of("room.participant_left", Map.of(
                "roomId", roomId,
                "displayName", guest.displayName()
        )));
        if (close) {
            close(roomId, "participant_left");
        } else {
            journey.clearGuest(guest.guestId());
        }
    }

    public void close(String roomId, String reason) {
        connectAgain.preserveWindow(roomId);
        roomGames.clearForRoom(roomId);
        redis.opsForHash().put(RedisKeys.roomState(roomId), "status", "CLOSED");
        Set<String> members = redis.opsForSet().members(RedisKeys.roomMembers(roomId));
        if (members != null) {
            for (String memberId : members) {
                String attemptId = journey.attemptForGuest(memberId);
                if (!attemptId.isBlank()) {
                    journey.record(attemptId, memberId, MatchJourneyService.PARTNER_DISCONNECTED, Map.of(
                            "roomId", roomId,
                            "reason", reason == null ? "" : reason
                    ));
                }
                journey.clearGuest(memberId);
                releaseGuest(memberId);
                realtime.toGuest(memberId, RealtimeEvent.of("room.closed", Map.of("roomId", roomId, "reason", reason)));
            }
        }
        redis.delete(RedisKeys.roomMembers(roomId));
        redis.opsForSet().remove(RedisKeys.roomsOpen(), roomId);
        redis.expire(RedisKeys.roomState(roomId), java.time.Duration.ofMinutes(2));
        realtime.toTopic("/topic/room." + roomId, RealtimeEvent.of("room.closed", Map.of("roomId", roomId, "reason", reason)));
        media.deleteRoom(roomId);
    }

    public boolean isMember(String roomId, String guestId) {
        return Boolean.TRUE.equals(redis.opsForSet().isMember(RedisKeys.roomMembers(roomId), guestId));
    }

    public java.util.List<String> memberSubjects(String roomId) {
        Set<String> members = redis.opsForSet().members(RedisKeys.roomMembers(roomId));
        java.util.List<String> subjects = new ArrayList<>();
        if (members == null) {
            return subjects;
        }
        for (String memberId : members) {
            Object subject = redis.opsForHash().get(RedisKeys.roomMember(roomId, memberId), "subjectRef");
            if (subject != null) {
                subjects.add(String.valueOf(subject));
            }
        }
        return subjects;
    }

    public ParticipantView requireMember(String roomId, String guestId) {
        if (!isMember(roomId, guestId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You are not in this room.");
        }
        Map<Object, Object> member = redis.opsForHash().entries(RedisKeys.roomMember(roomId, guestId));
        return new ParticipantView(
                String.valueOf(member.get("subjectRef")),
                String.valueOf(member.get("displayName")),
                true
        );
    }

    public String activeRoom(String guestId) {
        String active = redis.opsForValue().get(RedisKeys.guestActive(guestId));
        if (active != null && active.startsWith("r_") && isMember(active, guestId)) {
            Object status = redis.opsForHash().get(RedisKeys.roomState(active), "status");
            if ("OPEN".equals(String.valueOf(status))) {
                return active;
            }
        }
        return null;
    }

    public long openCount() {
        Long size = redis.opsForSet().size(RedisKeys.roomsOpen());
        return size == null ? 0 : size;
    }

    public void sweepStale() {
        Set<String> rooms = redis.opsForSet().members(RedisKeys.roomsOpen());
        if (rooms == null) {
            return;
        }
        Instant now = clock.instant();
        Duration grace = properties.getRoom().getDisconnectGrace();
        for (String roomId : rooms) {
            Set<String> members = redis.opsForSet().members(RedisKeys.roomMembers(roomId));
            if (members == null || members.isEmpty()) {
                close(roomId, "empty");
                continue;
            }
            List<String> stale = new ArrayList<>();
            for (String memberId : members) {
                if (Boolean.TRUE.equals(redis.hasKey(RedisKeys.guestPresence(memberId)))) {
                    redis.delete(RedisKeys.guestAbsent(memberId));
                    continue;
                }
                String absentKey = RedisKeys.guestAbsent(memberId);
                String marked = redis.opsForValue().get(absentKey);
                if (marked == null || marked.isBlank()) {
                    redis.opsForValue().set(absentKey, now.toString(), grace.multipliedBy(4));
                    continue;
                }
                try {
                    Instant since = Instant.parse(marked);
                    if (Duration.between(since, now).compareTo(grace) >= 0) {
                        stale.add(memberId);
                    }
                } catch (RuntimeException ignored) {
                    stale.add(memberId);
                }
            }
            for (String memberId : stale) {
                Object name = redis.opsForHash().get(RedisKeys.roomMember(roomId, memberId), "displayName");
                String attemptId = journey.attemptForGuest(memberId);
                if (!attemptId.isBlank()) {
                    journey.record(attemptId, memberId, MatchJourneyService.USER_DISCONNECTED, Map.of(
                            "roomId", roomId,
                            "reason", "presence_lost"
                    ));
                }
                journey.clearGuest(memberId);
                redis.delete(RedisKeys.guestAbsent(memberId));
                removeMember(roomId, memberId, name == null ? "Guest" : String.valueOf(name));
                realtime.toTopic("/topic/room." + roomId, RealtimeEvent.of("room.participant_left", Map.of(
                        "roomId", roomId,
                        "displayName", name == null ? "Guest" : String.valueOf(name)
                )));
            }
            Long remaining = redis.opsForSet().size(RedisKeys.roomMembers(roomId));
            if (shouldClose(roomId, remaining)) {
                close(roomId, "disconnect");
            }
        }
    }

    public String roomKind(String roomId) {
        Object kind = redis.opsForHash().get(RedisKeys.roomState(roomId), "kind");
        return kind == null || String.valueOf(kind).isBlank() ? "MATCH" : String.valueOf(kind);
    }

    public String roomStatus(String roomId) {
        Object status = redis.opsForHash().get(RedisKeys.roomState(roomId), "status");
        return status == null ? "" : String.valueOf(status);
    }

    public MatchMode roomMode(String roomId) {
        return modeOf(roomId);
    }

    public List<MemberSnapshot> listMembers(String roomId) {
        Set<String> members = redis.opsForSet().members(RedisKeys.roomMembers(roomId));
        List<MemberSnapshot> result = new ArrayList<>();
        if (members == null) {
            return result;
        }
        for (String memberId : members) {
            Map<Object, Object> member = redis.opsForHash().entries(RedisKeys.roomMember(roomId, memberId));
            if (member.isEmpty()) {
                continue;
            }
            result.add(new MemberSnapshot(
                    memberId,
                    String.valueOf(member.getOrDefault("subjectRef", "")),
                    String.valueOf(member.getOrDefault("displayName", "Guest"))
            ));
        }
        return result;
    }

    private void addMember(String roomId, String guestId, String displayName, String subjectRef) {
        redis.opsForSet().add(RedisKeys.roomMembers(roomId), guestId);
        redis.expire(RedisKeys.roomMembers(roomId), properties.getRoom().getTtl());
        Map<String, String> member = Map.of(
                "displayName", displayName,
                "subjectRef", subjectRef,
                "joinedAt", clock.instant().toString()
        );
        redis.opsForHash().putAll(RedisKeys.roomMember(roomId, guestId), member);
        redis.expire(RedisKeys.roomMember(roomId, guestId), properties.getRoom().getTtl());
        redis.opsForValue().set(RedisKeys.guestRoom(guestId), roomId, properties.getRoom().getTtl());
    }

    private void removeMember(String roomId, GuestSession guest) {
        removeMember(roomId, guest.guestId(), guest.displayName());
    }

    private void removeMember(String roomId, String guestId, String displayName) {
        redis.opsForSet().remove(RedisKeys.roomMembers(roomId), guestId);
        redis.delete(RedisKeys.roomMember(roomId, guestId));
        releaseGuest(guestId);
    }

    private void releaseGuest(String guestId) {
        redis.delete(RedisKeys.guestActive(guestId));
        redis.delete(RedisKeys.guestRoom(guestId));
        redis.delete(RedisKeys.guestQueue(guestId));
        redis.delete(RedisKeys.matchMeta(guestId));
    }

    private Map<Object, Object> requireOpenOrExisting(String roomId) {
        if (roomId == null || !roomId.matches("r_[a-f0-9]{32}")) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ROOM_NOT_FOUND", "That room is not available.");
        }
        Map<Object, Object> state = redis.opsForHash().entries(RedisKeys.roomState(roomId));
        if (state.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ROOM_NOT_FOUND", "That room is not available.");
        }
        return state;
    }

    private boolean shouldClose(String roomId, Long remaining) {
        if (remaining == null || remaining < 1) {
            return true;
        }
        if ("BRIDGE".equals(roomKind(roomId))) {
            return false;
        }
        MatchMode mode = modeOf(roomId);
        return mode == MatchMode.ONE_TO_ONE || remaining < 2;
    }

    private static int expectedCapacity(Map<Object, Object> state) {
        Object raw = state.get("expected");
        if (raw == null) {
            return 4;
        }
        try {
            return Math.max(1, Integer.parseInt(String.valueOf(raw)));
        } catch (NumberFormatException ignored) {
            return 4;
        }
    }

    private MatchMode modeOf(String roomId) {
        Object mode = redis.opsForHash().get(RedisKeys.roomState(roomId), "mode");
        MatchMode parsed = MatchMode.from(mode == null ? "" : String.valueOf(mode));
        return parsed == null ? MatchMode.GROUP_4 : parsed;
    }

    private RoomStatusView toView(String roomId, Map<Object, Object> state, String selfId) {
        Set<String> members = redis.opsForSet().members(RedisKeys.roomMembers(roomId));
        List<ParticipantView> participants = new ArrayList<>();
        if (members != null) {
            for (String memberId : members) {
                Map<Object, Object> member = redis.opsForHash().entries(RedisKeys.roomMember(roomId, memberId));
                participants.add(new ParticipantView(
                        String.valueOf(member.get("subjectRef")),
                        String.valueOf(member.get("displayName")),
                        memberId.equals(selfId)
                ));
            }
        }
        return new RoomStatusView(
                roomId,
                String.valueOf(state.get("mode")),
                String.valueOf(state.get("status")),
                participants,
                Instant.parse(String.valueOf(state.get("createdAt")))
        );
    }

    public record ParticipantView(String participantRef, String displayName, boolean self) {
    }

    public record RoomStatusView(String roomId, String mode, String status, List<ParticipantView> participants, Instant createdAt) {
    }

    public record MemberSnapshot(String guestId, String subjectRef, String displayName) {
    }
}
