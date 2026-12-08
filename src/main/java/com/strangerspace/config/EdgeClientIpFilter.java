package com.strangerspace.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The web frontend proxies /api through its own server, so the backend would otherwise see the proxy's address
 * for every visitor. The proxy forwards the visitor's address in X-Client-Ip together with a shared secret; the
 * address is used for rate limits and location only when the secret matches, so clients cannot spoof it.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class EdgeClientIpFilter extends OncePerRequestFilter {

    static final String SECRET_HEADER = "X-Edge-Secret";
    static final String CLIENT_IP_HEADER = "X-Client-Ip";
    private static final Pattern IPV4 = Pattern.compile("^(\\d{1,3})(\\.\\d{1,3}){3}$");
    private static final Pattern IPV6 = Pattern.compile("^[0-9A-Fa-f:.]{2,45}$");

    private final byte[] secret;

    public EdgeClientIpFilter(@Value("${app.edge-secret:}") String secret) {
        this.secret = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String presented = request.getHeader(SECRET_HEADER);
        String clientIp = request.getHeader(CLIENT_IP_HEADER);
        if (secret.length >= 16 && presented != null && clientIp != null && validIp(clientIp.trim())
                && MessageDigest.isEqual(secret, presented.getBytes(StandardCharsets.UTF_8))) {
            String address = clientIp.trim();
            chain.doFilter(new HttpServletRequestWrapper(request) {
                @Override
                public String getRemoteAddr() {
                    return address;
                }

                @Override
                public String getRemoteHost() {
                    return address;
                }
            }, response);
            return;
        }
        chain.doFilter(request, response);
    }

    static boolean validIp(String value) {
        if (IPV4.matcher(value).matches()) {
            for (String part : value.split("\\.")) {
                if (Integer.parseInt(part) > 255) {
                    return false;
                }
            }
            return true;
        }
        return value.contains(":") && IPV6.matcher(value).matches();
    }
}
