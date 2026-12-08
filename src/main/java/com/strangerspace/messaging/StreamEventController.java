package com.strangerspace.messaging;

import com.strangerspace.common.ApiException;
import com.strangerspace.guest.GuestSession;
import com.strangerspace.guest.GuestSessionService;
import com.strangerspace.realtime.RealtimeEvent;
import com.strangerspace.realtime.RealtimePublisher;
import com.strangerspace.streaming.StreamService;
import java.security.Principal;
import java.util.Map;
import java.util.function.Consumer;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Controller;

@Controller
public class StreamEventController {

    private final StreamService streams;
    private final GuestSessionService sessions;
    private final RealtimePublisher realtime;

    public StreamEventController(StreamService streams, GuestSessionService sessions, RealtimePublisher realtime) {
        this.streams = streams;
        this.sessions = sessions;
        this.realtime = realtime;
    }

    @MessageMapping("/stream.comment")
    public void comment(@Payload CommentSend send, Principal principal) {
        act(principal, guest -> streams.comment(guest, send.streamId(), send.text()));
    }

    @MessageMapping("/stream.reaction")
    public void reaction(@Payload ReactionSend send, Principal principal) {
        act(principal, guest -> streams.reaction(guest, send.streamId(), send.emoji()));
    }

    @MessageMapping("/stream.comment.remove")
    public void remove(@Payload RemoveSend send, Principal principal) {
        act(principal, guest -> streams.removeComment(guest, send.streamId(), send.eventId()));
    }

    private void act(Principal principal, Consumer<GuestSession> action) {
        if (principal == null) {
            return;
        }
        try {
            GuestSession guest = sessions.lookup(principal.getName()).orElseThrow(() ->
                    new ApiException(org.springframework.http.HttpStatus.UNAUTHORIZED, "GUEST_EXPIRED", "This guest session has expired."));
            action.accept(guest);
        } catch (ApiException exception) {
            realtime.toGuest(principal.getName(), RealtimeEvent.of("chat.delivery_error", Map.of(
                    "code", exception.code(),
                    "message", exception.getMessage()
            )));
        }
    }

    public record CommentSend(String streamId, String text) {
    }

    public record ReactionSend(String streamId, String emoji) {
    }

    public record RemoveSend(String streamId, String eventId) {
    }
}
