package com.strangerspace.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ConnectBridgeIntegrationTest {

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    com.strangerspace.moderation.BlockService blocks;

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        IntegrationContainers.register(registry);
        registry.add("app.media.url", () -> "");
        registry.add("app.media.api-key", () -> "");
        registry.add("app.media.api-secret", () -> "");
        registry.add("app.auth.test-login-enabled", () -> "true");
    }

    @BeforeEach
    void operator() throws Exception {
        IntegrationContainers.ensureOperator();
    }

    @Test
    void connectionsRequireSignedInAccount() throws Exception {
        Guest guest = Guest.openUnverified(port);
        HttpResponse<String> adult = guest.post("/api/v1/guest-sessions/current/age", "{\"birthDate\":\"1990-05-01\"}");
        assertEquals(200, adult.statusCode(), adult.body());
        HttpResponse<String> denied = guest.get("/api/v1/connections");
        assertEquals(401, denied.statusCode(), denied.body());
        assertTrue(denied.body().contains("LOGIN_REQUIRED"), denied.body());

        HttpResponse<String> signedIn = guest.post("/api/v1/auth/test-login", "{\"email\":\"guest@example.invalid\",\"displayName\":\"Guest\"}");
        assertEquals(200, signedIn.statusCode(), signedIn.body());
        assertTrue(signedIn.body().contains("\"signedIn\":true"), signedIn.body());
        assertTrue(guest.hasCookie("ss_user"));
        assertEquals(200, guest.get("/api/v1/connections").statusCode());
    }

    @Test
    void mutualConnectCreatesPrivateConnection() throws Exception {
        Guest first = Guest.open(port);
        Guest second = Guest.open(port);
        String room = matchOneToOne(first, second);

        HttpResponse<String> waiting = first.post("/api/v1/rooms/" + room + "/connect-again", "");
        assertEquals(200, waiting.statusCode(), waiting.body());
        assertTrue(waiting.body().contains("\"state\":\"WAITING\""), waiting.body());
        assertFalse(waiting.body().contains("connectionId"), waiting.body());

        HttpResponse<String> idle = second.get("/api/v1/rooms/" + room + "/connect-again");
        assertEquals(200, idle.statusCode(), idle.body());
        assertTrue(idle.body().contains("\"state\":\"IDLE\""), "one-sided interest must stay private: " + idle.body());

        HttpResponse<String> mutual = second.post("/api/v1/rooms/" + room + "/connect-again", "");
        assertEquals(200, mutual.statusCode(), mutual.body());
        assertTrue(mutual.body().contains("\"state\":\"MUTUAL\""), mutual.body());
        String connectionId = extract(mutual.body(), "connectionId");
        assertTrue(connectionId.startsWith("c_"), connectionId);

        HttpResponse<String> listed = first.get("/api/v1/connections");
        assertEquals(200, listed.statusCode(), listed.body());
        assertTrue(listed.body().contains(connectionId), listed.body());
        assertTrue(first.hasCookie("ss_bond"));
        assertTrue(second.hasCookie("ss_bond"));
    }

    @Test
    void oneSidedInterestExpiresPrivatelyAndWithdrawCancels() throws Exception {
        Guest first = Guest.open(port);
        Guest second = Guest.open(port);
        String room = matchOneToOne(first, second);

        assertEquals(200, first.post("/api/v1/rooms/" + room + "/connect-again", "").statusCode());
        HttpResponse<String> other = second.get("/api/v1/rooms/" + room + "/connect-again");
        assertTrue(other.body().contains("\"state\":\"IDLE\""), other.body());

        HttpResponse<String> withdrawn = first.delete("/api/v1/rooms/" + room + "/connect-again");
        assertEquals(200, withdrawn.statusCode(), withdrawn.body());
        assertTrue(withdrawn.body().contains("\"state\":\"WITHDRAWN\""), withdrawn.body());
        assertTrue(second.get("/api/v1/rooms/" + room + "/connect-again").body().contains("\"state\":\"IDLE\""));
    }

    @Test
    void reconnectInviteOpensPairedRoomWhenBothOnline() throws Exception {
        Guest first = Guest.open(port);
        Guest second = Guest.open(port);
        String room = matchOneToOne(first, second);
        String connectionId = mutualConnect(first, second, room);
        first.post("/api/v1/rooms/" + room + "/leave", "");
        second.post("/api/v1/rooms/" + room + "/leave", "");

        HttpResponse<String> invite = first.post("/api/v1/connections/" + connectionId + "/invites", "");
        assertEquals(200, invite.statusCode(), invite.body());
        String inviteId = extract(invite.body(), "id");
        assertTrue(inviteId.startsWith("i_"), inviteId);

        HttpResponse<String> incoming = second.get("/api/v1/connections/invites/incoming");
        assertTrue(incoming.body().contains(inviteId), incoming.body());

        HttpResponse<String> accepted = second.post("/api/v1/connections/invites/" + inviteId + "/accept", "");
        assertEquals(200, accepted.statusCode(), accepted.body());
        assertTrue(accepted.body().contains("\"kind\":\"RECONNECT\""), accepted.body());
        String reconnectRoom = extract(accepted.body(), "roomId");
        assertTrue(reconnectRoom.startsWith("r_"), reconnectRoom);
        assertTrue(first.get("/api/v1/rooms/" + reconnectRoom + "/status").body().contains("\"status\":\"OPEN\""));
    }

    @Test
    void bridgeRoomFriendTokenAdmitsThirdGuest() throws Exception {
        Guest first = Guest.open(port);
        Guest second = Guest.open(port);
        String room = matchOneToOne(first, second);
        String connectionId = mutualConnect(first, second, room);
        first.post("/api/v1/rooms/" + room + "/leave", "");
        second.post("/api/v1/rooms/" + room + "/leave", "");

        HttpResponse<String> requested = first.post("/api/v1/connections/" + connectionId + "/bridge", "");
        assertEquals(200, requested.statusCode(), requested.body());
        assertTrue(requested.body().contains("\"status\":\"PENDING_ACCEPT\""), requested.body());
        String bridgeId = extract(requested.body(), "id");

        HttpResponse<String> opened = second.post("/api/v1/bridges/" + bridgeId + "/accept", "");
        assertEquals(200, opened.statusCode(), opened.body());
        assertTrue(opened.body().contains("\"status\":\"OPEN\""), opened.body());
        String bridgeRoom = extract(opened.body(), "roomId");
        assertTrue(bridgeRoom.startsWith("r_"), bridgeRoom);

        HttpResponse<String> friendInvite = first.post("/api/v1/bridges/" + bridgeId + "/friend-invites", "");
        assertEquals(200, friendInvite.statusCode(), friendInvite.body());
        String token = extract(friendInvite.body(), "token");
        assertFalse(token.isBlank(), friendInvite.body());

        Guest friend = Guest.open(port);
        HttpResponse<String> joined = friend.post("/api/v1/bridges/join", "{\"token\":\"" + token + "\"}");
        assertEquals(200, joined.statusCode(), joined.body());
        assertEquals(bridgeRoom, extract(joined.body(), "roomId"));
        assertTrue(friend.get("/api/v1/rooms/" + bridgeRoom + "/status").body().contains("\"status\":\"OPEN\""));

        HttpResponse<String> reused = Guest.open(port).post("/api/v1/bridges/join", "{\"token\":\"" + token + "\"}");
        assertEquals(409, reused.statusCode(), reused.body());
    }

    @Test
    void blockedConnectionStopsReconnect() throws Exception {
        Guest first = Guest.open(port);
        Guest second = Guest.open(port);
        String room = matchOneToOne(first, second);
        String connectionId = mutualConnect(first, second, room);

        HttpResponse<String> blocked = first.post("/api/v1/connections/" + connectionId + "/block", "");
        assertEquals(200, blocked.statusCode(), blocked.body());
        assertTrue(blocks.blocked(first.subject(), second.subject()));

        HttpResponse<String> listed = first.get("/api/v1/connections");
        assertFalse(listed.body().contains(connectionId), listed.body());

        HttpResponse<String> invite = first.post("/api/v1/connections/" + connectionId + "/invites", "");
        assertEquals(404, invite.statusCode(), invite.body());
    }

    private String mutualConnect(Guest first, Guest second, String room) throws Exception {
        assertEquals(200, first.post("/api/v1/rooms/" + room + "/connect-again", "").statusCode());
        HttpResponse<String> mutual = second.post("/api/v1/rooms/" + room + "/connect-again", "");
        assertEquals(200, mutual.statusCode(), mutual.body());
        assertTrue(mutual.body().contains("\"state\":\"MUTUAL\""), mutual.body());
        return extract(mutual.body(), "connectionId");
    }

    private String matchOneToOne(Guest first, Guest second) throws Exception {
        first.post("/api/v1/matches", "{\"mode\":\"ONE_TO_ONE\",\"language\":\"en\",\"interest\":\"music\"}");
        second.post("/api/v1/matches", "{\"mode\":\"ONE_TO_ONE\",\"language\":\"en\",\"interest\":\"music\"}");
        String room = awaitRoom(first);
        assertEquals(room, awaitRoom(second));
        return room;
    }

    private String awaitRoom(Guest guest) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        while (System.nanoTime() < deadline) {
            HttpResponse<String> current = guest.get("/api/v1/matches/current");
            if (current.body().contains("\"state\":\"MATCHED\"")) {
                return extract(current.body(), "roomId");
            }
            Thread.sleep(100);
        }
        throw new AssertionError("match was not allocated");
    }

    private static String extract(String json, String field) {
        String needle = "\"" + field + "\":\"";
        int start = json.indexOf(needle);
        if (start < 0) {
            return "";
        }
        int from = start + needle.length();
        int end = json.indexOf('"', from);
        return json.substring(from, end);
    }

    static final class Guest {
        final HttpClient http;
        final CookieManager cookies = new CookieManager();
        final int port;
        String csrf;

        Guest(int port) {
            this.port = port;
            this.http = HttpClient.newBuilder().cookieHandler(cookies).build();
        }

        static Guest open(int port) throws Exception {
            Guest guest = openUnverified(port);
            HttpResponse<String> adult = guest.post("/api/v1/guest-sessions/current/age", "{\"birthDate\":\"1990-05-01\"}");
            if (!adult.body().contains("\"age\":\"ADULT\"")) {
                throw new AssertionError(adult.statusCode() + " " + adult.body());
            }
            String email = "user-" + System.nanoTime() + "@example.invalid";
            HttpResponse<String> login = guest.post(
                    "/api/v1/auth/test-login",
                    "{\"email\":\"" + email + "\",\"displayName\":\"Tester\"}"
            );
            if (login.statusCode() != 200 || !login.body().contains("\"signedIn\":true")) {
                throw new AssertionError(login.statusCode() + " " + login.body());
            }
            return guest;
        }

        static Guest openUnverified(int port) throws Exception {
            Guest guest = new Guest(port);
            guest.get("/api/v1/csrf");
            guest.csrf = guest.cookies.getCookieStore().getCookies().stream()
                    .filter(cookie -> "XSRF-TOKEN".equals(cookie.getName()))
                    .map(java.net.HttpCookie::getValue)
                    .findFirst()
                    .orElseThrow();
            HttpResponse<String> created = guest.post("/api/v1/guest-sessions", "");
            if (created.statusCode() != 201) {
                throw new AssertionError(created.statusCode() + " " + created.body());
            }
            return guest;
        }

        boolean hasCookie(String name) {
            return cookies.getCookieStore().getCookies().stream().anyMatch(cookie -> name.equals(cookie.getName()));
        }

        String subject() throws Exception {
            return extract(get("/api/v1/guest-sessions/current").body(), "subjectRef");
        }

        HttpResponse<String> get(String path) throws Exception {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build();
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String path, String body) throws Exception {
            return send("POST", path, body);
        }

        HttpResponse<String> delete(String path) throws Exception {
            return send("DELETE", path, "");
        }

        private HttpResponse<String> send(String method, String path, String body) throws Exception {
            String token = cookies.getCookieStore().getCookies().stream()
                    .filter(cookie -> "XSRF-TOKEN".equals(cookie.getName()))
                    .map(java.net.HttpCookie::getValue)
                    .reduce((first, second) -> second)
                    .orElse(csrf);
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", token);
            if ("DELETE".equals(method)) {
                builder.method("DELETE", HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
            } else {
                builder.POST(HttpRequest.BodyPublishers.ofString(body == null ? "{}" : body));
            }
            return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
