package com.strangerspace.voice;

import com.strangerspace.guest.GuestAuthenticationFilter;
import com.strangerspace.guest.GuestSession;
import com.strangerspace.guest.GuestSignals;
import com.strangerspace.media.IssuedMediaToken;
import com.strangerspace.moderation.ReportService;
import com.strangerspace.streaming.BotCheck;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/voice-rooms")
public class VoiceRoomController {

    private final VoiceRoomService voiceRooms;
    private final ReportService reports;
    private final BotCheck botCheck;
    private final GuestSignals signals;

    public VoiceRoomController(VoiceRoomService voiceRooms, ReportService reports, BotCheck botCheck, GuestSignals signals) {
        this.voiceRooms = voiceRooms;
        this.reports = reports;
        this.botCheck = botCheck;
        this.signals = signals;
    }

    @GetMapping
    public List<VoiceRoomService.VoiceRoomView> list(
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String language,
            @RequestParam(required = false) String q
    ) {
        return voiceRooms.list(category, language, q);
    }

    @GetMapping("/{roomId}")
    public VoiceRoomService.VoiceRoomView get(@PathVariable String roomId) {
        return voiceRooms.get(roomId);
    }

    @PostMapping
    public VoiceRoomService.VoiceRoomView create(@Valid @RequestBody CreateVoiceRoomRequest request) {
        GuestSession guest = GuestAuthenticationFilter.current();
        botCheck.assertAllowed("broadcast");
        signals.assertAdult(guest);
        return voiceRooms.create(
                guest,
                request.topic(),
                request.category(),
                request.language(),
                request.acknowledgedAdult(),
                request.acceptedGuidelines(),
                request.maxParticipants()
        );
    }

    @PostMapping("/{roomId}/join-token")
    public IssuedMediaToken join(@PathVariable String roomId) {
        botCheck.assertAllowed("join");
        return voiceRooms.joinToken(GuestAuthenticationFilter.current(), roomId);
    }

    @PostMapping("/{roomId}/leave")
    public void leave(@PathVariable String roomId) {
        voiceRooms.leave(GuestAuthenticationFilter.current(), roomId);
    }

    @PostMapping("/{roomId}/heartbeat")
    public void heartbeat(@PathVariable String roomId) {
        voiceRooms.heartbeat(GuestAuthenticationFilter.current(), roomId);
    }

    @PostMapping("/{roomId}/reports")
    public Map<String, String> report(@PathVariable String roomId, @Valid @RequestBody VoiceReportRequest request) {
        var id = reports.submit(
                GuestAuthenticationFilter.current(),
                request.participantRef(),
                request.reasonCode(),
                request.reportType() == null ? "VOICE" : request.reportType(),
                roomId,
                null
        );
        return Map.of("reportId", id.toString(), "status", "OPEN");
    }

    public record CreateVoiceRoomRequest(
            @NotBlank @Size(min = 3, max = 80) String topic,
            @NotBlank @Size(max = 32) String category,
            @Size(max = 16) String language,
            boolean acknowledgedAdult,
            boolean acceptedGuidelines,
            Integer maxParticipants
    ) {
    }

    public record VoiceReportRequest(@NotBlank String participantRef, @NotBlank String reasonCode, String reportType) {
    }
}
