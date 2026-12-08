package com.strangerspace.messaging;

import com.strangerspace.common.ApiException;
import com.strangerspace.common.Ids;
import com.strangerspace.common.TextSanitizer;
import com.strangerspace.config.AppProperties;
import com.strangerspace.moderation.BlockService;
import com.strangerspace.moderation.RateLimiter;
import com.strangerspace.moderation.RestrictionService;
import com.strangerspace.realtime.RealtimeEvent;
import com.strangerspace.realtime.RealtimePublisher;
import com.strangerspace.rooms.RoomService;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Controller;

@Controller
public class ChatController {

    private final RoomService rooms;
    private final RealtimePublisher realtime;
    private final RateLimiter rateLimiter;
    private final RestrictionService restrictions;
    private final BlockService blocks;
    private final AppProperties properties;
    private final Clock clock;

    public ChatController(
            RoomService rooms,
            RealtimePublisher realtime,
            RateLimiter rateLimiter,
            RestrictionService restrictions,
            BlockService blocks,
            AppProperties properties,
            Clock clock
    ) {
        this.rooms = rooms;
        this.realtime = realtime;
        this.rateLimiter = rateLimiter;
        this.restrictions = restrictions;
        this.blocks = blocks;
        this.properties = properties;
        this.clock = clock;
    }

    @MessageMapping("/chat")
    public void chat(@Payload ChatSend send, Principal principal) {
        if (principal == null || send == null || send.roomId() == null) {
            return;
        }
        try {
            RoomService.ParticipantView member = rooms.requireMember(send.roomId(), principal.getName());
            restrictions.assertCanParticipate(member.participantRef());
            String text = TextSanitizer.plainMessage(send.text(), 500);
            if (text.isBlank() || text.length() > 500) {
                throw new ApiException(org.springframework.http.HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Messages must be 1-500 characters.");
            }
            rateLimiter.hit(member.participantRef(), "chat", properties.getRateLimit().getChatPer10s(), Duration.ofSeconds(10));
            for (String subject : rooms.memberSubjects(send.roomId())) {
                if (blocks.blocked(member.participantRef(), subject)) {
                    throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "BLOCKED", "That message was not sent.");
                }
            }
            realtime.toTopic("/topic/room." + send.roomId() + ".chat", RealtimeEvent.of("chat.message", Map.of(
                    "eventId", Ids.eventId(),
                    "roomId", send.roomId(),
                    "senderName", member.displayName(),
                    "participantRef", member.participantRef(),
                    "text", text,
                    "sentAt", clock.instant().toString()
            )));
        } catch (ApiException exception) {
            realtime.toGuest(principal.getName(), RealtimeEvent.of("chat.delivery_error", Map.of(
                    "code", exception.code(),
                    "message", exception.getMessage()
            )));
        }
    }

    public record ChatSend(String roomId, String text) {
    }
}
