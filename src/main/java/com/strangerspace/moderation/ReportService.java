package com.strangerspace.moderation;

import com.strangerspace.catalog.Catalog;
import com.strangerspace.common.ApiException;
import com.strangerspace.common.CorrelationFilter;
import com.strangerspace.common.RedisKeys;
import com.strangerspace.config.AppProperties;
import com.strangerspace.guest.GuestSession;
import com.strangerspace.observability.AppMetrics;
import com.strangerspace.realtime.RealtimeEvent;
import com.strangerspace.realtime.RealtimePublisher;
import com.strangerspace.rooms.RoomService;
import com.strangerspace.streaming.StreamService;
import com.strangerspace.voice.VoiceRoomService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReportService {

    private final AbuseReportRepository reports;
    private final RestrictionService restrictions;
    private final RateLimiter rateLimiter;
    private final AppProperties properties;
    private final Clock clock;
    private final AppMetrics metrics;
    private final StringRedisTemplate redis;
    private final RealtimePublisher realtime;
    private final RoomService rooms;
    private final StreamService streams;
    private final VoiceRoomService voiceRooms;

    public ReportService(
            AbuseReportRepository reports,
            RestrictionService restrictions,
            RateLimiter rateLimiter,
            AppProperties properties,
            Clock clock,
            AppMetrics metrics,
            StringRedisTemplate redis,
            RealtimePublisher realtime,
            RoomService rooms,
            StreamService streams,
            @Lazy VoiceRoomService voiceRooms
    ) {
        this.reports = reports;
        this.restrictions = restrictions;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
        this.clock = clock;
        this.metrics = metrics;
        this.redis = redis;
        this.realtime = realtime;
        this.rooms = rooms;
        this.streams = streams;
        this.voiceRooms = voiceRooms;
    }

    @Transactional
    public UUID submit(GuestSession reporter, String targetRef, String reasonRaw, String typeRaw, String roomId, String streamId) {
        if (targetRef == null || !targetRef.matches("[a-f0-9]{32}") || targetRef.equals(reporter.subjectRef())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Choose a participant in the current session.");
        }
        ReportReason reason;
        ReportType type;
        try {
            reason = ReportReason.valueOf(reasonRaw);
            type = ReportType.valueOf(typeRaw);
        } catch (RuntimeException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Choose a report reason.");
        }
        if (!Catalog.REASONS.contains(reason.name())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Choose a report reason.");
        }
        if (type == ReportType.CALL && (roomId == null || !rooms.isMember(roomId, reporter.guestId()))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Reports must come from the active conversation.");
        }
        if ((type == ReportType.STREAM || type == ReportType.COMMENT) && (streamId == null || !streams.canAccess(streamId, reporter))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Reports must come from the active stream.");
        }
        if (type == ReportType.VOICE && (roomId == null || !voiceRooms.isMember(roomId, reporter.guestId()))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Reports must come from the active voice room.");
        }
        rateLimiter.hit(reporter.subjectRef(), "report", properties.getModeration().getReportRatePerHour(), Duration.ofHours(1));
        AbuseReport report = new AbuseReport();
        report.setId(UUID.randomUUID());
        report.setReporterSubjectRef(reporter.subjectRef());
        report.setTargetSubjectRef(targetRef);
        report.setReasonCode(reason);
        report.setReportType(type);
        report.setRoomRef(roomId);
        report.setStreamRef(streamId);
        report.setCreatedAt(clock.instant());
        report.setStatus(ReportStatus.OPEN);
        reports.save(report);
        metrics.report();
        if (properties.getModeration().isAutoHoldOnSevere() && Catalog.SEVERE_REASONS.contains(reason.name())) {
            ListActiveHold.holdOnce(restrictions, targetRef, properties.getModeration().getAutoHoldDuration(), reason.name(), report.getId());
            String guestId = redis.opsForValue().get("subject:guest:" + targetRef);
            if (guestId != null) {
                realtime.toGuest(guestId, RealtimeEvent.of("moderation.disconnected", Map.of("reason", "restricted")));
                rooms.forceLeave(guestId);
                streams.endIfBroadcaster(guestId);
            }
        }
        return report.getId();
    }

    static final class ListActiveHold {
        private ListActiveHold() {
        }

        static void holdOnce(RestrictionService restrictions, String targetRef, Duration duration, String reason, UUID reportId) {
            try {
                restrictions.assertCanParticipate(targetRef);
            } catch (ApiException already) {
                return;
            }
            restrictions.apply(targetRef, ActionType.TEMPORARY_RESTRICTION, reason, duration, reportId, "policy", "Automatic hold pending review");
        }
    }

    public void rememberSubject(GuestSession session) {
        Duration ttl = Duration.between(Instant.now(), session.expiresAt());
        if (ttl.isNegative() || ttl.isZero()) {
            ttl = Duration.ofMinutes(5);
        }
        redis.opsForValue().set(RedisKeys.guestSession(session.guestId()) + ":noop", "0", Duration.ofSeconds(1));
        redis.opsForValue().set("subject:guest:" + session.subjectRef(), session.guestId(), ttl);
    }

    public String correlation() {
        return CorrelationFilter.current();
    }
}
