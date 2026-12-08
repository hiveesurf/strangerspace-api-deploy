package com.strangerspace.games;

import com.strangerspace.common.ApiException;
import com.strangerspace.common.RedisKeys;
import com.strangerspace.config.AppProperties;
import com.strangerspace.guest.GuestSession;
import com.strangerspace.moderation.RateLimiter;
import com.strangerspace.realtime.RealtimeEvent;
import com.strangerspace.realtime.RealtimePublisher;
import com.strangerspace.rooms.RoomService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class RoomGameService {

    private final StringRedisTemplate redis;
    private final AppProperties properties;
    private final Clock clock;
    private final RoomService rooms;
    private final RealtimePublisher realtime;
    private final RateLimiter rateLimiter;

    public RoomGameService(
            StringRedisTemplate redis,
            AppProperties properties,
            Clock clock,
            RoomService rooms,
            RealtimePublisher realtime,
            RateLimiter rateLimiter
    ) {
        this.redis = redis;
        this.properties = properties;
        this.clock = clock;
        this.rooms = rooms;
        this.realtime = realtime;
        this.rateLimiter = rateLimiter;
    }

    public List<GameCatalog.GameInfo> catalog() {
        return GameCatalog.all();
    }

    public RoomGameView current(GuestSession guest, String roomId) {
        rooms.requireMember(roomId, guest.guestId());
        return read(roomId);
    }

    public RoomGameView start(GuestSession guest, String roomId, String gameId) {
        rooms.requireMember(roomId, guest.guestId());
        rateLimiter.hit(guest.subjectRef(), "room-game-start", 6, Duration.ofMinutes(1));

        GameCatalog.GameInfo info = GameCatalog.find(gameId)
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "UNKNOWN_GAME", "That game is not available."));
        if (info.locked()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "GAME_LOCKED", "That game is not available yet.");
        }
        if (!"tictactoe".equals(info.id())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UNKNOWN_GAME", "That game is not available.");
        }

        if (read(roomId) != null) {
            throw new ApiException(HttpStatus.CONFLICT, "GAME_ACTIVE", "A game is already running in this room. Close it first.");
        }

        List<String> peers = peerGuestIds(roomId, guest.guestId());
        if (peers.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "NEED_PARTNER", "Wait until someone else is in the call.");
        }

        String oGuestId = peers.get(0);
        Instant startedAt = clock.instant();
        Map<String, String> fields = baseFields(info, guest, startedAt);
        fields.put("status", "ACTIVE");
        fields.put("board", TicTacToe.emptyBoard());
        fields.put("xGuestId", guest.guestId());
        fields.put("oGuestId", oGuestId);
        fields.put("xSubjectRef", guest.subjectRef());
        fields.put("oSubjectRef", subjectRef(roomId, oGuestId));
        fields.put("turn", "X");
        fields.put("starterGuestId", guest.guestId());
        fields.put("round", "1");
        fields.put("winner", "");
        fields.put("version", "1");
        fields.put("xName", guest.displayName());
        fields.put("oName", displayName(roomId, oGuestId));

        String key = RedisKeys.roomGame(roomId);
        redis.opsForHash().putAll(key, fields);
        redis.expire(key, properties.getRoom().getTtl());

        RoomGameView view = read(roomId);
        realtime.toTopic("/topic/room." + roomId, RealtimeEvent.of("game.started", toEventData(view)));
        return view;
    }

    public RoomGameView move(GuestSession guest, String roomId, int cell) {
        rooms.requireMember(roomId, guest.guestId());
        rateLimiter.hit(guest.subjectRef(), "room-game-move", 30, Duration.ofSeconds(10));

        Map<Object, Object> raw = requireActive(roomId);
        if (!"ACTIVE".equals(str(raw.get("status")))) {
            throw new ApiException(HttpStatus.CONFLICT, "GAME_FINISHED", "This round is over. Start a rematch or close the game.");
        }

        String mark = markFor(guest.guestId(), raw);
        if (mark == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "NOT_A_PLAYER", "You are not playing this round.");
        }
        if (!mark.equals(str(raw.get("turn")))) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_YOUR_TURN", "Wait for your turn.");
        }

        String board;
        try {
            board = TicTacToe.place(str(raw.get("board")), cell, mark.charAt(0));
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_MOVE", "That cell is not available.");
        }

        String winner = TicTacToe.outcome(board);
        String nextTurn = winner.isEmpty() ? (mark.equals("X") ? "O" : "X") : "";
        String status = winner.isEmpty() ? "ACTIVE" : "FINISHED";
        long version = Long.parseLong(str(raw.get("version"))) + 1;

        Map<String, String> update = new LinkedHashMap<>();
        update.put("board", board);
        update.put("turn", nextTurn);
        update.put("winner", winner);
        update.put("status", status);
        update.put("version", Long.toString(version));
        String key = RedisKeys.roomGame(roomId);
        redis.opsForHash().putAll(key, update);
        redis.expire(key, properties.getRoom().getTtl());

        RoomGameView view = read(roomId);
        realtime.toTopic("/topic/room." + roomId, RealtimeEvent.of("game.updated", toEventData(view)));
        return view;
    }

    public RoomGameView rematch(GuestSession guest, String roomId) {
        rooms.requireMember(roomId, guest.guestId());
        Map<Object, Object> raw = requireActive(roomId);
        if (!guest.guestId().equals(str(raw.get("xGuestId"))) && !guest.guestId().equals(str(raw.get("oGuestId")))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "NOT_A_PLAYER", "You are not playing this round.");
        }

        int round = Integer.parseInt(str(raw.get("round"))) + 1;
        String prevStarter = str(raw.get("starterGuestId"));
        String xId = str(raw.get("xGuestId"));
        String oId = str(raw.get("oGuestId"));
        String newStarter = prevStarter.equals(xId) ? oId : xId;
        String newX = newStarter;
        String newO = newStarter.equals(xId) ? oId : xId;

        Map<String, String> update = new LinkedHashMap<>();
        update.put("status", "ACTIVE");
        update.put("board", TicTacToe.emptyBoard());
        update.put("xGuestId", newX);
        update.put("oGuestId", newO);
        update.put("xSubjectRef", subjectRef(roomId, newX));
        update.put("oSubjectRef", subjectRef(roomId, newO));
        update.put("xName", displayName(roomId, newX));
        update.put("oName", displayName(roomId, newO));
        update.put("turn", "X");
        update.put("starterGuestId", newStarter);
        update.put("round", Integer.toString(round));
        update.put("winner", "");
        update.put("version", Long.toString(Long.parseLong(str(raw.get("version"))) + 1));
        String key = RedisKeys.roomGame(roomId);
        redis.opsForHash().putAll(key, update);
        redis.expire(key, properties.getRoom().getTtl());

        RoomGameView view = read(roomId);
        realtime.toTopic("/topic/room." + roomId, RealtimeEvent.of("game.updated", toEventData(view)));
        return view;
    }

    public void stop(GuestSession guest, String roomId) {
        rooms.requireMember(roomId, guest.guestId());
        clearForRoom(roomId, true);
    }

    public void clearForRoom(String roomId) {
        clearForRoom(roomId, false);
    }

    private void clearForRoom(String roomId, boolean broadcast) {
        RoomGameView existing = read(roomId);
        if (existing == null) {
            return;
        }
        redis.delete(RedisKeys.roomGame(roomId));
        if (broadcast) {
            realtime.toTopic("/topic/room." + roomId, RealtimeEvent.of("game.ended", Map.of(
                    "roomId", roomId,
                    "gameId", existing.gameId()
            )));
        }
    }

    private Map<Object, Object> requireActive(String roomId) {
        Map<Object, Object> fields = redis.opsForHash().entries(RedisKeys.roomGame(roomId));
        if (fields == null || fields.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NO_GAME", "There is no game in this room.");
        }
        return fields;
    }

    private RoomGameView read(String roomId) {
        Map<Object, Object> fields = redis.opsForHash().entries(RedisKeys.roomGame(roomId));
        if (fields == null || fields.isEmpty()) {
            return null;
        }
        return new RoomGameView(
                str(fields.get("gameId")),
                str(fields.get("name")),
                str(fields.get("provider")),
                str(fields.get("status")),
                str(fields.get("board")),
                str(fields.get("turn")),
                str(fields.get("winner")),
                str(fields.get("xGuestId")),
                str(fields.get("oGuestId")),
                str(fields.get("xSubjectRef")),
                str(fields.get("oSubjectRef")),
                str(fields.get("xName")),
                str(fields.get("oName")),
                str(fields.get("starterGuestId")),
                Integer.parseInt(emptyDefault(str(fields.get("round")), "1")),
                Long.parseLong(emptyDefault(str(fields.get("version")), "1")),
                str(fields.get("startedByName")),
                str(fields.get("startedAt"))
        );
    }

    private List<String> peerGuestIds(String roomId, String selfId) {
        Set<String> members = redis.opsForSet().members(RedisKeys.roomMembers(roomId));
        List<String> peers = new ArrayList<>();
        if (members != null) {
            for (String id : members) {
                if (!selfId.equals(id)) {
                    peers.add(id);
                }
            }
        }
        return peers;
    }

    private String displayName(String roomId, String guestId) {
        Object name = redis.opsForHash().get(RedisKeys.roomMember(roomId, guestId), "displayName");
        return name == null ? "Guest" : String.valueOf(name);
    }

    private String subjectRef(String roomId, String guestId) {
        Object subject = redis.opsForHash().get(RedisKeys.roomMember(roomId, guestId), "subjectRef");
        return subject == null ? "" : String.valueOf(subject);
    }

    private static String markFor(String guestId, Map<Object, Object> raw) {
        if (guestId.equals(str(raw.get("xGuestId")))) {
            return "X";
        }
        if (guestId.equals(str(raw.get("oGuestId")))) {
            return "O";
        }
        return null;
    }

    private static Map<String, String> baseFields(GameCatalog.GameInfo info, GuestSession guest, Instant startedAt) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("gameId", info.id());
        fields.put("name", info.name());
        fields.put("provider", info.provider());
        fields.put("startedBy", guest.guestId());
        fields.put("startedByName", guest.displayName());
        fields.put("startedAt", startedAt.toString());
        return fields;
    }

    private static Map<String, Object> toEventData(RoomGameView view) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("gameId", view.gameId());
        data.put("name", view.name());
        data.put("provider", view.provider());
        data.put("status", view.status());
        data.put("board", view.board());
        data.put("turn", view.turn());
        data.put("winner", view.winner());
        data.put("xGuestId", view.xGuestId());
        data.put("oGuestId", view.oGuestId());
        data.put("xSubjectRef", view.xSubjectRef());
        data.put("oSubjectRef", view.oSubjectRef());
        data.put("xName", view.xName());
        data.put("oName", view.oName());
        data.put("starterGuestId", view.starterGuestId());
        data.put("round", view.round());
        data.put("version", view.version());
        data.put("startedByName", view.startedByName());
        data.put("startedAt", view.startedAt());
        return data;
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String emptyDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    public record RoomGameView(
            String gameId,
            String name,
            String provider,
            String status,
            String board,
            String turn,
            String winner,
            String xGuestId,
            String oGuestId,
            String xSubjectRef,
            String oSubjectRef,
            String xName,
            String oName,
            String starterGuestId,
            int round,
            long version,
            String startedByName,
            String startedAt
    ) {
    }
}
