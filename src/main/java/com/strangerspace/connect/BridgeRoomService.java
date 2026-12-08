package com.strangerspace.connect;

import com.strangerspace.common.ApiException;
import com.strangerspace.common.Hashes;
import com.strangerspace.common.Ids;
import com.strangerspace.guest.GuestSession;
import com.strangerspace.guest.GuestSessionService;
import com.strangerspace.matchmaking.MatchMode;
import com.strangerspace.matchmaking.QueuedGuest;
import com.strangerspace.moderation.BlockService;
import com.strangerspace.observability.AppMetrics;
import com.strangerspace.realtime.RealtimeEvent;
import com.strangerspace.realtime.RealtimePublisher;
import com.strangerspace.rooms.RoomService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BridgeRoomService {

    public static final Duration PENDING_TTL = Duration.ofMinutes(10);
    public static final Duration FRIEND_INVITE_TTL = Duration.ofMinutes(30);

    private final JdbcTemplate jdbc;
    private final BondIdentityService bonds;
    private final ConnectionService connections;
    private final GuestSessionService guests;
    private final RoomService rooms;
    private final BlockService blocks;
    private final RealtimePublisher realtime;
    private final AppMetrics metrics;
    private final Clock clock;

    public BridgeRoomService(
            JdbcTemplate jdbc,
            BondIdentityService bonds,
            ConnectionService connections,
            GuestSessionService guests,
            RoomService rooms,
            BlockService blocks,
            RealtimePublisher realtime,
            AppMetrics metrics,
            Clock clock
    ) {
        this.jdbc = jdbc;
        this.bonds = bonds;
        this.connections = connections;
        this.guests = guests;
        this.rooms = rooms;
        this.blocks = blocks;
        this.realtime = realtime;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Transactional
    public BridgeView request(GuestSession guest, String connectionId) {
        String bondId = bonds.requireLoggedInBond(guest);
        ConnectionService.ConnectionRow connection = connections.requireActive(connectionId, bondId);
        expireStale();
        Integer open = jdbc.queryForObject(
                """
                select count(*) from bridge_rooms
                where connection_id = ? and status in ('PENDING_ACCEPT', 'OPEN')
                """,
                Integer.class,
                connection.id()
        );
        if (open != null && open > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "BRIDGE_PENDING", "A Bridge Room is already open for this connection.");
        }
        String bridgeId = Ids.bridgeId();
        Instant now = clock.instant();
        Instant expires = now.plus(PENDING_TTL);
        jdbc.update(
                """
                insert into bridge_rooms
                (id, connection_id, status, requested_by, created_at, expires_at)
                values (?, ?, 'PENDING_ACCEPT', ?, ?, ?)
                """,
                bridgeId,
                connection.id(),
                bondId,
                java.sql.Timestamp.from(now),
                java.sql.Timestamp.from(expires)
        );
        metrics.connectEvent("bridge_requested");
        String peerBond = bondId.equals(connection.bondLow()) ? connection.bondHigh() : connection.bondLow();
        String peerGuest = bonds.activeGuestIdForBond(peerBond);
        if (peerGuest != null) {
            realtime.toGuest(peerGuest, RealtimeEvent.of("bridge.invite", Map.of(
                    "bridgeId", bridgeId,
                    "connectionId", connection.id(),
                    "expiresAt", expires.toString()
            )));
        }
        return new BridgeView(bridgeId, connection.id(), "PENDING_ACCEPT", null, expires, true);
    }

    @Transactional
    public BridgeView accept(GuestSession guest, String bridgeId) {
        String bondId = bonds.requireLoggedInBond(guest);
        BridgeRow bridge = requireBridge(bridgeId);
        ConnectionService.ConnectionRow connection = connections.requireActive(bridge.connectionId(), bondId);
        if (bondId.equals(bridge.requestedBy())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Wait for your connection to accept.");
        }
        if (!bondId.equals(connection.bondLow()) && !bondId.equals(connection.bondHigh())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "That Bridge Room is not yours.");
        }
        ensurePendingAccept(bridge);
        String requesterGuestId = bonds.activeGuestIdForBond(bridge.requestedBy());
        String accepterGuestId = bonds.activeGuestIdForBond(bondId);
        if (requesterGuestId == null || accepterGuestId == null) {
            throw new ApiException(HttpStatus.CONFLICT, "PEER_OFFLINE", "Both people need to be on LateTalk to open a Bridge Room.");
        }
        GuestSession requester = guests.lookup(requesterGuestId)
                .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "PEER_OFFLINE", "Both people need to be on LateTalk to open a Bridge Room."));
        GuestSession accepter = guests.lookup(accepterGuestId)
                .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "PEER_OFFLINE", "Both people need to be on LateTalk to open a Bridge Room."));
        if (blocks.blocked(requester.subjectRef(), accepter.subjectRef())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "BLOCKED", "That connection is no longer available.");
        }
        List<QueuedGuest> members = List.of(
                new QueuedGuest(requester.guestId(), requester.subjectRef(), requester.displayName(), MatchMode.GROUP_4, "", "", clock.instant()),
                new QueuedGuest(accepter.guestId(), accepter.subjectRef(), accepter.displayName(), MatchMode.GROUP_4, "", "", clock.instant())
        );
        String roomId = rooms.createPaired(MatchMode.GROUP_4, members, "BRIDGE");
        jdbc.update(
                """
                update bridge_rooms
                set status = 'OPEN', call_room_id = ?, expires_at = ?
                where id = ? and status = 'PENDING_ACCEPT'
                """,
                roomId,
                java.sql.Timestamp.from(clock.instant().plus(Duration.ofHours(2))),
                bridge.id()
        );
        metrics.connectEvent("bridge_accepted");
        metrics.connectEvent("bridge_created");
        Map<String, Object> payload = Map.of(
                "bridgeId", bridge.id(),
                "connectionId", connection.id(),
                "roomId", roomId,
                "kind", "BRIDGE"
        );
        realtime.toGuest(requester.guestId(), RealtimeEvent.of("bridge.opened", payload));
        realtime.toGuest(accepter.guestId(), RealtimeEvent.of("bridge.opened", payload));
        return new BridgeView(bridge.id(), connection.id(), "OPEN", roomId, clock.instant().plus(Duration.ofHours(2)), false);
    }

    @Transactional
    public void decline(GuestSession guest, String bridgeId) {
        String bondId = bonds.requireLoggedInBond(guest);
        BridgeRow bridge = requireBridge(bridgeId);
        connections.requireActive(bridge.connectionId(), bondId);
        if (bondId.equals(bridge.requestedBy())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Cancel the invite instead of declining it.");
        }
        ensurePendingAccept(bridge);
        jdbc.update(
                "update bridge_rooms set status = 'DECLINED', closed_at = ? where id = ? and status = 'PENDING_ACCEPT'",
                java.sql.Timestamp.from(clock.instant()),
                bridge.id()
        );
        metrics.connectEvent("bridge_declined");
        String requester = bonds.activeGuestIdForBond(bridge.requestedBy());
        if (requester != null) {
            realtime.toGuest(requester, RealtimeEvent.of("bridge.declined", Map.of("bridgeId", bridge.id())));
        }
    }

    @Transactional
    public void cancel(GuestSession guest, String bridgeId) {
        String bondId = bonds.requireLoggedInBond(guest);
        BridgeRow bridge = requireBridge(bridgeId);
        if (!bondId.equals(bridge.requestedBy())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only the requester can cancel that Bridge Room.");
        }
        ensurePendingAccept(bridge);
        jdbc.update(
                "update bridge_rooms set status = 'CANCELLED', closed_at = ? where id = ? and status = 'PENDING_ACCEPT'",
                java.sql.Timestamp.from(clock.instant()),
                bridge.id()
        );
        metrics.connectEvent("bridge_cancelled");
    }

    @Transactional
    public FriendInviteView createFriendInvite(GuestSession guest, String bridgeId) {
        String bondId = bonds.requireLoggedInBond(guest);
        BridgeRow bridge = requireBridge(bridgeId);
        connections.requireActive(bridge.connectionId(), bondId);
        if (!"OPEN".equals(bridge.status()) || bridge.callRoomId() == null || bridge.callRoomId().isBlank()) {
            throw new ApiException(HttpStatus.CONFLICT, "BRIDGE_NOT_OPEN", "Open the Bridge Room before inviting a friend.");
        }
        expireStaleFriendInvites();
        jdbc.update(
                """
                update bridge_friend_invites
                set status = 'REVOKED', resolved_at = ?
                where bridge_id = ? and from_bond = ? and status = 'OPEN'
                """,
                java.sql.Timestamp.from(clock.instant()),
                bridge.id(),
                bondId
        );
        String inviteId = Ids.inviteId();
        String token = Ids.secret();
        Instant now = clock.instant();
        Instant expires = now.plus(FRIEND_INVITE_TTL);
        jdbc.update(
                """
                insert into bridge_friend_invites
                (id, bridge_id, from_bond, token_hash, status, created_at, expires_at)
                values (?, ?, ?, ?, 'OPEN', ?, ?)
                """,
                inviteId,
                bridge.id(),
                bondId,
                Hashes.sha256(token),
                java.sql.Timestamp.from(now),
                java.sql.Timestamp.from(expires)
        );
        metrics.connectEvent("bridge_friend_invite");
        return new FriendInviteView(inviteId, bridge.id(), token, expires);
    }

    @Transactional
    public Map<String, Object> join(GuestSession guest, String token) {
        if (token == null || token.length() < 20 || token.length() > 200) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "That invite link is not valid.");
        }
        String bondId = bonds.requireBond(guest);
        expireStaleFriendInvites();
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                select i.id, i.bridge_id, i.from_bond, i.status, i.expires_at,
                       b.status as bridge_status, b.call_room_id, b.connection_id
                from bridge_friend_invites i
                join bridge_rooms b on b.id = i.bridge_id
                where i.token_hash = ?
                """,
                Hashes.sha256(token)
        );
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "INVITE_NOT_FOUND", "That invite link is not valid.");
        }
        Map<String, Object> row = rows.getFirst();
        if (!"OPEN".equals(String.valueOf(row.get("status")))
                || !clock.instant().isBefore(((java.sql.Timestamp) row.get("expires_at")).toInstant())) {
            throw new ApiException(HttpStatus.CONFLICT, "INVITE_CLOSED", "That invite link is no longer open.");
        }
        if (!"OPEN".equals(String.valueOf(row.get("bridge_status")))) {
            throw new ApiException(HttpStatus.CONFLICT, "BRIDGE_CLOSED", "That Bridge Room has ended.");
        }
        String callRoomId = String.valueOf(row.get("call_room_id"));
        String fromBond = String.valueOf(row.get("from_bond"));
        if (bondId.equals(fromBond)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Share this invite with a friend instead.");
        }
        String hostGuestId = bonds.activeGuestIdForBond(fromBond);
        if (hostGuestId != null) {
            guests.lookup(hostGuestId).ifPresent(host -> {
                if (blocks.blocked(guest.subjectRef(), host.subjectRef())) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "BLOCKED", "You cannot join that room.");
                }
            });
        }
        rooms.admit(guest, callRoomId);
        jdbc.update(
                """
                update bridge_friend_invites
                set status = 'USED', used_by_bond = ?, resolved_at = ?
                where id = ? and status = 'OPEN'
                """,
                bondId,
                java.sql.Timestamp.from(clock.instant()),
                String.valueOf(row.get("id"))
        );
        metrics.connectEvent("bridge_friend_joined");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("bridgeId", String.valueOf(row.get("bridge_id")));
        payload.put("roomId", callRoomId);
        payload.put("connectionId", String.valueOf(row.get("connection_id")));
        payload.put("kind", "BRIDGE");
        return payload;
    }

    public BridgeView get(GuestSession guest, String bridgeId) {
        String bondId = bonds.requireLoggedInBond(guest);
        BridgeRow bridge = requireBridge(bridgeId);
        connections.requireActive(bridge.connectionId(), bondId);
        return new BridgeView(
                bridge.id(),
                bridge.connectionId(),
                bridge.status(),
                bridge.callRoomId(),
                bridge.expiresAt(),
                bondId.equals(bridge.requestedBy())
        );
    }

    @Transactional
    public void leave(GuestSession guest, String bridgeId) {
        bonds.requireBond(guest);
        BridgeRow bridge = requireBridge(bridgeId);
        if (bridge.callRoomId() != null && !bridge.callRoomId().isBlank() && rooms.isMember(bridge.callRoomId(), guest.guestId())) {
            rooms.leave(guest, bridge.callRoomId());
        }
        if (bridge.callRoomId() != null && "OPEN".equals(bridge.status())) {
            String status = rooms.roomStatus(bridge.callRoomId());
            if (!"OPEN".equals(status)) {
                markClosed(bridge.id());
            }
        }
    }

    @Transactional
    public void close(GuestSession guest, String bridgeId) {
        String bondId = bonds.requireLoggedInBond(guest);
        BridgeRow bridge = requireBridge(bridgeId);
        connections.requireActive(bridge.connectionId(), bondId);
        if (!"OPEN".equals(bridge.status()) && !"PENDING_ACCEPT".equals(bridge.status())) {
            return;
        }
        if (bridge.callRoomId() != null && !bridge.callRoomId().isBlank() && "OPEN".equals(rooms.roomStatus(bridge.callRoomId()))) {
            rooms.close(bridge.callRoomId(), "bridge_closed");
        }
        markClosed(bridge.id());
        metrics.connectEvent("bridge_closed");
    }

    private void markClosed(String bridgeId) {
        jdbc.update(
                "update bridge_rooms set status = 'CLOSED', closed_at = ? where id = ? and status in ('OPEN', 'PENDING_ACCEPT')",
                java.sql.Timestamp.from(clock.instant()),
                bridgeId
        );
        jdbc.update(
                """
                update bridge_friend_invites
                set status = 'REVOKED', resolved_at = ?
                where bridge_id = ? and status = 'OPEN'
                """,
                java.sql.Timestamp.from(clock.instant()),
                bridgeId
        );
    }

    private BridgeRow requireBridge(String bridgeId) {
        expireStale();
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                select id, connection_id, status, requested_by, call_room_id, expires_at
                from bridge_rooms where id = ?
                """,
                bridgeId
        );
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "BRIDGE_NOT_FOUND", "That Bridge Room is gone.");
        }
        Map<String, Object> row = rows.getFirst();
        Object callRoom = row.get("call_room_id");
        return new BridgeRow(
                String.valueOf(row.get("id")),
                String.valueOf(row.get("connection_id")),
                String.valueOf(row.get("status")),
                String.valueOf(row.get("requested_by")),
                callRoom == null ? null : String.valueOf(callRoom),
                ((java.sql.Timestamp) row.get("expires_at")).toInstant()
        );
    }

    private void ensurePendingAccept(BridgeRow bridge) {
        if (!"PENDING_ACCEPT".equals(bridge.status()) || !clock.instant().isBefore(bridge.expiresAt())) {
            throw new ApiException(HttpStatus.CONFLICT, "BRIDGE_CLOSED", "That Bridge Room invite is no longer open.");
        }
    }

    private void expireStale() {
        Instant now = clock.instant();
        jdbc.update(
                """
                update bridge_rooms
                set status = 'EXPIRED', closed_at = ?
                where status = 'PENDING_ACCEPT' and expires_at <= ?
                """,
                java.sql.Timestamp.from(now),
                java.sql.Timestamp.from(now)
        );
    }

    private void expireStaleFriendInvites() {
        Instant now = clock.instant();
        jdbc.update(
                """
                update bridge_friend_invites
                set status = 'EXPIRED', resolved_at = ?
                where status = 'OPEN' and expires_at <= ?
                """,
                java.sql.Timestamp.from(now),
                java.sql.Timestamp.from(now)
        );
    }

    public record BridgeView(
            String id,
            String connectionId,
            String status,
            String roomId,
            Instant expiresAt,
            boolean youRequested
    ) {
    }

    public record FriendInviteView(String id, String bridgeId, String token, Instant expiresAt) {
    }

    private record BridgeRow(
            String id,
            String connectionId,
            String status,
            String requestedBy,
            String callRoomId,
            Instant expiresAt
    ) {
    }
}
