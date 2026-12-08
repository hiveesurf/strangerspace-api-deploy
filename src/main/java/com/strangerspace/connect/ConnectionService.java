package com.strangerspace.connect;

import com.strangerspace.common.ApiException;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ConnectionService {

    public static final Duration RECONNECT_INVITE_TTL = Duration.ofMinutes(10);

    private final JdbcTemplate jdbc;
    private final BondIdentityService bonds;
    private final GuestSessionService guests;
    private final RoomService rooms;
    private final BlockService blocks;
    private final RealtimePublisher realtime;
    private final AppMetrics metrics;
    private final Clock clock;

    public ConnectionService(
            JdbcTemplate jdbc,
            BondIdentityService bonds,
            GuestSessionService guests,
            RoomService rooms,
            BlockService blocks,
            RealtimePublisher realtime,
            AppMetrics metrics,
            Clock clock
    ) {
        this.jdbc = jdbc;
        this.bonds = bonds;
        this.guests = guests;
        this.rooms = rooms;
        this.blocks = blocks;
        this.realtime = realtime;
        this.metrics = metrics;
        this.clock = clock;
    }

    public List<ConnectionView> list(GuestSession guest) {
        String bondId = bonds.requireLoggedInBond(guest);
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                select id, bond_low, bond_high, label_low, label_high, created_at
                from connections
                where removed_at is null and (bond_low = ? or bond_high = ?)
                order by created_at desc
                """,
                bondId,
                bondId
        );
        Map<String, List<BridgeSummary>> bridgesByConnection = openBridgesFor(
                rows.stream().map(row -> String.valueOf(row.get("id"))).toList(),
                bondId
        );
        List<ConnectionView> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            ConnectionView view = toView(row, bondId);
            result.add(new ConnectionView(
                    view.id(),
                    view.peerLabel(),
                    view.createdAt(),
                    bridgesByConnection.getOrDefault(view.id(), List.of())
            ));
        }
        return result;
    }

    private Map<String, List<BridgeSummary>> openBridgesFor(List<String> connectionIds, String selfBond) {
        Map<String, List<BridgeSummary>> result = new java.util.LinkedHashMap<>();
        if (connectionIds.isEmpty()) {
            return result;
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(connectionIds.size(), "?"));
        List<Object> args = new ArrayList<>(connectionIds);
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                select id, connection_id, status, call_room_id, expires_at, requested_by
                from bridge_rooms
                where connection_id in (%s)
                  and status in ('PENDING_ACCEPT', 'OPEN')
                order by created_at desc
                """.formatted(placeholders),
                args.toArray()
        );
        for (Map<String, Object> row : rows) {
            String connectionId = String.valueOf(row.get("connection_id"));
            Object callRoom = row.get("call_room_id");
            BridgeSummary bridge = new BridgeSummary(
                    String.valueOf(row.get("id")),
                    String.valueOf(row.get("status")),
                    callRoom == null ? null : String.valueOf(callRoom),
                    ((java.sql.Timestamp) row.get("expires_at")).toInstant(),
                    selfBond.equals(String.valueOf(row.get("requested_by")))
            );
            result.computeIfAbsent(connectionId, key -> new ArrayList<>()).add(bridge);
        }
        return result;
    }

    @Transactional
    public void remove(GuestSession guest, String connectionId) {
        String bondId = bonds.requireLoggedInBond(guest);
        ConnectionRow row = requireActive(connectionId, bondId);
        jdbc.update(
                "update connections set removed_at = ?, removed_by = ? where id = ? and removed_at is null",
                java.sql.Timestamp.from(clock.instant()),
                bondId,
                row.id()
        );
        expirePendingInvites(row.id());
        metrics.connectEvent("connection_removed");
    }

    @Transactional
    public void block(GuestSession guest, String connectionId) {
        String bondId = bonds.requireLoggedInBond(guest);
        ConnectionRow row = requireActive(connectionId, bondId);
        String otherBond = otherBond(row, bondId);
        jdbc.update(
                "update connections set removed_at = ?, removed_by = ? where id = ? and removed_at is null",
                java.sql.Timestamp.from(clock.instant()),
                bondId,
                row.id()
        );
        expirePendingInvites(row.id());
        String otherGuestId = bonds.activeGuestIdForBond(otherBond);
        if (otherGuestId != null) {
            guests.lookup(otherGuestId).ifPresent(other -> {
                blocks.block(guest.subjectRef(), other.subjectRef());
                metrics.block();
            });
        }
        metrics.connectEvent("connection_blocked");
    }

    @Transactional
    public InviteView createInvite(GuestSession guest, String connectionId) {
        String bondId = bonds.requireLoggedInBond(guest);
        ConnectionRow row = requireActive(connectionId, bondId);
        String toBond = otherBond(row, bondId);
        expireStaleInvites();
        Integer pending = jdbc.queryForObject(
                """
                select count(*) from reconnect_invites
                where connection_id = ? and from_bond = ? and status = 'PENDING' and expires_at > ?
                """,
                Integer.class,
                row.id(),
                bondId,
                java.sql.Timestamp.from(clock.instant())
        );
        if (pending != null && pending > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "INVITE_PENDING", "You already have a pending reconnect invite.");
        }
        String inviteId = Ids.inviteId();
        Instant now = clock.instant();
        Instant expires = now.plus(RECONNECT_INVITE_TTL);
        jdbc.update(
                """
                insert into reconnect_invites
                (id, connection_id, from_bond, to_bond, status, created_at, expires_at)
                values (?, ?, ?, ?, 'PENDING', ?, ?)
                """,
                inviteId,
                row.id(),
                bondId,
                toBond,
                java.sql.Timestamp.from(now),
                java.sql.Timestamp.from(expires)
        );
        metrics.connectEvent("reconnect_invite_sent");
        String peerGuest = bonds.activeGuestIdForBond(toBond);
        if (peerGuest != null) {
            realtime.toGuest(peerGuest, RealtimeEvent.of("connect.invite", Map.of(
                    "inviteId", inviteId,
                    "connectionId", row.id(),
                    "fromLabel", labelFor(row, bondId),
                    "expiresAt", expires.toString()
            )));
        }
        return new InviteView(inviteId, row.id(), "PENDING", labelFor(row, toBond), expires);
    }

    @Transactional
    public Map<String, Object> acceptInvite(GuestSession guest, String inviteId) {
        String bondId = bonds.requireLoggedInBond(guest);
        InviteRow invite = requireInvite(inviteId);
        if (!bondId.equals(invite.toBond())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "That invite is not for you.");
        }
        ensurePending(invite);
        ConnectionRow connection = requireActive(invite.connectionId(), bondId);
        String fromGuestId = bonds.activeGuestIdForBond(invite.fromBond());
        String toGuestId = bonds.activeGuestIdForBond(invite.toBond());
        if (fromGuestId == null || toGuestId == null) {
            throw new ApiException(HttpStatus.CONFLICT, "PEER_OFFLINE", "Both people need to be on LateTalk to reconnect.");
        }
        GuestSession from = guests.lookup(fromGuestId)
                .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "PEER_OFFLINE", "Both people need to be on LateTalk to reconnect."));
        GuestSession to = guests.lookup(toGuestId)
                .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "PEER_OFFLINE", "Both people need to be on LateTalk to reconnect."));
        if (blocks.blocked(from.subjectRef(), to.subjectRef())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "BLOCKED", "That connection is no longer available.");
        }
        List<QueuedGuest> members = List.of(
                new QueuedGuest(from.guestId(), from.subjectRef(), from.displayName(), MatchMode.ONE_TO_ONE, "", "", clock.instant()),
                new QueuedGuest(to.guestId(), to.subjectRef(), to.displayName(), MatchMode.ONE_TO_ONE, "", "", clock.instant())
        );
        String roomId = rooms.createPaired(MatchMode.ONE_TO_ONE, members, "RECONNECT");
        jdbc.update(
                """
                update reconnect_invites
                set status = 'ACCEPTED', room_id = ?, resolved_at = ?
                where id = ? and status = 'PENDING'
                """,
                roomId,
                java.sql.Timestamp.from(clock.instant()),
                invite.id()
        );
        metrics.connectEvent("reconnect_accepted");
        Map<String, Object> payload = Map.of(
                "inviteId", invite.id(),
                "connectionId", connection.id(),
                "roomId", roomId,
                "kind", "RECONNECT"
        );
        realtime.toGuest(from.guestId(), RealtimeEvent.of("connect.reconnect", payload));
        realtime.toGuest(to.guestId(), RealtimeEvent.of("connect.reconnect", payload));
        return payload;
    }

    @Transactional
    public void declineInvite(GuestSession guest, String inviteId) {
        String bondId = bonds.requireLoggedInBond(guest);
        InviteRow invite = requireInvite(inviteId);
        if (!bondId.equals(invite.toBond())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "That invite is not for you.");
        }
        ensurePending(invite);
        jdbc.update(
                "update reconnect_invites set status = 'DECLINED', resolved_at = ? where id = ? and status = 'PENDING'",
                java.sql.Timestamp.from(clock.instant()),
                invite.id()
        );
        metrics.connectEvent("reconnect_declined");
        String fromGuest = bonds.activeGuestIdForBond(invite.fromBond());
        if (fromGuest != null) {
            realtime.toGuest(fromGuest, RealtimeEvent.of("connect.invite_declined", Map.of("inviteId", invite.id())));
        }
    }

    @Transactional
    public void cancelInvite(GuestSession guest, String inviteId) {
        String bondId = bonds.requireLoggedInBond(guest);
        InviteRow invite = requireInvite(inviteId);
        if (!bondId.equals(invite.fromBond())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only the sender can cancel that invite.");
        }
        ensurePending(invite);
        jdbc.update(
                "update reconnect_invites set status = 'CANCELLED', resolved_at = ? where id = ? and status = 'PENDING'",
                java.sql.Timestamp.from(clock.instant()),
                invite.id()
        );
    }

    public List<InviteView> incoming(GuestSession guest) {
        String bondId = bonds.requireLoggedInBond(guest);
        expireStaleInvites();
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                select i.id, i.connection_id, i.from_bond, i.to_bond, i.status, i.expires_at,
                       c.bond_low, c.bond_high, c.label_low, c.label_high
                from reconnect_invites i
                join connections c on c.id = i.connection_id
                where i.to_bond = ? and i.status = 'PENDING' and i.expires_at > ? and c.removed_at is null
                order by i.created_at desc
                """,
                bondId,
                java.sql.Timestamp.from(clock.instant())
        );
        List<InviteView> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            ConnectionRow connection = new ConnectionRow(
                    String.valueOf(row.get("connection_id")),
                    String.valueOf(row.get("bond_low")),
                    String.valueOf(row.get("bond_high")),
                    String.valueOf(row.get("label_low")),
                    String.valueOf(row.get("label_high"))
            );
            result.add(new InviteView(
                    String.valueOf(row.get("id")),
                    connection.id(),
                    "PENDING",
                    labelFor(connection, String.valueOf(row.get("from_bond"))),
                    ((java.sql.Timestamp) row.get("expires_at")).toInstant()
            ));
        }
        return result;
    }

    ConnectionRow requireActive(String connectionId, String bondId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                select id, bond_low, bond_high, label_low, label_high
                from connections
                where id = ? and removed_at is null
                """,
                connectionId
        );
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CONNECTION_NOT_FOUND", "That connection is gone.");
        }
        ConnectionRow row = new ConnectionRow(
                String.valueOf(rows.getFirst().get("id")),
                String.valueOf(rows.getFirst().get("bond_low")),
                String.valueOf(rows.getFirst().get("bond_high")),
                String.valueOf(rows.getFirst().get("label_low")),
                String.valueOf(rows.getFirst().get("label_high"))
        );
        if (!bondId.equals(row.bondLow()) && !bondId.equals(row.bondHigh())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "That connection is not yours.");
        }
        return row;
    }

    private InviteRow requireInvite(String inviteId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                select id, connection_id, from_bond, to_bond, status, expires_at
                from reconnect_invites where id = ?
                """,
                inviteId
        );
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "INVITE_NOT_FOUND", "That invite is gone.");
        }
        Map<String, Object> row = rows.getFirst();
        return new InviteRow(
                String.valueOf(row.get("id")),
                String.valueOf(row.get("connection_id")),
                String.valueOf(row.get("from_bond")),
                String.valueOf(row.get("to_bond")),
                String.valueOf(row.get("status")),
                ((java.sql.Timestamp) row.get("expires_at")).toInstant()
        );
    }

    private void ensurePending(InviteRow invite) {
        expireStaleInvites();
        if (!"PENDING".equals(invite.status()) || !clock.instant().isBefore(invite.expiresAt())) {
            throw new ApiException(HttpStatus.CONFLICT, "INVITE_CLOSED", "That invite is no longer open.");
        }
    }

    private void expirePendingInvites(String connectionId) {
        jdbc.update(
                """
                update reconnect_invites
                set status = 'CANCELLED', resolved_at = ?
                where connection_id = ? and status = 'PENDING'
                """,
                java.sql.Timestamp.from(clock.instant()),
                connectionId
        );
    }

    private void expireStaleInvites() {
        jdbc.update(
                """
                update reconnect_invites
                set status = 'EXPIRED', resolved_at = ?
                where status = 'PENDING' and expires_at <= ?
                """,
                java.sql.Timestamp.from(clock.instant()),
                java.sql.Timestamp.from(clock.instant())
        );
    }

    private static String otherBond(ConnectionRow row, String bondId) {
        return bondId.equals(row.bondLow()) ? row.bondHigh() : row.bondLow();
    }

    private static String labelFor(ConnectionRow row, String bondId) {
        return bondId.equals(row.bondLow()) ? row.labelLow() : row.labelHigh();
    }

    private static ConnectionView toView(Map<String, Object> row, String selfBond) {
        ConnectionRow connection = new ConnectionRow(
                String.valueOf(row.get("id")),
                String.valueOf(row.get("bond_low")),
                String.valueOf(row.get("bond_high")),
                String.valueOf(row.get("label_low")),
                String.valueOf(row.get("label_high"))
        );
        Instant created = ((java.sql.Timestamp) row.get("created_at")).toInstant();
        return new ConnectionView(
                connection.id(),
                labelFor(connection, otherBond(connection, selfBond)),
                created,
                List.of()
        );
    }

    public record ConnectionView(String id, String peerLabel, Instant createdAt, List<BridgeSummary> bridges) {
    }

    public record BridgeSummary(String id, String status, String roomId, Instant expiresAt, boolean youRequested) {
    }

    public record InviteView(String id, String connectionId, String status, String peerLabel, Instant expiresAt) {
    }

    record ConnectionRow(String id, String bondLow, String bondHigh, String labelLow, String labelHigh) {
    }

    private record InviteRow(String id, String connectionId, String fromBond, String toBond, String status, Instant expiresAt) {
    }
}
