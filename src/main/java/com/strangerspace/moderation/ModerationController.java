package com.strangerspace.moderation;

import com.strangerspace.guest.GuestAuthenticationFilter;
import com.strangerspace.guest.GuestSession;
import com.strangerspace.observability.AppMetrics;
import com.strangerspace.rooms.RoomService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class ModerationController {

    private final ReportService reports;
    private final BlockService blocks;
    private final RoomService rooms;
    private final AppMetrics metrics;

    public ModerationController(ReportService reports, BlockService blocks, RoomService rooms, AppMetrics metrics) {
        this.reports = reports;
        this.blocks = blocks;
        this.rooms = rooms;
        this.metrics = metrics;
    }

    @GetMapping("/moderation/policy")
    public Map<String, Object> policy() {
        return Map.of(
                "reasons", ReportReason.values(),
                "blockLifetime", "Blocks follow that person's browser for about 30 days and their network for about 7 days, so a new guest session or cleared cookies does not bring them back to you.",
                "chatRetention", "Live messages are delivered in real time and are not stored as a conversation history.",
                "recordings", "Random video conversations are not recorded by this application."
        );
    }

    @PostMapping("/reports")
    public Map<String, String> report(@Valid @RequestBody ReportRequest request) {
        var id = reports.submit(
                GuestAuthenticationFilter.current(),
                request.participantRef(),
                request.reasonCode(),
                request.reportType(),
                request.roomId(),
                request.streamId()
        );
        return Map.of("reportId", id.toString(), "status", "OPEN");
    }

    @PostMapping("/blocks")
    public Map<String, String> block(@Valid @RequestBody BlockRequest request) {
        GuestSession guest = GuestAuthenticationFilter.current();
        if (request.roomId() != null && !request.roomId().isBlank()) {
            rooms.requireMember(request.roomId(), guest.guestId());
        }
        blocks.block(guest.subjectRef(), request.participantRef());
        metrics.block();
        if (request.roomId() != null && !request.roomId().isBlank()) {
            rooms.leave(guest, request.roomId());
        }
        return Map.of("status", "BLOCKED");
    }

    public record ReportRequest(
            @NotBlank String participantRef,
            @NotBlank String reasonCode,
            @NotBlank String reportType,
            String roomId,
            String streamId
    ) {
    }

    public record BlockRequest(@NotBlank String participantRef, String roomId) {
    }
}
