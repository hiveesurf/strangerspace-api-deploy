package com.strangerspace.realtime;

import com.strangerspace.config.AppProperties;
import com.strangerspace.guest.GuestSession;
import com.strangerspace.guest.GuestSessionService;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

public class GuestHandshakeInterceptor implements HandshakeInterceptor {

    private final GuestSessionService sessions;
    private final AppProperties properties;

    public GuestHandshakeInterceptor(GuestSessionService sessions, AppProperties properties) {
        this.sessions = sessions;
        this.properties = properties;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler wsHandler, Map<String, Object> attributes) {
        String origin = request.getHeaders().getOrigin();
        if (origin != null && !properties.originList().contains(origin)) {
            return false;
        }
        String ticket = UriComponentsBuilder.fromUri(request.getURI()).build().getQueryParams().getFirst("ticket");
        if (ticket != null) {
            var session = sessions.redeemSocketTicket(URLDecoder.decode(ticket, StandardCharsets.UTF_8));
            session.ifPresent(guest -> attributes.put("guest", guest));
            return session.isPresent();
        }
        List<String> cookies = request.getHeaders().get(HttpHeaders.COOKIE);
        if (cookies == null) {
            return false;
        }
        String name = properties.getGuest().getCookieName();
        for (String header : cookies) {
            for (String part : header.split(";")) {
                String[] pair = part.trim().split("=", 2);
                if (pair.length == 2 && name.equals(pair[0])) {
                    String value = URLDecoder.decode(pair[1], StandardCharsets.UTF_8);
                    var session = sessions.authenticate(value);
                    if (session.isPresent()) {
                        GuestSession guest = session.get();
                        attributes.put("guest", guest);
                        return true;
                    }
                }
            }
        }
        return false;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler wsHandler, Exception exception) {
    }
}
