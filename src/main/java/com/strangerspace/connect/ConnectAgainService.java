package com.strangerspace.connect;

import com.strangerspace.common.ApiException;
import com.strangerspace.common.Ids;
import com.strangerspace.common.RedisKeys;
import com.strangerspace.guest.GuestSession;
import com.strangerspace.matchmaking.MatchMode;
import com.strangerspace.observability.AppMetrics;
import com.strangerspace.realtime.RealtimeEvent;
import com.strangerspace.realtime.RealtimePublisher;
import com.strangerspace.rooms.RoomService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class ConnectAgainService {

    public static final Duration DECISION_WINDOW = Duration.ofSeconds(30);

    private final StringRedisTemplate redis;
    private final JdbcTemplate jdbc;
    private final RoomService rooms;
    private final BondIdentityService bonds;
    private final RealtimePublisher realtime;
    private final AppMetrics metrics;
    private final Clock clock;

    public ConnectAgainService(
            StringRedisTemplate redis,
            JdbcTemplate jdbc,
            RoomService rooms,
            BondIdentityService bonds,
            RealtimePublisher realtime,
            AppMetrics metrics,
            Clock clock
    ) {
        this.redis = redis;
        this.jdbc = jdbc;
        this.rooms = rooms;
        this.bonds = bonds;
        this.realtime = realtime;
        this.metrics = metrics;
        this.clock = clock;
    }

    /**
     * Snapshot both participants into the Connect Again window before room membership is cleared.
     * Safe to call repeatedly; no-ops when meta already exists or the room is not a 1:1 match.
     */
    public void preserveWindow(String roomId) {
        Map<Object, Object> existing = redis.opsForHash().entries(RedisKeys.connectMeta(roomId));
        if (!existing.isEmpty()) {
            return;
        }
        if (rooms.roomMode(roomId) != MatchMode.ONE_TO_ONE) {
            return;
        }
        List<RoomService.MemberSnapshot> members = rooms.listMembers(roomId);
        if (members.size() < 2) {
            return;
        }
        RoomService.MemberSnapshot a = members.get(0);
        RoomService.MemberSnapshot b = members.get(1);
        Instant expiresAt = clock.instant().plus(DECISION_WINDOW);
        Map<String, String> meta = new LinkedHashMap<>();
        meta.put("guestA", a.guestId());
        meta.put("guestB", b.guestId());
        meta.put("subjectA", a.subjectRef());
        meta.put("subjectB", b.subjectRef());
        meta.put("nameA", a.displayName());
        meta.put("nameB", b.displayName());
        String bondA = bonds.bondIdForGuest(a.guestId());
        String bondB = bonds.bondIdForGuest(b.guestId());
        meta.put("bondA", bondA == null ? "" : bondA);
        meta.put("bondB", bondB == null ? "" : bondB);
        meta.put("expiresAt", expiresAt.toString());
        meta.put("connectionId", "");
        redis.opsForHash().putAll(RedisKeys.connectMeta(roomId), meta);
        redis.expire(RedisKeys.connectMeta(roomId), DECISION_WINDOW.plusSeconds(120));
    }

    public ConnectStatus express(GuestSession guest, String roomId) {
        String bondId = bonds.requireLoggedInBond(guest);
        Map<Object, Object> meta = ensureMeta(guest, bondId, roomId, true);
        Instant expiresAt = Instant.parse(String.valueOf(meta.get("expiresAt")));
        Instant now = clock.instant();
        if (!now.isBefore(expiresAt)) {
            metrics.connectEvent("connect_expired");
            return statusFor(guest, roomId, meta);
        }
        String offerKey = RedisKeys.connectOffer(roomId);
        redis.opsForHash().put(offerKey, guest.guestId(), "INTERESTED");
        redis.expire(offerKey, DECISION_WINDOW.plusSeconds(60));
        metrics.connectEvent("connect_again_selected");

        String otherGuestId = otherGuestId(meta, guest.guestId());
        Object otherOffer = otherGuestId == null ? null : redis.opsForHash().get(offerKey, otherGuestId);
        if ("INTERESTED".equals(String.valueOf(otherOffer))) {
            createMutual(guest, bondId, roomId, meta, otherGuestId);
        }
        return statusFor(guest, roomId, redis.opsForHash().entries(RedisKeys.connectMeta(roomId)));
    }

    public ConnectStatus withdraw(GuestSession guest, String roomId) {
        bonds.requireLoggedInBond(guest);
        Map<Object, Object> meta = redis.opsForHash().entries(RedisKeys.connectMeta(roomId));
        if (meta.isEmpty() || !isParticipant(meta, guest.guestId())) {
            return new ConnectStatus("IDLE", 0, null);
        }
        if (meta.get("connectionId") != null && !String.valueOf(meta.get("connectionId")).isBlank()) {
            return statusFor(guest, roomId, meta);
        }
        redis.opsForHash().put(RedisKeys.connectOffer(roomId), guest.guestId(), "WITHDRAWN");
        redis.expire(RedisKeys.connectOffer(roomId), DECISION_WINDOW.plusSeconds(60));
        metrics.connectEvent("connect_withdrawn");
        return statusFor(guest, roomId, meta);
    }

    public ConnectStatus status(GuestSession guest, String roomId) {
        bonds.requireLoggedInBond(guest);
        Map<Object, Object> meta = redis.opsForHash().entries(RedisKeys.connectMeta(roomId));
        if (meta.isEmpty()) {
            return new ConnectStatus("IDLE", 0, null);
        }
        if (!isParticipant(meta, guest.guestId())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ROOM_NOT_FOUND", "That room is not available.");
        }
        return statusFor(guest, roomId, meta);
    }

    private Map<Object, Object> ensureMeta(GuestSession guest, String bondId, String roomId, boolean creating) {
        Map<Object, Object> existing = redis.opsForHash().entries(RedisKeys.connectMeta(roomId));
        if (!existing.isEmpty()) {
            if (!isParticipant(existing, guest.guestId())) {
                throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You were not in that conversation.");
            }
            putBond(existing, roomId, guest.guestId(), bondId, guest.displayName());
            return redis.opsForHash().entries(RedisKeys.connectMeta(roomId));
        }
        if (!creating) {
            return Map.of();
        }
        if (!rooms.isMember(roomId, guest.guestId())) {
            throw new ApiException(HttpStatus.CONFLICT, "CONNECT_WINDOW_CLOSED", "Connect Again is only available right after that chat.");
        }
        if (rooms.roomMode(roomId) != MatchMode.ONE_TO_ONE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Connect Again is only for one-to-one chats.");
        }
        List<RoomService.MemberSnapshot> members = rooms.listMembers(roomId);
        if (members.size() != 2) {
            throw new ApiException(HttpStatus.CONFLICT, "CONNECT_UNAVAILABLE", "Connect Again needs both people from the chat.");
        }
        RoomService.MemberSnapshot self = members.stream()
                .filter(member -> member.guestId().equals(guest.guestId()))
                .findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You were not in that conversation."));
        RoomService.MemberSnapshot other = members.stream()
                .filter(member -> !member.guestId().equals(guest.guestId()))
                .findFirst()
                .orElseThrow();

        Instant expiresAt = clock.instant().plus(DECISION_WINDOW);
        Map<String, String> meta = new LinkedHashMap<>();
        meta.put("guestA", self.guestId());
        meta.put("guestB", other.guestId());
        meta.put("subjectA", self.subjectRef());
        meta.put("subjectB", other.subjectRef());
        meta.put("nameA", self.displayName());
        meta.put("nameB", other.displayName());
        meta.put("bondA", bondId);
        String otherBond = bonds.bondIdForGuest(other.guestId());
        meta.put("bondB", otherBond == null ? "" : otherBond);
        meta.put("expiresAt", expiresAt.toString());
        meta.put("connectionId", "");
        redis.opsForHash().putAll(RedisKeys.connectMeta(roomId), meta);
        redis.expire(RedisKeys.connectMeta(roomId), DECISION_WINDOW.plusSeconds(120));
        return new HashMap<>(meta);
    }

    private void putBond(Map<Object, Object> meta, String roomId, String guestId, String bondId, String displayName) {
        if (guestId.equals(String.valueOf(meta.get("guestA")))) {
            redis.opsForHash().put(RedisKeys.connectMeta(roomId), "bondA", bondId);
            if (displayName != null && !displayName.isBlank()) {
                redis.opsForHash().put(RedisKeys.connectMeta(roomId), "nameA", displayName);
            }
        } else if (guestId.equals(String.valueOf(meta.get("guestB")))) {
            redis.opsForHash().put(RedisKeys.connectMeta(roomId), "bondB", bondId);
            if (displayName != null && !displayName.isBlank()) {
                redis.opsForHash().put(RedisKeys.connectMeta(roomId), "nameB", displayName);
            }
        }
    }

    private void createMutual(GuestSession guest, String bondId, String roomId, Map<Object, Object> meta, String otherGuestId) {
        if (meta.get("connectionId") != null && !String.valueOf(meta.get("connectionId")).isBlank()) {
            return;
        }
        String bondA = String.valueOf(meta.get("bondA"));
        String bondB = String.valueOf(meta.get("bondB"));
        if (guest.guestId().equals(String.valueOf(meta.get("guestA")))) {
            bondA = bondId;
        } else {
            bondB = bondId;
        }
        if (bondA == null || bondA.isBlank() || bondB == null || bondB.isBlank()) {
            return;
        }
        Boolean claimed = redis.opsForValue().setIfAbsent(
                "connect:done:" + roomId,
                "1",
                DECISION_WINDOW.plusMinutes(10)
        );
        if (!Boolean.TRUE.equals(claimed)) {
            return;
        }
        String low = bondA.compareTo(bondB) < 0 ? bondA : bondB;
        String high = low.equals(bondA) ? bondB : bondA;
        String labelLow = low.equals(bondA) ? String.valueOf(meta.get("nameA")) : String.valueOf(meta.get("nameB"));
        String labelHigh = high.equals(bondA) ? String.valueOf(meta.get("nameA")) : String.valueOf(meta.get("nameB"));
        String connectionId = Ids.connectionId();
        Instant now = clock.instant();
        try {
            jdbc.update(
                    """
                    insert into connections (id, bond_low, bond_high, label_low, label_high, created_at)
                    values (?, ?, ?, ?, ?, ?)
                    on conflict (bond_low, bond_high) do update
                    set removed_at = null, removed_by = null,
                        label_low = excluded.label_low, label_high = excluded.label_high,
                        created_at = excluded.created_at
                    """,
                    connectionId,
                    low,
                    high,
                    truncate(labelLow, 80),
                    truncate(labelHigh, 80),
                    java.sql.Timestamp.from(now)
            );
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "select id from connections where bond_low = ? and bond_high = ? and removed_at is null",
                    low,
                    high
            );
            if (!rows.isEmpty()) {
                connectionId = String.valueOf(rows.getFirst().get("id"));
            }
        } catch (RuntimeException exception) {
            redis.delete("connect:done:" + roomId);
            throw exception;
        }
        redis.opsForHash().put(RedisKeys.connectMeta(roomId), "connectionId", connectionId);
        redis.opsForHash().put(RedisKeys.connectMeta(roomId), "bondA", bondA);
        redis.opsForHash().put(RedisKeys.connectMeta(roomId), "bondB", bondB);
        metrics.connectEvent("connect_mutual");
        Map<String, Object> payload = Map.of(
                "roomId", roomId,
                "connectionId", connectionId
        );
        realtime.toGuest(guest.guestId(), RealtimeEvent.of("connect.mutual", payload));
        if (otherGuestId != null) {
            realtime.toGuest(otherGuestId, RealtimeEvent.of("connect.mutual", payload));
        }
    }

    private ConnectStatus statusFor(GuestSession guest, String roomId, Map<Object, Object> meta) {
        if (meta == null || meta.isEmpty()) {
            return new ConnectStatus("IDLE", 0, null);
        }
        String connectionId = blankToNull(meta.get("connectionId"));
        if (connectionId != null) {
            return new ConnectStatus("MUTUAL", 0, connectionId);
        }
        Instant expiresAt = Instant.parse(String.valueOf(meta.get("expiresAt")));
        long seconds = Math.max(0, Duration.between(clock.instant(), expiresAt).getSeconds());
        Object selfOffer = redis.opsForHash().get(RedisKeys.connectOffer(roomId), guest.guestId());
        if ("WITHDRAWN".equals(String.valueOf(selfOffer))) {
            return new ConnectStatus("WITHDRAWN", seconds, null);
        }
        if (seconds <= 0) {
            if ("INTERESTED".equals(String.valueOf(selfOffer))) {
                metrics.connectEvent("connect_expired");
            }
            return new ConnectStatus("EXPIRED", 0, null);
        }
        if ("INTERESTED".equals(String.valueOf(selfOffer))) {
            return new ConnectStatus("WAITING", seconds, null);
        }
        return new ConnectStatus("IDLE", seconds, null);
    }

    private static boolean isParticipant(Map<Object, Object> meta, String guestId) {
        return guestId.equals(String.valueOf(meta.get("guestA"))) || guestId.equals(String.valueOf(meta.get("guestB")));
    }

    private static String otherGuestId(Map<Object, Object> meta, String guestId) {
        if (guestId.equals(String.valueOf(meta.get("guestA")))) {
            return String.valueOf(meta.get("guestB"));
        }
        if (guestId.equals(String.valueOf(meta.get("guestB")))) {
            return String.valueOf(meta.get("guestA"));
        }
        return null;
    }

    private static String blankToNull(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? null : text;
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    public record ConnectStatus(String state, long secondsRemaining, String connectionId) {
    }
}
