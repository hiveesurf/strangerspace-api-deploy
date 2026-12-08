package com.strangerspace.config;

import com.strangerspace.guest.GuestSession;
import com.strangerspace.guest.GuestSessionService;
import com.strangerspace.realtime.GuestHandshakeInterceptor;
import com.strangerspace.realtime.StompChannelInterceptor;
import java.security.Principal;
import java.util.Map;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.server.support.DefaultHandshakeHandler;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final GuestSessionService sessions;
    private final AppProperties properties;
    private final StompChannelInterceptor stompChannelInterceptor;

    public WebSocketConfig(GuestSessionService sessions, AppProperties properties, StompChannelInterceptor stompChannelInterceptor) {
        this.sessions = sessions;
        this.properties = properties;
        this.stompChannelInterceptor = stompChannelInterceptor;
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.setApplicationDestinationPrefixes("/app");
        registry.enableSimpleBroker("/topic", "/queue");
        registry.setUserDestinationPrefix("/user");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                .setAllowedOrigins(properties.originList().toArray(String[]::new))
                .setHandshakeHandler(new DefaultHandshakeHandler() {
                    @Override
                    protected Principal determineUser(ServerHttpRequest request, WebSocketHandler wsHandler, Map<String, Object> attributes) {
                        Object guest = attributes.get("guest");
                        if (guest instanceof GuestSession session) {
                            return () -> session.guestId();
                        }
                        return null;
                    }
                })
                .addInterceptors(new GuestHandshakeInterceptor(sessions, properties));
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(stompChannelInterceptor);
    }

    @Override
    public void configureWebSocketTransport(org.springframework.web.socket.config.annotation.WebSocketTransportRegistration registration) {
        registration.setMessageSizeLimit(8 * 1024);
        registration.setSendBufferSizeLimit(64 * 1024);
        registration.setSendTimeLimit(10_000);
    }

}
