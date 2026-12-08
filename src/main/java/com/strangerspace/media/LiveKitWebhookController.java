package com.strangerspace.media;

import com.strangerspace.common.ApiException;
import com.strangerspace.config.AppProperties;
import com.strangerspace.rooms.RoomService;
import com.strangerspace.streaming.StreamService;
import io.livekit.server.WebhookReceiver;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import livekit.LivekitWebhook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/media/webhooks")
public class LiveKitWebhookController {

    static final Duration MAX_AGE = Duration.ofMinutes(5);
    private static final Duration DEDUPE_TTL = Duration.ofMinutes(10);
    private static final Logger log = LoggerFactory.getLogger(LiveKitWebhookController.class);
    private final AppProperties properties;
    private final StreamService streams;
    private final RoomService rooms;
    private final StringRedisTemplate redis;
    private final Clock clock;

    public LiveKitWebhookController(AppProperties properties, StreamService streams, RoomService rooms, StringRedisTemplate redis, Clock clock) {
        this.properties = properties;
        this.streams = streams;
        this.rooms = rooms;
        this.redis = redis;
        this.clock = clock;
    }

    @PostMapping("/livekit")
    public ResponseEntity<Void> receive(
            @RequestBody String body,
            @RequestHeader(value = "Authorization", required = false) String authorization
    ) {
        if (!properties.getMedia().configured()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "MEDIA_NOT_CONFIGURED", "Video is not configured.");
        }
        LivekitWebhook.WebhookEvent event;
        try {
            WebhookReceiver receiver = new WebhookReceiver(properties.getMedia().getApiKey(), properties.getMedia().getApiSecret());
            event = receiver.receive(body, authorization);
        } catch (Exception exception) {
            log.info("livekit_webhook_rejected");
            throw new ApiException(HttpStatus.UNAUTHORIZED, "WEBHOOK_REJECTED", "The webhook signature was rejected.");
        }
        if (!fresh(event.getCreatedAt(), clock.instant())) {
            log.info("livekit_webhook_stale");
            throw new ApiException(HttpStatus.BAD_REQUEST, "WEBHOOK_STALE", "The webhook event is too old.");
        }
        if (!firstDelivery(event.getId())) {
            return ResponseEntity.noContent().build();
        }
        String type = event.getEvent();
        String room = event.hasRoom() ? event.getRoom().getName() : "";
        String identity = event.hasParticipant() ? event.getParticipant().getIdentity() : "";
        if ("track_published".equals(type)) {
            streams.onTrackPublished(room, identity);
        } else if ("participant_left".equals(type)) {
            streams.onBroadcasterLeft(room, identity);
        } else if ("room_finished".equals(type) && room.startsWith("r_")) {
            rooms.close(room, "provider_finished");
        } else if ("room_finished".equals(type) && room.startsWith("s_")) {
            streams.endByOperator(room);
        }
        return ResponseEntity.noContent().build();
    }

    static boolean fresh(long createdAtSeconds, Instant now) {
        if (createdAtSeconds <= 0) {
            return false;
        }
        Instant created = Instant.ofEpochSecond(createdAtSeconds);
        return !created.isBefore(now.minus(MAX_AGE)) && !created.isAfter(now.plus(MAX_AGE));
    }

    private boolean firstDelivery(String eventId) {
        if (eventId == null || eventId.isBlank()) {
            return false;
        }
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent("webhook:livekit:" + eventId, "1", DEDUPE_TTL));
    }
}
