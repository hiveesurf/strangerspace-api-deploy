package com.strangerspace.matchmaking;

import com.strangerspace.guest.GuestAuthenticationFilter;
import com.strangerspace.guest.GuestSession;
import com.strangerspace.guest.GuestSignals;
import com.strangerspace.moderation.NetworkSignal;
import com.strangerspace.observability.AppMetrics;
import com.strangerspace.streaming.BotCheck;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/matches")
public class MatchController {

    private final MatchmakingService matchmaking;
    private final NetworkSignal network;
    private final BotCheck botCheck;
    private final GuestSignals signals;
    private final AppMetrics metrics;

    public MatchController(
            MatchmakingService matchmaking,
            NetworkSignal network,
            BotCheck botCheck,
            GuestSignals signals,
            AppMetrics metrics
    ) {
        this.matchmaking = matchmaking;
        this.network = network;
        this.botCheck = botCheck;
        this.signals = signals;
        this.metrics = metrics;
    }

    @PostMapping
    public MatchmakingService.MatchView enqueue(@RequestBody MatchRequest request, HttpServletRequest http) {
        GuestSession guest = GuestAuthenticationFilter.current();
        botCheck.assertAllowed("match");
        signals.refreshNetwork(guest, http);
        signals.assertAdult(guest);
        return matchmaking.enqueue(
                guest,
                request.mode(),
                request.language(),
                request.interest(),
                network.hash(http),
                request.attemptId()
        );
    }

    @GetMapping("/current")
    public MatchmakingService.MatchView current() {
        return matchmaking.current(GuestAuthenticationFilter.current());
    }

    @DeleteMapping("/current")
    public MatchmakingService.MatchView cancel() {
        return matchmaking.cancel(GuestAuthenticationFilter.current());
    }

    @PostMapping("/events/connection-established")
    public Map<String, String> connectionEstablished(@RequestBody JourneyEventRequest request) {
        matchmaking.recordConnectionEstablished(
                GuestAuthenticationFilter.current(),
                request.roomId(),
                request.attemptId()
        );
        return Map.of("status", "ok");
    }

    @PostMapping("/events/media-failed")
    public Map<String, String> mediaFailed(@RequestBody JourneyEventRequest request) {
        matchmaking.recordMediaFailed(
                GuestAuthenticationFilter.current(),
                request.roomId(),
                request.attemptId(),
                request.reason()
        );
        return Map.of("status", "ok");
    }

    @PostMapping("/events/funnel")
    public Map<String, String> funnel(@RequestBody FunnelEventRequest request) {
        String event = request.event() == null ? "" : request.event().trim();
        switch (event) {
            case "ready_screen_viewed",
                 "age_confirmed",
                 "permission_granted",
                 "permission_denied",
                 "first_search_started" -> metrics.journeyEvent(event);
            case "connect_postcall_shown",
                 "connect_again_selected" -> metrics.connectEvent(event);
            default -> {
                return Map.of("status", "ignored");
            }
        }
        return Map.of("status", "ok");
    }

    public record MatchRequest(
            @Size(max = 32) String mode,
            @Size(max = 16) String language,
            @Size(max = 32) String interest,
            @Size(max = 64) String attemptId
    ) {
    }

    public record JourneyEventRequest(
            @Size(max = 64) String attemptId,
            @Size(max = 64) String roomId,
            @Size(max = 256) String reason
    ) {
    }

    public record FunnelEventRequest(@Size(max = 64) String event) {
    }
}
