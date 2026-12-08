package com.strangerspace.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.servlet.ServletRequest;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class EdgeClientIpFilterTest {

    private static final String SECRET = "edge-secret-0123456789abcdef";

    private String seenAddress(EdgeClientIpFilter filter, String secret, String clientIp) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("10.0.0.5");
        if (secret != null) {
            request.addHeader(EdgeClientIpFilter.SECRET_HEADER, secret);
        }
        if (clientIp != null) {
            request.addHeader(EdgeClientIpFilter.CLIENT_IP_HEADER, clientIp);
        }
        AtomicReference<ServletRequest> seen = new AtomicReference<>();
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> seen.set(req));
        return seen.get().getRemoteAddr();
    }

    @Test
    void trustsForwardedAddressOnlyWithMatchingSecret() throws Exception {
        EdgeClientIpFilter filter = new EdgeClientIpFilter(SECRET);
        assertEquals("203.0.113.9", seenAddress(filter, SECRET, "203.0.113.9"));
        assertEquals("2001:db8::1", seenAddress(filter, SECRET, "2001:db8::1"));
        assertEquals("10.0.0.5", seenAddress(filter, "wrong-secret-0123456789abc", "203.0.113.9"));
        assertEquals("10.0.0.5", seenAddress(filter, null, "203.0.113.9"));
        assertEquals("10.0.0.5", seenAddress(filter, SECRET, "example.com"));
    }

    @Test
    void ignoresHeadersWhenNoSecretIsConfigured() throws Exception {
        assertEquals("10.0.0.5", seenAddress(new EdgeClientIpFilter(""), "", "203.0.113.9"));
    }

    @Test
    void validatesAddressLiterals() {
        assertTrue(EdgeClientIpFilter.validIp("8.8.8.8"));
        assertFalse(EdgeClientIpFilter.validIp("256.1.1.1"));
        assertFalse(EdgeClientIpFilter.validIp("evil.example"));
    }
}
