package com.strangerspace.admin;

import com.strangerspace.common.ApiException;
import com.strangerspace.common.CorrelationFilter;
import com.strangerspace.common.TextSanitizer;
import com.strangerspace.config.AppProperties;
import com.strangerspace.moderation.AbuseReport;
import com.strangerspace.moderation.AbuseReportRepository;
import com.strangerspace.moderation.ActionStatus;
import com.strangerspace.moderation.ActionType;
import com.strangerspace.moderation.ModerationAction;
import com.strangerspace.moderation.ModerationActionRepository;
import com.strangerspace.moderation.ReportReason;
import com.strangerspace.moderation.ReportStatus;
import com.strangerspace.moderation.ReportType;
import com.strangerspace.moderation.RestrictionService;
import com.strangerspace.matchmaking.MatchmakingService;
import com.strangerspace.realtime.RealtimeEvent;
import com.strangerspace.realtime.RealtimePublisher;
import com.strangerspace.rooms.RoomService;
import com.strangerspace.streaming.StreamService;
import jakarta.persistence.criteria.Predicate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminService {

    private final AdminUserRepository users;
    private final AbuseReportRepository reports;
    private final ModerationActionRepository actions;
    private final AuditEventRepository auditEvents;
    private final RestrictionService restrictions;
    private final StreamService streams;
    private final PasswordEncoder passwordEncoder;
    private final AppProperties properties;
    private final Clock clock;
    private final StringRedisTemplate redis;
    private final RealtimePublisher realtime;
    private final RoomService rooms;
    private final MatchmakingService matchmaking;
    private final LoginThrottle loginThrottle;
    private final String timingHash;

    public AdminService(
            AdminUserRepository users,
            AbuseReportRepository reports,
            ModerationActionRepository actions,
            AuditEventRepository auditEvents,
            RestrictionService restrictions,
            StreamService streams,
            PasswordEncoder passwordEncoder,
            AppProperties properties,
            Clock clock,
            StringRedisTemplate redis,
            RealtimePublisher realtime,
            RoomService rooms,
            MatchmakingService matchmaking,
            LoginThrottle loginThrottle
    ) {
        this.loginThrottle = loginThrottle;
        this.timingHash = passwordEncoder.encode(UUID.randomUUID().toString());
        this.redis = redis;
        this.realtime = realtime;
        this.rooms = rooms;
        this.matchmaking = matchmaking;
        this.users = users;
        this.reports = reports;
        this.actions = actions;
        this.auditEvents = auditEvents;
        this.restrictions = restrictions;
        this.streams = streams;
        this.passwordEncoder = passwordEncoder;
        this.properties = properties;
        this.clock = clock;
    }

    public AdminUser authenticate(String username, String password, String totp, String networkHash) {
        loginThrottle.assertAllowed(username, networkHash);
        AdminUser user = users.findByUsername(username == null ? "" : username.trim()).orElse(null);
        // Always run one bcrypt comparison so response time does not reveal whether the username exists.
        String hash = user == null ? timingHash : user.getPasswordHash();
        boolean passwordOk = passwordEncoder.matches(password == null ? "" : password, hash);
        if (user == null || user.getStatus() != AdminUser.Status.ACTIVE || !passwordOk) {
            loginThrottle.recordFailure(username, networkHash);
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid credentials.");
        }
        boolean secretPresent = user.getTotpSecret() != null && !user.getTotpSecret().isBlank();
        if (properties.getAdmin().isRequireMfa() || secretPresent) {
            if (!Totp.verify(user.getTotpSecret(), totp, clock.instant()) || !loginThrottle.claimTotp(user.getId().toString(), totp)) {
                loginThrottle.recordFailure(username, networkHash);
                throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid credentials.");
            }
        }
        loginThrottle.recordSuccess(username, networkHash);
        user.setLastLoginAt(clock.instant());
        users.save(user);
        audit(user.getUsername(), "admin.login", user.getId().toString(), "");
        return user;
    }

    public Page<AbuseReport> reports(String status, String reason, int page, int size) {
        return reports(status, reason, null, "newest", page, size);
    }

    public Page<AbuseReport> reports(String status, String reason, String type, String sort, int page, int size) {
        int safeSize = Math.min(Math.max(size, 1), 50);
        ReportStatus statusFilter = parse(ReportStatus.class, status);
        ReportReason reasonFilter = parse(ReportReason.class, reason);
        ReportType typeFilter = parse(ReportType.class, type);
        boolean bySeverity = "severity".equalsIgnoreCase(sort);
        Specification<AbuseReport> specification = (root, query, builder) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (statusFilter != null) {
                predicates.add(builder.equal(root.get("status"), statusFilter));
            }
            if (reasonFilter != null) {
                predicates.add(builder.equal(root.get("reasonCode"), reasonFilter));
            }
            if (typeFilter != null) {
                predicates.add(builder.equal(root.get("reportType"), typeFilter));
            }
            if (bySeverity && query != null && !Long.class.equals(query.getResultType())) {
                var rank = builder.<ReportReason, Integer>selectCase(root.get("reasonCode"));
                for (int i = 0; i < SEVERITY.size(); i++) {
                    rank = rank.when(SEVERITY.get(i), i);
                }
                query.orderBy(builder.asc(rank.otherwise(SEVERITY.size())), builder.desc(root.get("createdAt")));
            }
            return builder.and(predicates.toArray(Predicate[]::new));
        };
        PageRequest request = bySeverity
                ? PageRequest.of(Math.max(page, 0), safeSize)
                : PageRequest.of(Math.max(page, 0), safeSize, Sort.by("oldest".equalsIgnoreCase(sort) ? Sort.Direction.ASC : Sort.Direction.DESC, "createdAt"));
        return reports.findAll(specification, request);
    }

    /** Most severe first; used to rank the queue so the worst harm is reviewed first. */
    public static final List<ReportReason> SEVERITY = List.of(
            ReportReason.SUSPECTED_MINOR,
            ReportReason.ILLEGAL_CONTENT,
            ReportReason.THREATS,
            ReportReason.SEXUAL_MISCONDUCT,
            ReportReason.HARASSMENT,
            ReportReason.IMPERSONATION,
            ReportReason.SPAM_OR_SCAM,
            ReportReason.OTHER
    );

    /** Reports and distinct reporters in the last 24 hours, plus whether the subject is currently restricted. */
    public Map<String, TargetStats> targetStats(Collection<String> targets) {
        Map<String, TargetStats> result = new HashMap<>();
        if (targets.isEmpty()) {
            return result;
        }
        Instant now = clock.instant();
        Set<String> restricted = new HashSet<>(actions.restrictedAmong(targets, now));
        for (Object[] row : reports.targetStats(targets, now.minus(Duration.ofHours(24)))) {
            String target = (String) row[0];
            result.put(target, new TargetStats(((Number) row[1]).longValue(), ((Number) row[2]).longValue(), restricted.contains(target)));
        }
        for (String target : targets) {
            result.putIfAbsent(target, new TargetStats(0, 0, restricted.contains(target)));
        }
        return result;
    }

    public Dossier dossier(String subjectRef) {
        validSubject(subjectRef);
        Instant now = clock.instant();
        return new Dossier(
                subjectRef,
                reports.countByTargetSubjectRef(subjectRef),
                reports.findTop25ByTargetSubjectRefOrderByCreatedAtDesc(subjectRef),
                actions.findTop25BySubjectRefOrderByIssuedAtDesc(subjectRef),
                !actions.findActive(subjectRef, now).stream().allMatch(action -> action.getActionType() == ActionType.WARNING),
                redis.opsForValue().get("subject:guest:" + subjectRef) != null
        );
    }

    @Transactional
    public int bulkResolve(List<UUID> ids, String status, String resolutionCode, String notes, String actor) {
        if (ids == null || ids.isEmpty() || ids.size() > 50) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Select between 1 and 50 reports.");
        }
        for (UUID id : ids) {
            resolve(id, status, resolutionCode, notes, actor);
        }
        return ids.size();
    }

    public List<OperatorStream> streams() {
        List<StreamService.OperatorStreamView> live = streams.operatorList();
        Map<String, Long> open = new HashMap<>();
        if (!live.isEmpty()) {
            for (Object[] row : reports.openByStream(live.stream().map(item -> item.stream().streamId()).toList())) {
                open.put((String) row[0], ((Number) row[1]).longValue());
            }
        }
        Set<String> restricted = live.isEmpty() ? Set.of() : new HashSet<>(actions.restrictedAmong(
                live.stream().map(item -> item.stream().broadcasterRef()).filter(java.util.Objects::nonNull).toList(), clock.instant()));
        return live.stream()
                .map(item -> new OperatorStream(item.stream(), item.liveAt(), item.hasPreview(),
                        open.getOrDefault(item.stream().streamId(), 0L), restricted.contains(item.stream().broadcasterRef())))
                .toList();
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, raw.trim().toUpperCase());
        } catch (IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Unknown filter value: " + raw);
        }
    }

    private static void validSubject(String subjectRef) {
        if (subjectRef == null || !subjectRef.matches("[a-f0-9]{32}")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "The subject reference is not valid.");
        }
    }

    public record TargetStats(long reports24h, long reporters24h, boolean restricted) {
    }

    public record Dossier(String subjectRef, long totalReports, List<AbuseReport> reports, List<ModerationAction> actions,
                          boolean restricted, boolean recentlyOnline) {
    }

    public record OperatorStream(StreamService.StreamView stream, String liveAt, boolean hasPreview, long openReports, boolean broadcasterRestricted) {
    }

    public AbuseReport report(UUID id) {
        return reports.findById(id).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "That report does not exist."));
    }

    @Transactional
    public AbuseReport resolve(UUID id, String status, String resolutionCode, String notes, String actor) {
        AbuseReport report = report(id);
        ReportStatus next;
        try {
            next = ReportStatus.valueOf(status);
        } catch (RuntimeException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Choose a resolution status.");
        }
        if (next != ReportStatus.RESOLVED && next != ReportStatus.DISMISSED && next != ReportStatus.IN_REVIEW) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Choose a resolution status.");
        }
        report.setStatus(next);
        report.setResolutionCode(resolutionCode);
        report.setReviewerReference(actor);
        report.setReviewerNotes(TextSanitizer.title(notes == null ? "" : notes, 1000));
        if (next == ReportStatus.RESOLVED || next == ReportStatus.DISMISSED) {
            report.setResolvedAt(clock.instant());
        }
        audit(actor, "report." + next.name().toLowerCase(), id.toString(), report.getReasonCode().name());
        return reports.save(report);
    }

    @Transactional
    public ModerationAction restrict(String subjectRef, String actionType, String reasonCode, Integer durationHours, String notes, String actor) {
        return restrict(subjectRef, actionType, reasonCode, durationHours, notes, null, actor);
    }

    @Transactional
    public ModerationAction restrict(String subjectRef, String actionType, String reasonCode, Integer durationHours, String notes, UUID reportId, String actor) {
        validSubject(subjectRef);
        ActionType type;
        try {
            type = ActionType.valueOf(actionType);
        } catch (RuntimeException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Choose a restriction type.");
        }
        String reason = reasonCode == null || reasonCode.isBlank() ? "OTHER" : TextSanitizer.title(reasonCode, 40);
        Duration duration = type == ActionType.PERMANENT_RESTRICTION || durationHours == null
                ? null
                : Duration.ofHours(Math.min(Math.max(durationHours, 1), 24 * 30));
        if (type == ActionType.WARNING && duration == null) {
            duration = Duration.ofDays(30);
        }
        ModerationAction action = restrictions.apply(subjectRef, type, reason, duration, reportId, actor, TextSanitizer.title(notes == null ? "" : notes, 1000));
        audit(actor, "restriction." + type.name().toLowerCase(), subjectRef, reason);
        enforce(subjectRef, type);
        return action;
    }

    /** Applies a new restriction to whatever the guest is doing right now, not just to their next request. */
    private void enforce(String subjectRef, ActionType type) {
        if (type == ActionType.WARNING) {
            return;
        }
        String guestId = redis.opsForValue().get("subject:guest:" + subjectRef);
        if (guestId == null) {
            return;
        }
        streams.endIfBroadcaster(guestId);
        if (type == ActionType.BROADCAST_SUSPENSION) {
            return;
        }
        realtime.toGuest(guestId, RealtimeEvent.of("moderation.disconnected", Map.of("reason", "restricted")));
        matchmaking.evict(guestId);
        rooms.forceLeave(guestId);
    }

    public Page<ModerationAction> actions(String status, int page) {
        PageRequest request = PageRequest.of(Math.max(page, 0), 30, Sort.by(Sort.Direction.DESC, "issuedAt"));
        ActionStatus filter = parse(ActionStatus.class, status);
        if (filter == ActionStatus.ACTIVE) {
            return actions.findAllActive(clock.instant(), PageRequest.of(Math.max(page, 0), 30));
        }
        if (filter != null) {
            return actions.findByStatusOrderByIssuedAtDesc(filter, PageRequest.of(Math.max(page, 0), 30));
        }
        return actions.findAll(request);
    }

    @Transactional
    public void revoke(UUID actionId, String actor) {
        restrictions.revoke(actionId, actor);
        audit(actor, "restriction.revoke", actionId.toString(), "");
    }

    public StreamService.StreamView endStream(String streamId, String actor) {
        StreamService.StreamView ended = streams.endByOperator(streamId);
        audit(actor, "stream.end", streamId, "");
        return ended;
    }

    public Map<String, Object> overview() {
        return Map.of(
                "openReports", reports.count((root, query, builder) -> builder.equal(root.get("status"), ReportStatus.OPEN)),
                "liveStreams", streams.liveCount(),
                "mediaConfigured", properties.getMedia().configured()
        );
    }

    public Page<AuditEvent> auditPage(int page) {
        return auditEvents.findAll(PageRequest.of(Math.max(page, 0), 30, Sort.by(Sort.Direction.DESC, "occurredAt")));
    }

    @Transactional
    public void retain() {
        Instant now = clock.instant();
        actions.findAll().stream()
                .filter(action -> action.getStatus() == ActionStatus.ACTIVE && action.getExpiresAt() != null && action.getExpiresAt().isBefore(now))
                .forEach(action -> {
                    action.setStatus(ActionStatus.EXPIRED);
                    actions.save(action);
                });
        Instant reportCutoff = now.minus(Duration.ofDays(properties.getRetention().getResolvedReportsDays()));
        reports.findAll().stream()
                .filter(report -> (report.getStatus() == ReportStatus.RESOLVED || report.getStatus() == ReportStatus.DISMISSED)
                        && report.getResolvedAt() != null
                        && report.getResolvedAt().isBefore(reportCutoff))
                .forEach(report -> reports.deleteById(report.getId()));
        auditEvents.deleteByOccurredAtBefore(now.minus(Duration.ofDays(properties.getRetention().getAuditDays())));
    }

    public void recordAudit(String actor, String action, String target, String metadata) {
        audit(actor, action, target, metadata);
    }

    private void audit(String actor, String action, String target, String metadata) {
        AuditEvent event = new AuditEvent();
        event.setId(UUID.randomUUID());
        event.setActorReference(actor);
        event.setAction(action);
        event.setTargetReference(target);
        event.setOccurredAt(clock.instant());
        event.setCorrelationId(CorrelationFilter.current());
        event.setMetadata(metadata == null ? "" : metadata.substring(0, Math.min(metadata.length(), 1000)));
        auditEvents.save(event);
    }
}
