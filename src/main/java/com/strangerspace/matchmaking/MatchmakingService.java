package com.strangerspace.matchmaking;

import com.strangerspace.catalog.Catalog;
import com.strangerspace.common.ApiException;
import com.strangerspace.common.Ids;
import com.strangerspace.common.RedisKeys;
import com.strangerspace.config.AppProperties;
import com.strangerspace.guest.GuestSession;
import com.strangerspace.moderation.BlockService;
import com.strangerspace.moderation.RateLimiter;
import com.strangerspace.moderation.RestrictionService;
import com.strangerspace.observability.AppMetrics;
import com.strangerspace.realtime.RealtimeEvent;
import com.strangerspace.realtime.RealtimePublisher;
import com.strangerspace.rooms.RoomService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class MatchmakingService {

    private final StringRedisTemplate redis;
    private final AppProperties properties;
    private final Clock clock;
    private final RoomService rooms;
    private final BlockService blocks;
    private final RestrictionService restrictions;
    private final RateLimiter rateLimiter;
    private final RealtimePublisher realtime;
    private final AppMetrics metrics;
    private final MatchJourneyService journey;

    public MatchmakingService(
            StringRedisTemplate redis,
            AppProperties properties,
            Clock clock,
            RoomService rooms,
            BlockService blocks,
            RestrictionService restrictions,
            RateLimiter rateLimiter,
            RealtimePublisher realtime,
            AppMetrics metrics,
            MatchJourneyService journey
    ) {
        this.redis = redis;
        this.properties = properties;
        this.clock = clock;
        this.rooms = rooms;
        this.blocks = blocks;
        this.restrictions = restrictions;
        this.rateLimiter = rateLimiter;
        this.realtime = realtime;
        this.metrics = metrics;
        this.journey = journey;
    }

    public MatchView enqueue(
            GuestSession guest,
            String modeRaw,
            String languageRaw,
            String interestRaw,
            String networkHash,
            String attemptIdRaw
    ) {
        restrictions.assertCanParticipate(guest.subjectRef());
        MatchMode mode = MatchMode.from(modeRaw);
        if (mode == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Choose a one-on-one, three-person, or four-person conversation.");
        }
        String language = Catalog.language(languageRaw);
        String interest = Catalog.interest(interestRaw);
        if (language == null || interest == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "That language or interest is not available.");
        }
        String existingRoom = rooms.activeRoom(guest.guestId());
        if (existingRoom != null) {
            String existingAttempt = journey.attemptForGuest(guest.guestId());
            return MatchView.matched(existingRoom, mode.name(), existingAttempt);
        }

        String queueKey = RedisKeys.matchQueue(mode.name(), properties.getRegion());
        String currentQueue = redis.opsForValue().get(RedisKeys.guestQueue(guest.guestId()));
        boolean alreadyQueuedSame = currentQueue != null
                && sameRequest(guest.guestId(), currentQueue, queueKey, mode, language, interest);

        String attemptId = resolveAttemptId(guest.guestId(), attemptIdRaw, alreadyQueuedSame);
        if (alreadyQueuedSame) {
            metrics.matchRequeue();
            journey.bindGuest(guest.guestId(), attemptId);
            refreshQueueTtl(guest.guestId(), queueKey);
            realtime.toGuest(guest.guestId(), RealtimeEvent.of("match.queued", Map.of(
                    "mode", mode.name(),
                    "attemptId", attemptId
            )));
            formMatches();
            String room = rooms.activeRoom(guest.guestId());
            if (room != null) {
                metrics.matchSuccess();
                return MatchView.matched(room, mode.name(), attemptId);
            }
            return MatchView.queued(mode.name(), language, interest, attemptId);
        }

        metrics.matchRequest();
        rateLimiter.hit(guest.subjectRef(), "match", properties.getRateLimit().getMatchPerMinute(), Duration.ofMinutes(1));
        rateLimiter.hit(networkHash, "net-match", properties.getRateLimit().getNetworkMatchPerMinute(), Duration.ofMinutes(1));

        if (currentQueue != null) {
            dequeue(guest.guestId());
        }

        journey.record(attemptId, guest.guestId(), MatchJourneyService.SEARCH_STARTED, Map.of("mode", mode.name()));
        journey.bindGuest(guest.guestId(), attemptId);

        Instant now = clock.instant();
        Map<String, String> meta = new HashMap<>();
        meta.put("mode", mode.name());
        meta.put("language", language);
        meta.put("interest", interest);
        meta.put("subjectRef", guest.subjectRef());
        meta.put("displayName", guest.displayName());
        meta.put("enqueuedAt", now.toString());
        meta.put("attemptId", attemptId);
        redis.opsForHash().putAll(RedisKeys.matchMeta(guest.guestId()), meta);
        redis.expire(RedisKeys.matchMeta(guest.guestId()), properties.getMatchmaking().getQueueTtl());
        redis.opsForZSet().add(queueKey, guest.guestId(), now.toEpochMilli());
        redis.expire(queueKey, properties.getMatchmaking().getQueueTtl());
        redis.opsForSet().add(RedisKeys.matchQueued(), guest.guestId());
        redis.opsForValue().set(RedisKeys.guestQueue(guest.guestId()), queueKey, properties.getMatchmaking().getQueueTtl());

        journey.record(attemptId, guest.guestId(), MatchJourneyService.QUEUE_JOINED, Map.of(
                "mode", mode.name(),
                "language", language,
                "interest", interest
        ));
        realtime.toGuest(guest.guestId(), RealtimeEvent.of("match.queued", Map.of(
                "mode", mode.name(),
                "attemptId", attemptId
        )));
        formMatches();
        String room = rooms.activeRoom(guest.guestId());
        if (room != null) {
            metrics.matchSuccess();
            return MatchView.matched(room, mode.name(), attemptId);
        }
        return MatchView.queued(mode.name(), language, interest, attemptId);
    }

    public MatchView current(GuestSession guest) {
        String room = rooms.activeRoom(guest.guestId());
        String attemptId = journey.attemptForGuest(guest.guestId());
        if (room != null) {
            Object mode = redis.opsForHash().get(RedisKeys.roomState(room), "mode");
            return MatchView.matched(room, mode == null ? "" : String.valueOf(mode), attemptId);
        }
        if (Boolean.TRUE.equals(redis.hasKey(RedisKeys.guestQueue(guest.guestId())))) {
            Object mode = redis.opsForHash().get(RedisKeys.matchMeta(guest.guestId()), "mode");
            Object language = redis.opsForHash().get(RedisKeys.matchMeta(guest.guestId()), "language");
            Object interest = redis.opsForHash().get(RedisKeys.matchMeta(guest.guestId()), "interest");
            Object storedAttempt = redis.opsForHash().get(RedisKeys.matchMeta(guest.guestId()), "attemptId");
            if (storedAttempt != null && !String.valueOf(storedAttempt).isBlank()) {
                attemptId = String.valueOf(storedAttempt);
            }
            return MatchView.queued(
                    mode == null ? "" : String.valueOf(mode),
                    language == null ? "" : String.valueOf(language),
                    interest == null ? "" : String.valueOf(interest),
                    attemptId
            );
        }
        return MatchView.idle(attemptId);
    }

    public MatchView cancel(GuestSession guest) {
        String attemptId = journey.attemptForGuest(guest.guestId());
        if (attemptId.isBlank()) {
            Object stored = redis.opsForHash().get(RedisKeys.matchMeta(guest.guestId()), "attemptId");
            if (stored != null) {
                attemptId = String.valueOf(stored);
            }
        }
        dequeue(guest.guestId());
        String room = rooms.activeRoom(guest.guestId());
        if (room != null) {
            rooms.leave(guest, room);
        } else if (!attemptId.isBlank()) {
            journey.record(attemptId, guest.guestId(), MatchJourneyService.SEARCH_CANCELLED, Map.of());
            journey.clearGuest(guest.guestId());
        }
        realtime.toGuest(guest.guestId(), RealtimeEvent.of("match.cancelled", Map.of(
                "attemptId", attemptId == null ? "" : attemptId
        )));
        return MatchView.idle("");
    }

    /** Removes a guest from every queue, for example after an operator restricts them. */
    public void evict(String guestId) {
        dequeue(guestId);
        journey.clearGuest(guestId);
    }

    public void formMatches() {
        String lockKey = RedisKeys.matchLock(properties.getRegion());
        Boolean locked = redis.opsForValue().setIfAbsent(lockKey, "1", Duration.ofSeconds(3));
        if (!Boolean.TRUE.equals(locked)) {
            return;
        }
        try {
            for (MatchMode mode : MatchMode.values()) {
                for (int attempt = 0; attempt < 8; attempt++) {
                    if (!formOne(mode)) {
                        break;
                    }
                }
            }
        } finally {
            redis.delete(lockKey);
        }
    }

    public void sweepQueue() {
        Set<String> queued = redis.opsForSet().members(RedisKeys.matchQueued());
        if (queued == null) {
            return;
        }
        Instant now = clock.instant();
        Duration searchTimeout = properties.getMatchmaking().getSearchTimeout();
        for (String guestId : queued) {
            if (!Boolean.TRUE.equals(redis.hasKey(RedisKeys.guestPresence(guestId)))) {
                String attemptId = attemptFromMeta(guestId);
                dequeue(guestId);
                if (!attemptId.isBlank()) {
                    journey.record(attemptId, guestId, MatchJourneyService.SEARCH_CANCELLED, Map.of("reason", "presence_lost"));
                }
                journey.clearGuest(guestId);
                continue;
            }
            QueuedGuest guest = readQueued(guestId);
            if (guest == null) {
                dequeue(guestId);
                continue;
            }
            if (Duration.between(guest.enqueuedAt(), now).compareTo(searchTimeout) >= 0) {
                String attemptId = guest.attemptId() == null || guest.attemptId().isBlank()
                        ? journey.attemptForGuest(guestId)
                        : guest.attemptId();
                dequeue(guestId);
                if (!attemptId.isBlank()) {
                    journey.record(attemptId, guestId, MatchJourneyService.MATCH_TIMEOUT, Map.of());
                }
                journey.clearGuest(guestId);
                realtime.toGuest(guestId, RealtimeEvent.of("match.timeout", Map.of(
                        "attemptId", attemptId == null ? "" : attemptId,
                        "message", "No one was available. Try again when you are ready."
                )));
            }
        }
        formMatches();
    }

    public void recordConnectionEstablished(GuestSession guest, String roomId, String attemptIdRaw) {
        String attemptId = resolveClientAttempt(guest.guestId(), attemptIdRaw);
        if (attemptId.isBlank()) {
            return;
        }
        if (roomId != null && !roomId.isBlank() && rooms.activeRoom(guest.guestId()) != null
                && !roomId.equals(rooms.activeRoom(guest.guestId()))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "That room is not your active call.");
        }
        journey.record(attemptId, guest.guestId(), MatchJourneyService.CONNECTION_ESTABLISHED, Map.of(
                "roomId", roomId == null ? "" : roomId
        ));
        journey.bindGuest(guest.guestId(), attemptId);
    }

    public void recordMediaFailed(GuestSession guest, String roomId, String attemptIdRaw, String reason) {
        String attemptId = resolveClientAttempt(guest.guestId(), attemptIdRaw);
        if (attemptId.isBlank()) {
            return;
        }
        journey.record(attemptId, guest.guestId(), MatchJourneyService.MEDIA_FAILED, Map.of(
                "roomId", roomId == null ? "" : roomId,
                "reason", reason == null ? "" : reason
        ));
    }

    public void recordUserDisconnected(String guestId, String roomId) {
        String attemptId = journey.attemptForGuest(guestId);
        if (attemptId.isBlank()) {
            return;
        }
        journey.record(attemptId, guestId, MatchJourneyService.USER_DISCONNECTED, Map.of(
                "roomId", roomId == null ? "" : roomId
        ));
    }

    public void recordPartnerDisconnected(String guestId, String roomId) {
        String attemptId = journey.attemptForGuest(guestId);
        if (attemptId.isBlank()) {
            return;
        }
        journey.record(attemptId, guestId, MatchJourneyService.PARTNER_DISCONNECTED, Map.of(
                "roomId", roomId == null ? "" : roomId
        ));
    }

    public void recordMatchFound(QueuedGuest member, String roomId) {
        String attemptId = member.attemptId();
        if (attemptId == null || attemptId.isBlank()) {
            attemptId = journey.attemptForGuest(member.guestId());
        }
        if (attemptId == null || attemptId.isBlank()) {
            return;
        }
        journey.record(attemptId, member.guestId(), MatchJourneyService.MATCH_FOUND, Map.of(
                "roomId", roomId,
                "mode", member.mode().name()
        ));
        journey.bindGuest(member.guestId(), attemptId);
        // Keep attempt binding through the call (longer than queue TTL).
        redis.opsForValue().set(RedisKeys.guestAttempt(member.guestId()), attemptId, properties.getRoom().getTtl());
    }

    private String resolveClientAttempt(String guestId, String attemptIdRaw) {
        if (attemptIdRaw != null && !attemptIdRaw.isBlank()) {
            return attemptIdRaw.trim();
        }
        return journey.attemptForGuest(guestId);
    }

    private String resolveAttemptId(String guestId, String attemptIdRaw, boolean reuseExisting) {
        if (reuseExisting) {
            String bound = journey.attemptForGuest(guestId);
            if (!bound.isBlank()) {
                return bound;
            }
            String fromMeta = attemptFromMeta(guestId);
            if (!fromMeta.isBlank()) {
                return fromMeta;
            }
        }
        if (attemptIdRaw != null && !attemptIdRaw.isBlank() && attemptIdRaw.length() <= 64) {
            return attemptIdRaw.trim();
        }
        return journey.newAttemptId();
    }

    private String attemptFromMeta(String guestId) {
        Object stored = redis.opsForHash().get(RedisKeys.matchMeta(guestId), "attemptId");
        return stored == null ? "" : String.valueOf(stored);
    }

    private void refreshQueueTtl(String guestId, String queueKey) {
        Duration ttl = properties.getMatchmaking().getQueueTtl();
        redis.expire(RedisKeys.guestQueue(guestId), ttl);
        redis.expire(RedisKeys.matchMeta(guestId), ttl);
        redis.expire(queueKey, ttl);
    }

    private boolean formOne(MatchMode mode) {
        String queueKey = RedisKeys.matchQueue(mode.name(), properties.getRegion());
        Set<ZSetOperations.TypedTuple<String>> tuples = redis.opsForZSet().rangeWithScores(queueKey, 0, 80);
        if (tuples == null || tuples.size() < mode.size()) {
            return false;
        }
        List<QueuedGuest> pool = new ArrayList<>();
        for (ZSetOperations.TypedTuple<String> tuple : tuples) {
            QueuedGuest guest = readQueued(tuple.getValue());
            if (guest == null) {
                redis.opsForZSet().remove(queueKey, tuple.getValue());
                continue;
            }
            if (!Boolean.TRUE.equals(redis.hasKey(RedisKeys.guestPresence(guest.guestId())))) {
                continue;
            }
            pool.add(guest);
        }
        if (pool.size() < mode.size()) {
            return false;
        }
        pool.sort(java.util.Comparator.comparing(QueuedGuest::enqueuedAt));
        for (QueuedGuest requester : pool) {
            List<QueuedGuest> selected = MatchSelector.select(
                    requester,
                    pool,
                    properties.getMatchmaking().getRelaxAfter(),
                    clock.instant(),
                    blocks::blocked
            );
            if (selected.size() == mode.size()) {
                return claim(queueKey, selected);
            }
        }
        return false;
    }

    private boolean claim(String queueKey, List<QueuedGuest> selected) {
        String token = "claim_" + Ids.randomHex(8);
        List<String> ids = selected.stream().map(QueuedGuest::guestId).toList();
        List<?> claimed = redis.execute(
                MatchClaimScript.SCRIPT,
                List.of(),
                MatchClaimScript.args(properties.getMatchmaking().getClaimTtl().toSeconds(), token, ids).toArray()
        );
        if (claimed == null || claimed.size() < ids.size()) {
            metrics.matchFailed();
            return false;
        }
        for (QueuedGuest guest : selected) {
            redis.opsForZSet().remove(queueKey, guest.guestId());
            redis.delete(RedisKeys.guestQueue(guest.guestId()));
            redis.delete(RedisKeys.matchMeta(guest.guestId()));
            redis.opsForSet().remove(RedisKeys.matchQueued(), guest.guestId());
        }
        try {
            MatchMode formedMode = selected.getFirst().mode();
            String roomId = rooms.create(formedMode, selected);
            Instant formedAt = clock.instant();
            metrics.roomFormed(formedMode, selected.stream().map(guest -> Duration.between(guest.enqueuedAt(), formedAt)).toList());
            for (QueuedGuest member : selected) {
                recordMatchFound(member, roomId);
            }
            return true;
        } catch (RuntimeException exception) {
            metrics.matchFailed();
            for (String id : ids) {
                redis.delete(RedisKeys.guestActive(id));
            }
            realtime.toGuest(ids.getFirst(), RealtimeEvent.of("match.failed", Map.of("reason", "room_create_failed")));
            return false;
        }
    }

    private QueuedGuest readQueued(String guestId) {
        Map<Object, Object> meta = redis.opsForHash().entries(RedisKeys.matchMeta(guestId));
        if (meta.isEmpty() || meta.get("enqueuedAt") == null) {
            return null;
        }
        MatchMode mode = MatchMode.from(String.valueOf(meta.get("mode")));
        if (mode == null) {
            return null;
        }
        String attemptId = meta.get("attemptId") == null ? "" : String.valueOf(meta.get("attemptId"));
        return new QueuedGuest(
                guestId,
                String.valueOf(meta.get("subjectRef")),
                String.valueOf(meta.get("displayName")),
                mode,
                meta.get("language") == null ? "" : String.valueOf(meta.get("language")),
                meta.get("interest") == null ? "" : String.valueOf(meta.get("interest")),
                Instant.parse(String.valueOf(meta.get("enqueuedAt"))),
                attemptId
        );
    }

    private boolean sameRequest(String guestId, String currentQueue, String queueKey, MatchMode mode, String language, String interest) {
        Map<Object, Object> meta = redis.opsForHash().entries(RedisKeys.matchMeta(guestId));
        return currentQueue.equals(queueKey)
                && mode.name().equals(meta.get("mode"))
                && language.equals(meta.get("language"))
                && interest.equals(meta.get("interest"))
                && redis.opsForZSet().score(queueKey, guestId) != null;
    }

    private void dequeue(String guestId) {
        String queueKey = redis.opsForValue().get(RedisKeys.guestQueue(guestId));
        if (queueKey != null) {
            redis.opsForZSet().remove(queueKey, guestId);
        }
        for (MatchMode mode : MatchMode.values()) {
            redis.opsForZSet().remove(RedisKeys.matchQueue(mode.name(), properties.getRegion()), guestId);
        }
        redis.delete(RedisKeys.guestQueue(guestId));
        redis.delete(RedisKeys.matchMeta(guestId));
        redis.opsForSet().remove(RedisKeys.matchQueued(), guestId);
    }

    public record MatchView(String state, String mode, String roomId, String language, String interest, String attemptId) {
        static MatchView idle() {
            return idle("");
        }

        static MatchView idle(String attemptId) {
            return new MatchView("IDLE", "", null, "", "", attemptId == null ? "" : attemptId);
        }

        static MatchView queued(String mode, String language, String interest, String attemptId) {
            return new MatchView("QUEUED", mode, null, language, interest, attemptId == null ? "" : attemptId);
        }

        static MatchView matched(String roomId, String mode, String attemptId) {
            return new MatchView("MATCHED", mode, roomId, "", "", attemptId == null ? "" : attemptId);
        }
    }
}
