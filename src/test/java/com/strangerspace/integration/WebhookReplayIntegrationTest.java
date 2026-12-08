package com.strangerspace.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.protobuf.util.JsonFormat;
import io.livekit.server.AccessToken;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import livekit.LivekitModels;
import livekit.LivekitWebhook;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WebhookReplayIntegrationTest {

    static final String KEY = "test-key";
    static final String SECRET = "test-secret-that-is-long-enough-for-hmac-256";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        IntegrationContainers.register(registry);
        registry.add("app.media.url", () -> "ws://127.0.0.1:1");
        registry.add("app.media.api-key", () -> KEY);
        registry.add("app.media.api-secret", () -> SECRET);
    }

    @LocalServerPort
    int port;

    final HttpClient http = HttpClient.newHttpClient();

    @Test
    void replayedEventIsAcceptedButNotProcessedTwice() throws Exception {
        String body = event("EV_replay_1", Instant.now().getEpochSecond(), "s_" + "e".repeat(32));
        HttpResponse<String> first = post(body, sign(body, SECRET));
        assertEquals(404, first.statusCode(), "first delivery is processed, and the stream does not exist");
        HttpResponse<String> replay = post(body, sign(body, SECRET));
        assertEquals(204, replay.statusCode(), "the same event id is skipped");
    }

    @Test
    void staleEventIsRejected() throws Exception {
        String body = event("EV_stale_1", Instant.now().minusSeconds(600).getEpochSecond(), "s_" + "f".repeat(32));
        HttpResponse<String> response = post(body, sign(body, SECRET));
        assertEquals(400, response.statusCode(), response.body());
    }

    @Test
    void forgedSignatureIsRejected() throws Exception {
        String body = event("EV_forged_1", Instant.now().getEpochSecond(), "s_" + "a".repeat(32));
        HttpResponse<String> response = post(body, sign(body, "another-secret-that-is-long-enough-for-hmac"));
        assertEquals(401, response.statusCode());
    }

    private HttpResponse<String> post(String body, String authorization) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/media/webhooks/livekit"))
                .header("Content-Type", "application/webhook+json")
                .header("Authorization", authorization)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static String event(String id, long createdAt, String room) throws Exception {
        LivekitWebhook.WebhookEvent event = LivekitWebhook.WebhookEvent.newBuilder()
                .setEvent("room_finished")
                .setId(id)
                .setCreatedAt(createdAt)
                .setRoom(LivekitModels.Room.newBuilder().setName(room).build())
                .build();
        return JsonFormat.printer().print(event);
    }

    private static String sign(String body, String secret) throws Exception {
        AccessToken token = new AccessToken(KEY, secret);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8));
        token.setSha256(Base64.getEncoder().encodeToString(digest));
        return token.toJwt();
    }
}
