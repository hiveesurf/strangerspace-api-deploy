package com.strangerspace.streaming;

import com.strangerspace.guest.GuestAuthenticationFilter;
import com.strangerspace.guest.GuestSession;
import com.strangerspace.guest.GuestSignals;
import com.strangerspace.media.IssuedMediaToken;
import com.strangerspace.moderation.ReportService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/streams")
public class StreamController {

    private final StreamService streams;
    private final ReportService reports;
    private final BotCheck botCheck;
    private final GuestSignals signals;

    public StreamController(StreamService streams, ReportService reports, BotCheck botCheck, GuestSignals signals) {
        this.streams = streams;
        this.reports = reports;
        this.botCheck = botCheck;
        this.signals = signals;
    }

    @GetMapping
    public List<StreamService.StreamView> list(
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String language,
            @RequestParam(required = false) String q
    ) {
        return streams.list(category, language, q);
    }

    @GetMapping("/{streamId}")
    public StreamService.StreamView get(@PathVariable String streamId) {
        return streams.get(streamId);
    }

    @PostMapping
    public StreamService.StreamView create(@Valid @RequestBody CreateStreamRequest request) {
        GuestSession guest = GuestAuthenticationFilter.current();
        botCheck.assertAllowed("broadcast");
        signals.assertAdult(guest);
        return streams.create(guest, request.title(), request.category(), request.language(), request.acknowledgedAdult(), request.acceptedGuidelines(), request.maxViewers());
    }

    @PostMapping("/{streamId}/start")
    public IssuedMediaToken start(@PathVariable String streamId) {
        return streams.start(GuestAuthenticationFilter.current(), streamId);
    }

    @PostMapping("/{streamId}/ready")
    public StreamService.StreamView ready(@PathVariable String streamId) {
        return streams.confirmLive(GuestAuthenticationFilter.current(), streamId);
    }

    @PostMapping("/{streamId}/end")
    public StreamService.StreamView end(@PathVariable String streamId) {
        return streams.end(GuestAuthenticationFilter.current(), streamId);
    }

    @PostMapping("/{streamId}/thumbnail")
    public void storeThumbnail(@PathVariable String streamId, @Valid @RequestBody ThumbnailRequest request) {
        streams.storeThumbnail(GuestAuthenticationFilter.current(), streamId, request.image());
    }

    @GetMapping("/{streamId}/thumbnail")
    public ResponseEntity<byte[]> thumbnail(@PathVariable String streamId) {
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_JPEG)
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .body(streams.thumbnail(streamId));
    }

    @PostMapping("/{streamId}/join-token")
    public IssuedMediaToken join(@PathVariable String streamId, @RequestBody RoleRequest request) {
        botCheck.assertAllowed("join");
        return streams.joinToken(GuestAuthenticationFilter.current(), streamId, request.role());
    }

    @PostMapping("/{streamId}/leave")
    public void leave(@PathVariable String streamId) {
        streams.leave(GuestAuthenticationFilter.current(), streamId);
    }

    @PostMapping("/{streamId}/heartbeat")
    public void heartbeat(@PathVariable String streamId) {
        streams.heartbeat(GuestAuthenticationFilter.current(), streamId);
    }

    @PostMapping("/{streamId}/reports")
    public Map<String, String> report(@PathVariable String streamId, @Valid @RequestBody StreamReportRequest request) {
        var id = reports.submit(
                GuestAuthenticationFilter.current(),
                request.participantRef(),
                request.reasonCode(),
                request.reportType() == null ? "STREAM" : request.reportType(),
                null,
                streamId
        );
        return Map.of("reportId", id.toString(), "status", "OPEN");
    }

    public record CreateStreamRequest(
            @NotBlank @Size(min = 3, max = 80) String title,
            @NotBlank @Size(max = 32) String category,
            @Size(max = 16) String language,
            boolean acknowledgedAdult,
            boolean acceptedGuidelines,
            Integer maxViewers
    ) {
    }

    public record RoleRequest(@NotBlank String role) {
    }

    public record ThumbnailRequest(@NotBlank @Size(max = 81_000) String image) {
    }

    public record StreamReportRequest(@NotBlank String participantRef, @NotBlank String reasonCode, String reportType) {
    }
}
