package com.strangerspace.streaming;

import com.strangerspace.common.ApiException;
import com.strangerspace.config.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Cloudflare Turnstile verification. Tokens are single use, so the browser fetches a fresh one per protected call.
 */
@Component
public class BotCheck {

    public static final String HEADER = "X-Bot-Token";
    private static final Logger log = LoggerFactory.getLogger(BotCheck.class);

    private final AppProperties properties;
    private final HttpClient http;
    private final ObjectMapper mapper = JsonMapper.builder().build();

    public BotCheck(AppProperties properties) {
        this.properties = properties;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    public void assertAllowed(String action) {
        if (!properties.getFeatures().isBotProtectionEnabled()) {
            return;
        }
        AppProperties.Bot bot = properties.getBot();
        if (bot.getTurnstileSecret() == null || bot.getTurnstileSecret().isBlank()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "BOT_PROTECTION_UNAVAILABLE",
                    "Bot protection is enabled, but no provider is configured for " + action + ".");
        }
        HttpServletRequest request = currentRequest();
        String token = request == null ? null : request.getHeader(HEADER);
        if (token == null || token.isBlank() || token.length() > 2048) {
            throw rejected();
        }
        if (!verify(token, request.getRemoteAddr(), action)) {
            throw rejected();
        }
    }

    boolean verify(String token, String remoteIp, String action) {
        AppProperties.Bot bot = properties.getBot();
        String form = "secret=" + encode(bot.getTurnstileSecret())
                + "&response=" + encode(token)
                + (remoteIp == null ? "" : "&remoteip=" + encode(remoteIp));
        HttpRequest request = HttpRequest.newBuilder(URI.create(bot.getVerifyUrl()))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.info("bot_check_provider_status status={}", response.statusCode());
                return false;
            }
            Map<?, ?> body = mapper.readValue(response.body(), Map.class);
            if (!Boolean.TRUE.equals(body.get("success"))) {
                return false;
            }
            Object reportedAction = body.get("action");
            return reportedAction == null || action.equals(reportedAction);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception exception) {
            log.info("bot_check_provider_unreachable");
            return false;
        }
    }

    private static ApiException rejected() {
        return new ApiException(HttpStatus.FORBIDDEN, "BOT_CHECK_FAILED", "We could not confirm you are a person. Reload and try again.");
    }

    private static HttpServletRequest currentRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            return attributes.getRequest();
        }
        return null;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
