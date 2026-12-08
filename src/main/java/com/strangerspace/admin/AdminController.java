package com.strangerspace.admin;

import com.strangerspace.auth.AccountAnalyticsService;
import com.strangerspace.common.ApiException;
import com.strangerspace.config.AppProperties;
import com.strangerspace.moderation.AbuseReport;
import com.strangerspace.moderation.NetworkSignal;
import com.strangerspace.moderation.ModerationAction;
import com.strangerspace.streaming.StreamService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    private final AdminService admin;
    private final OperationsStats stats;
    private final AccountAnalyticsService accountAnalytics;
    private final NetworkSignal network;
    private final AppProperties properties;
    private final SecurityContextRepository securityContexts = new HttpSessionSecurityContextRepository();

    public AdminController(
            AdminService admin,
            OperationsStats stats,
            AccountAnalyticsService accountAnalytics,
            NetworkSignal network,
            AppProperties properties
    ) {
        this.admin = admin;
        this.stats = stats;
        this.accountAnalytics = accountAnalytics;
        this.network = network;
        this.properties = properties;
    }

    @PostMapping("/session")
    public Map<String, String> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http, HttpServletResponse response) {
        if (properties.isCookieSecure() && !http.isSecure()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "HTTPS_REQUIRED", "Operator sign-in is only accepted over HTTPS.");
        }
        AdminUser user = admin.authenticate(request.username(), request.password(), request.totp(), network.hash(http));
        OperatorAuthentication authentication = new OperatorAuthentication(user.getUsername(), user.getRole().name());
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        http.getSession(true);
        http.changeSessionId();
        securityContexts.saveContext(context, http, response);
        return Map.of("username", user.getUsername(), "role", user.getRole().name());
    }

    @DeleteMapping("/session")
    public void logout(HttpServletRequest request) {
        if (request.getSession(false) != null) {
            request.getSession(false).invalidate();
        }
        SecurityContextHolder.clearContext();
    }

    @GetMapping("/session")
    public Map<String, String> session() {
        OperatorAuthentication operator = current();
        return Map.of("username", operator.getName(), "role", operator.role());
    }

    @GetMapping("/reports")
    public PageResponse<ReportItem> reports(@RequestParam(required = false) String status, @RequestParam(required = false) String reason,
                                            @RequestParam(required = false) String type, @RequestParam(defaultValue = "newest") String sort,
                                            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        var result = admin.reports(status, reason, type, sort, page, size);
        var stats = admin.targetStats(result.getContent().stream().map(AbuseReport::getTargetSubjectRef).distinct().toList());
        return new PageResponse<>(result.getContent().stream().map(report -> ReportItem.from(report, stats.get(report.getTargetSubjectRef()))).toList(),
                result.getTotalElements(), page);
    }

    @PostMapping("/reports/bulk-resolution")
    public Map<String, Integer> bulkResolve(@RequestBody BulkResolutionRequest request) {
        return Map.of("updated", admin.bulkResolve(request.ids(), request.status(), request.resolutionCode(), request.notes(), current().getName()));
    }

    @GetMapping("/subjects/{subjectRef}")
    public DossierView subject(@PathVariable String subjectRef) {
        current();
        var dossier = admin.dossier(subjectRef);
        return new DossierView(dossier.subjectRef(), dossier.totalReports(), dossier.restricted(), dossier.recentlyOnline(),
                dossier.reports().stream().map(ReportItem::from).toList(),
                dossier.actions().stream().map(ActionItem::from).toList());
    }

    @GetMapping("/streams")
    public java.util.List<AdminService.OperatorStream> streams() {
        current();
        return admin.streams();
    }

    @GetMapping("/stats")
    public Map<String, Object> stats() {
        current();
        return stats.snapshot();
    }

    @GetMapping("/analytics")
    public Map<String, Object> analytics() {
        current();
        return stats.analytics();
    }

    @GetMapping("/accounts/analytics")
    public Map<String, Object> accountAnalytics() {
        current();
        return accountAnalytics.snapshot();
    }

    @GetMapping("/reports/{id}")
    public ReportItem report(@PathVariable UUID id) {
        return ReportItem.from(admin.report(id));
    }

    @PostMapping("/reports/{id}/resolution")
    public ReportItem resolve(@PathVariable UUID id, @RequestBody ResolutionRequest request) {
        return ReportItem.from(admin.resolve(id, request.status(), request.resolutionCode(), request.notes(), current().getName()));
    }

    @PostMapping("/restrictions")
    public ActionItem restrict(@RequestBody RestrictionRequest request) {
        return ActionItem.from(admin.restrict(request.subjectRef(), request.actionType(), request.reasonCode(), request.durationHours(), request.notes(),
                request.reportId(), current().getName()));
    }

    @PostMapping("/restrictions/{id}/revoke")
    public void revoke(@PathVariable UUID id) {
        admin.revoke(id, current().getName());
    }

    @PostMapping("/streams/{streamId}/end")
    public StreamService.StreamView endStream(@PathVariable String streamId) {
        return admin.endStream(streamId, current().getName());
    }

    @GetMapping("/actions")
    public PageResponse<ActionItem> actions(@RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page) {
        current();
        var result = admin.actions(status, page);
        return new PageResponse<>(result.getContent().stream().map(ActionItem::from).toList(), result.getTotalElements(), page);
    }

    @GetMapping("/audit")
    public PageResponse<AuditItem> audit(@RequestParam(defaultValue = "0") int page) {
        var result = admin.auditPage(page);
        return new PageResponse<>(result.getContent().stream().map(AuditItem::from).toList(), result.getTotalElements(), page);
    }

    @GetMapping("/overview")
    public Map<String, Object> overview() {
        current();
        return admin.overview();
    }

    private OperatorAuthentication current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof OperatorAuthentication operator) {
            return operator;
        }
        throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Operator authentication is required.");
    }

    // bcrypt only reads the first 72 bytes of a password.
    public record LoginRequest(@NotBlank @Size(max = 64) String username, @NotBlank @Size(max = 72) String password,
                               @Size(max = 8) String totp) {
    }

    public record ResolutionRequest(String status, String resolutionCode, String notes) {
    }

    public record RestrictionRequest(String subjectRef, String actionType, String reasonCode, Integer durationHours, String notes, UUID reportId) {
    }

    public record BulkResolutionRequest(java.util.List<UUID> ids, String status, String resolutionCode, String notes) {
    }

    public record PageResponse<T>(java.util.List<T> items, long total, int page) {
    }

    public record ReportItem(UUID id, String reporterSubjectRef, String targetSubjectRef, String reportType, String reasonCode,
                             String roomRef, String streamRef, java.time.Instant createdAt, String status, String reviewerNotes, String resolutionCode,
                             String reviewerReference, java.time.Instant resolvedAt,
                             Long targetReports24h, Long targetReporters24h, Boolean targetRestricted) {
        static ReportItem from(AbuseReport report) {
            return from(report, null);
        }

        static ReportItem from(AbuseReport report, AdminService.TargetStats stats) {
            return new ReportItem(report.getId(), report.getReporterSubjectRef(), report.getTargetSubjectRef(),
                    report.getReportType().name(), report.getReasonCode().name(), report.getRoomRef(), report.getStreamRef(),
                    report.getCreatedAt(), report.getStatus().name(), report.getReviewerNotes(), report.getResolutionCode(),
                    report.getReviewerReference(), report.getResolvedAt(),
                    stats == null ? null : stats.reports24h(), stats == null ? null : stats.reporters24h(), stats == null ? null : stats.restricted());
        }
    }

    public record ActionItem(UUID id, String subjectRef, String actionType, String reasonCode, String status, java.time.Instant issuedAt,
                             java.time.Instant expiresAt, String issuedBy, String notes, UUID sourceReportId) {
        static ActionItem from(ModerationAction action) {
            return new ActionItem(action.getId(), action.getSubjectRef(), action.getActionType().name(), action.getReasonCode(),
                    action.getStatus().name(), action.getIssuedAt(), action.getExpiresAt(), action.getIssuedBy(), action.getNotes(),
                    action.getSourceReportId());
        }
    }

    public record AuditItem(UUID id, String actorReference, String action, String targetReference, java.time.Instant occurredAt, String metadata) {
        static AuditItem from(AuditEvent event) {
            return new AuditItem(event.getId(), event.getActorReference(), event.getAction(), event.getTargetReference(), event.getOccurredAt(),
                    event.getMetadata());
        }
    }

    public record DossierView(String subjectRef, long totalReports, boolean restricted, boolean recentlyOnline,
                              java.util.List<ReportItem> reports, java.util.List<ActionItem> actions) {
    }
}
