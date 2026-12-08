package com.strangerspace.common;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;

public final class JsonResponses {

    private JsonResponses() {
    }

    public static void write(HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        String details = "{}";
        response.getWriter().write("{\"code\":" + JsonTexts.quote(code)
                + ",\"message\":" + JsonTexts.quote(message)
                + ",\"details\":" + details
                + ",\"correlationId\":" + JsonTexts.quote(CorrelationFilter.current()) + "}");
    }

    public static Map<String, Object> empty() {
        return Map.of();
    }
}
