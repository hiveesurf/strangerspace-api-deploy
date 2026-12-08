package com.strangerspace.guest;

import com.strangerspace.ads.GeoIpService;
import com.strangerspace.common.TextSanitizer;
import com.strangerspace.config.AppProperties;
import com.strangerspace.connect.BondIdentityService;
import com.strangerspace.moderation.NetworkSignal;
import com.strangerspace.moderation.RateLimiter;
import com.strangerspace.observability.AppMetrics;
import com.strangerspace.streaming.BotCheck;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.time.Instant;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class GuestSessionController {

    private final GuestSessionService sessions;
    private final GuestSignals signals;
    private final BotCheck botCheck;
    private final NetworkSignal network;
    private final RateLimiter rateLimiter;
    private final AppProperties properties;
    private final GeoIpService geo;
    private final AppMetrics metrics;
    private final BondIdentityService bonds;

    public GuestSessionController(GuestSessionService sessions, GuestSignals signals, BotCheck botCheck, NetworkSignal network,
                                  RateLimiter rateLimiter, AppProperties properties, GeoIpService geo, AppMetrics metrics,
                                  BondIdentityService bonds) {
        this.sessions = sessions;
        this.signals = signals;
        this.geo = geo;
        this.botCheck = botCheck;
        this.network = network;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
        this.metrics = metrics;
        this.bonds = bonds;
    }

    @GetMapping("/csrf")
    public ResponseEntity<OkResponse> csrf() {
        return ResponseEntity.ok(new OkResponse(true));
    }

    @PostMapping("/guest-sessions")
    public ResponseEntity<GuestView> create(HttpServletRequest request, HttpServletResponse response) {
        rateLimiter.hit("net:" + network.hash(request), "guest-create",
                properties.getRateLimit().getNetworkGuestCreatePer10m(), Duration.ofMinutes(10));
        botCheck.assertAllowed("guest");
        String previous = sessions.readCookie(request);
        if (previous != null) {
            sessions.revoke(previous);
        }
        GuestSessionService.IssuedSession issued = sessions.issue(geo.locate(request.getRemoteAddr()).countryOrUnknown());
        String deviceId = signals.resolveDeviceId(request);
        signals.attach(issued.session(), deviceId, request);
        bonds.ensureBond(request, response, issued.session());
        response.addHeader(HttpHeaders.SET_COOKIE, sessions.cookie(issued.cookieValue(), sessionsTtl(issued.session())).toString());
        response.addHeader(HttpHeaders.SET_COOKIE, signals.deviceCookie(deviceId).toString());
        return ResponseEntity.status(201).body(view(issued.session(), deviceId));
    }

    @GetMapping("/guest-sessions/current")
    public GuestView current(HttpServletRequest request, HttpServletResponse response) {
        GuestSession guest = GuestAuthenticationFilter.current();
        bonds.ensureBond(request, response, guest);
        return view(guest, null);
    }

    @PatchMapping("/guest-sessions/current")
    public GuestView rename(@Valid @RequestBody RenameRequest request) {
        GuestSession updated = sessions.rename(GuestAuthenticationFilter.current(), request.displayName());
        return view(updated, null);
    }

    /** Self-declared date of birth. It is not stored; only the adult / locked outcome is kept. */
    @PostMapping("/guest-sessions/current/age")
    public GuestView confirmAge(@RequestBody AgeRequest request, HttpServletRequest http) {
        GuestSession guest = GuestAuthenticationFilter.current();
        rateLimiter.hit(guest.subjectRef(), "age-confirm", 10, Duration.ofHours(1));
        signals.refreshNetwork(guest, http);
        var status = signals.confirmAge(guest, request == null ? null : request.birthDate());
        if (status == GuestSignals.AgeStatus.ADULT) {
            metrics.journeyEvent("age_confirmed");
        }
        return view(guest, null);
    }

    @PostMapping("/guest-sessions/current/presence")
    public ResponseEntity<Void> presence() {
        sessions.touchPresence(GuestAuthenticationFilter.current().guestId());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/guest-sessions/current/socket-ticket")
    public SocketTicket socketTicket() {
        return new SocketTicket(sessions.socketTicket(GuestAuthenticationFilter.current()));
    }

    public record SocketTicket(String ticket) {
    }

    @DeleteMapping("/guest-sessions/current")
    public ResponseEntity<Void> revoke(HttpServletRequest request, HttpServletResponse response) {
        sessions.revoke(sessions.readCookie(request));
        response.addHeader(HttpHeaders.SET_COOKIE, sessions.clearCookie().toString());
        return ResponseEntity.noContent().build();
    }

    private GuestView view(GuestSession session, String deviceId) {
        String age = properties.getFeatures().isAgeGateEnabled() ? signals.ageStatus(session).name() : GuestSignals.AgeStatus.ADULT.name();
        return new GuestView(session.displayName(), session.subjectRef(), session.expiresAt(), age, deviceId);
    }

    private java.time.Duration sessionsTtl(GuestSession session) {
        java.time.Duration ttl = java.time.Duration.between(Instant.now(), session.expiresAt());
        return ttl.isNegative() ? java.time.Duration.ZERO : ttl;
    }

    public record RenameRequest(@NotBlank @Size(min = 2, max = 24) String displayName) {
        public RenameRequest {
            displayName = TextSanitizer.displayName(displayName);
        }
    }

    public record AgeRequest(@Size(max = 10) String birthDate) {
    }

    /** {@code deviceId} is only sent when a session is created, so the browser can mirror it into localStorage. */
    public record GuestView(String displayName, String subjectRef, Instant expiresAt, String age, String deviceId) {
    }

    public record OkResponse(boolean ok) {
    }
}
