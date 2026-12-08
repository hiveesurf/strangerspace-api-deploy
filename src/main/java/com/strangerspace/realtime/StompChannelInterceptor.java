package com.strangerspace.realtime;

import com.strangerspace.common.ApiException;
import com.strangerspace.config.AppProperties;
import com.strangerspace.moderation.RateLimiter;
import com.strangerspace.rooms.RoomService;
import com.strangerspace.streaming.StreamService;
import java.security.Principal;
import java.time.Duration;
import java.util.Map;
import org.springframework.context.annotation.Lazy;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;

@Component
public class StompChannelInterceptor implements ChannelInterceptor {

    private final RoomService rooms;
    private final StreamService streams;
    private final SocketLimiter sockets;
    private final RateLimiter rateLimiter;
    private final RealtimePublisher realtime;
    private final AppProperties properties;

    public StompChannelInterceptor(
            @Lazy RoomService rooms,
            @Lazy StreamService streams,
            SocketLimiter sockets,
            RateLimiter rateLimiter,
            @Lazy RealtimePublisher realtime,
            AppProperties properties
    ) {
        this.rooms = rooms;
        this.streams = streams;
        this.sockets = sockets;
        this.rateLimiter = rateLimiter;
        this.realtime = realtime;
        this.properties = properties;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }
        Principal user = accessor.getUser();
        StompCommand command = accessor.getCommand();
        if (command == StompCommand.CONNECT || command == StompCommand.SEND || command == StompCommand.SUBSCRIBE) {
            if (user == null) {
                throw new IllegalArgumentException("unauthorized");
            }
        }
        if (command == StompCommand.CONNECT && !sockets.claim(user.getName(), accessor.getSessionId())) {
            throw new IllegalArgumentException("too_many_connections");
        }
        if (command == StompCommand.DISCONNECT && user != null && accessor.getSessionId() != null) {
            sockets.release(user.getName(), accessor.getSessionId());
        }
        if (command == StompCommand.SEND && !allowSend(user.getName())) {
            return null;
        }
        if (command == StompCommand.SUBSCRIBE) {
            String destination = accessor.getDestination() == null ? "" : accessor.getDestination();
            String guestId = user.getName();
            if (destination.startsWith("/topic/room.")) {
                String roomId = destination.substring("/topic/room.".length()).split("\\.")[0];
                if (!rooms.isMember(roomId, guestId)) {
                    throw new IllegalArgumentException("forbidden");
                }
            } else if (destination.startsWith("/topic/stream.")) {
                String streamId = destination.substring("/topic/stream.".length()).split("\\.")[0];
                if (!streams.isAudience(streamId, guestId)) {
                    throw new IllegalArgumentException("forbidden");
                }
            } else if (!destination.startsWith("/user/")) {
                throw new IllegalArgumentException("forbidden");
            }
        }
        return message;
    }

    /**
     * Drops the frame instead of erroring so a chatty client is slowed down, not disconnected.
     */
    private boolean allowSend(String guestId) {
        try {
            rateLimiter.hit("ws:" + guestId, "stomp-send", properties.getRateLimit().getStompSendPer10s(), Duration.ofSeconds(10));
            return true;
        } catch (ApiException limited) {
            realtime.toGuest(guestId, RealtimeEvent.of("chat.delivery_error", Map.of(
                    "code", "RATE_LIMITED",
                    "message", "You are sending too fast. Wait a moment."
            )));
            return false;
        }
    }
}
