package com.strangerspace.realtime;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Nondurable Redis pub/sub fanout. Payloads are delivered and discarded.
 * They are not written to a list, stream, or database.
 */
@Component
public class RealtimePublisher implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(RealtimePublisher.class);
    static final String CHANNEL = "rt:events";
    private final StringRedisTemplate redis;
    private final SimpMessagingTemplate messaging;
    private final ObjectMapper mapper = JsonMapper.builder().build();

    public RealtimePublisher(StringRedisTemplate redis, SimpMessagingTemplate messaging, RedisMessageListenerContainer container) {
        this.redis = redis;
        this.messaging = messaging;
        container.addMessageListener(this, new ChannelTopic(CHANNEL));
    }

    public void toGuest(String guestId, RealtimeEvent event) {
        publish("user", guestId, event);
    }

    public void toTopic(String destination, RealtimeEvent event) {
        publish("topic", destination, event);
    }

    private void publish(String kind, String target, RealtimeEvent event) {
        try {
            String payload = mapper.writeValueAsString(Map.of(
                    "kind", kind,
                    "target", target,
                    "event", event
            ));
            redis.convertAndSend(CHANNEL, payload);
        } catch (RuntimeException exception) {
            log.warn("realtime_publish_failed type={}", event.type());
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            Map<?, ?> envelope = mapper.readValue(message.getBody(), Map.class);
            String kind = String.valueOf(envelope.get("kind"));
            String target = String.valueOf(envelope.get("target"));
            Object event = envelope.get("event");
            if ("user".equals(kind)) {
                messaging.convertAndSendToUser(target, "/queue/events", event);
            } else if ("topic".equals(kind)) {
                messaging.convertAndSend(target, event);
            }
        } catch (RuntimeException exception) {
            log.warn("realtime_delivery_failed");
        }
    }
}
