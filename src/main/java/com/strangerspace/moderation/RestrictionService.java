package com.strangerspace.moderation;

import com.strangerspace.common.ApiException;
import com.strangerspace.common.RedisKeys;
import com.strangerspace.config.AppProperties;
import com.strangerspace.guest.GuestSignals;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RestrictionService {

    private final ModerationActionRepository actions;
    private final StringRedisTemplate redis;
    private final Clock clock;
    private final AppProperties properties;

    private final GuestSignals signals;

    public RestrictionService(ModerationActionRepository actions, StringRedisTemplate redis, Clock clock, AppProperties properties,
                              GuestSignals signals) {
        this.actions = actions;
        this.redis = redis;
        this.clock = clock;
        this.properties = properties;
        this.signals = signals;
    }

    public void assertCanParticipate(String subjectRef) {
        assertAllowed(subjectRef, false);
    }

    public void assertCanBroadcast(String subjectRef) {
        assertAllowed(subjectRef, true);
    }

    @Transactional
    public ModerationAction apply(String subjectRef, ActionType type, String reasonCode, Duration duration, UUID reportId, String issuedBy, String notes) {
        Instant now = clock.instant();
        ModerationAction action = new ModerationAction();
        action.setId(UUID.randomUUID());
        action.setSubjectRef(subjectRef);
        action.setActionType(type);
        action.setReasonCode(reasonCode);
        action.setSourceReportId(reportId);
        action.setIssuedAt(now);
        action.setExpiresAt(duration == null ? null : now.plus(duration));
        action.setIssuedBy(issuedBy);
        action.setStatus(ActionStatus.ACTIVE);
        action.setNotes(notes == null ? "" : notes);
        actions.save(action);
        cache(action);
        return action;
    }

    @Transactional
    public void revoke(UUID actionId, String actor) {
        ModerationAction action = actions.findById(actionId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "That moderation action does not exist."));
        action.setStatus(ActionStatus.REVOKED);
        actions.save(action);
        redis.delete(RedisKeys.ban(action.getSubjectRef()));
        signals.unbanDevice(action.getSubjectRef());
    }

    private void assertAllowed(String subjectRef, boolean broadcasting) {
        String deviceBan = signals.deviceBan(subjectRef).orElse(null);
        if (deviceBan != null && (!ActionType.BROADCAST_SUSPENSION.name().equals(deviceBan) || broadcasting)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "RESTRICTED", "This browser cannot use that feature right now.");
        }
        List<ModerationAction> active = actions.findActive(subjectRef, clock.instant());
        for (ModerationAction action : active) {
            boolean blocks = action.getActionType() == ActionType.PERMANENT_RESTRICTION
                    || action.getActionType() == ActionType.TEMPORARY_RESTRICTION
                    || (broadcasting && action.getActionType() == ActionType.BROADCAST_SUSPENSION);
            if (blocks) {
                cache(action);
                throw new ApiException(HttpStatus.FORBIDDEN, "RESTRICTED", "This temporary guest cannot use that feature right now.");
            }
        }
    }

    private void cache(ModerationAction action) {
        Duration ttl = properties.getModeration().getAutoHoldDuration();
        if (action.getExpiresAt() != null) {
            Duration until = Duration.between(clock.instant(), action.getExpiresAt());
            if (until.isNegative() || until.isZero()) {
                return;
            }
            ttl = until;
        } else if (action.getActionType() == ActionType.PERMANENT_RESTRICTION) {
            ttl = Duration.ofDays(30);
        }
        redis.opsForValue().set(RedisKeys.ban(action.getSubjectRef()), action.getActionType().name(), ttl);
        if (action.getActionType() != ActionType.WARNING) {
            signals.banDevice(action.getSubjectRef(), action.getActionType().name(), ttl);
        }
    }
}
