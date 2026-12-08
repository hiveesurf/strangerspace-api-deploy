package com.strangerspace.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import com.strangerspace.streaming.StreamService;
import com.strangerspace.voice.VoiceRoomService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PlatformIntegrationTest {

    static final PostgreSQLContainer POSTGRES = IntegrationContainers.POSTGRES;

    @Autowired
    StreamService streams;

    @Autowired
    VoiceRoomService voiceRooms;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    com.strangerspace.moderation.BlockService blocks;

    @Autowired
    com.strangerspace.moderation.RestrictionService restrictions;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        IntegrationContainers.register(registry);
        registry.add("app.media.url", () -> "");
        registry.add("app.media.api-key", () -> "");
        registry.add("app.media.api-secret", () -> "");
    }

    @LocalServerPort
    int port;

    @BeforeEach
    void operator() throws Exception {
        IntegrationContainers.ensureOperator();
    }

    @Test
    void guestMatchReportAndAdminBoundaries() throws Exception {
        Guest first = Guest.open(port);
        Guest second = Guest.open(port);
        first.post("/api/v1/matches", "{\"mode\":\"ONE_TO_ONE\",\"language\":\"en\",\"interest\":\"music\"}");
        second.post("/api/v1/matches", "{\"mode\":\"ONE_TO_ONE\",\"language\":\"en\",\"interest\":\"music\"}");
        String room = awaitRoom(first);
        String otherRoom = awaitRoom(second);
        assertEquals(room, otherRoom);

        HttpResponse<String> token = first.post("/api/v1/rooms/" + room + "/join-token", "");
        assertEquals(503, token.statusCode(), token.body());
        assertTrue(token.body().contains("MEDIA_NOT_CONFIGURED"));
        assertFalse(token.body().contains("eyJ"));

        HttpResponse<String> missing = first.post("/api/v1/rooms/r_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa/join-token", "");
        assertEquals(404, missing.statusCode());

        HttpResponse<String> status = first.get("/api/v1/rooms/" + room + "/status");
        String target = otherParticipant(status.body());
        assertFalse(target.isBlank());
        HttpResponse<String> report = first.post("/api/v1/reports",
                "{\"participantRef\":\"" + target + "\",\"reasonCode\":\"HARASSMENT\",\"reportType\":\"CALL\",\"roomId\":\"" + room + "\",\"text\":\"secret transcript should not persist\"}");
        assertEquals(200, report.statusCode());
        assertFalse(storedReportText().contains("secret transcript"));

        HttpResponse<String> adminDenied = first.get("/api/v1/admin/overview");
        assertEquals(403, adminDenied.statusCode());
        assertFalse(first.hasCookie("SS_ADMIN"), "guest requests must not create an HTTP session");

        Guest operator = Guest.open(port);
        HttpResponse<String> login = operator.post("/api/v1/admin/session",
                "{\"username\":\"operator\",\"password\":\"local-admin-pass\"}");
        assertEquals(200, login.statusCode());
        assertTrue(operator.hasCookie("SS_ADMIN"));
        assertFalse(redis.keys("strangerspace:session:sessions:*").isEmpty(), "operator sessions must be shared through Redis");
        HttpResponse<String> queue = operator.get("/api/v1/admin/reports?status=OPEN");
        assertEquals(200, queue.statusCode());
        assertTrue(queue.body().contains("HARASSMENT"));
        assertFalse(queue.body().contains("secret transcript"));
    }

    @Test
    void ageGateLocksMinorsAndSafetySignalsOutliveTheGuestCookie() throws Exception {
        try {
            Guest unverified = Guest.openUnverified(port);
            String token = unverified.xsrf();
            unverified.get("/api/v1/guest-sessions/current");
            unverified.post("/api/v1/guest-sessions/current/presence", "");
            assertEquals(token, unverified.xsrf(), "guest requests must not rotate the CSRF token under concurrent calls");
            assertTrue(unverified.get("/api/v1/guest-sessions/current").body().contains("\"age\":\"REQUIRED\""));
            HttpResponse<String> blocked = unverified.post("/api/v1/matches", "{\"mode\":\"ONE_TO_ONE\"}");
            assertEquals(403, blocked.statusCode());
            assertTrue(blocked.body().contains("AGE_REQUIRED"), blocked.body());

            Guest minor = Guest.openUnverified(port);
            String locked = minor.post("/api/v1/guest-sessions/current/age", "{\"birthDate\":\"" + java.time.LocalDate.now().minusYears(15) + "\"}").body();
            assertTrue(locked.contains("\"age\":\"LOCKED\""), locked);
            minor.newSession();
            assertTrue(minor.get("/api/v1/guest-sessions/current").body().contains("\"age\":\"LOCKED\""), "a new cookie keeps the device locked");
            assertTrue(minor.post("/api/v1/matches", "{\"mode\":\"ONE_TO_ONE\"}").body().contains("AGE_LOCKED"));
            assertTrue(minor.post("/api/v1/guest-sessions/current/age", "{\"birthDate\":\"1990-01-01\"}").body().contains("\"age\":\"LOCKED\""),
                    "a locked browser cannot simply retry with an adult date");
            assertTrue(Guest.openUnverified(port).get("/api/v1/guest-sessions/current").body().contains("\"age\":\"LOCKED\""),
                    "a brand-new browser on the same network waits out the short network lock");
            redis.delete(redis.keys("age:lock:net:*"));

            Guest blocker = Guest.open(port);
            Guest pest = Guest.open(port);
            String pestBefore = pest.subject();
            assertEquals(200, blocker.post("/api/v1/blocks", "{\"participantRef\":\"" + pestBefore + "\"}").statusCode());
            pest.newSession();
            assertTrue(pest.get("/api/v1/guest-sessions/current").body().contains("\"age\":\"ADULT\""), "an adult device is remembered");
            assertTrue(blocks.blocked(blocker.subject(), pest.subject()), "the block follows the device to the new session");

            restrictions.apply(pest.subject(), com.strangerspace.moderation.ActionType.TEMPORARY_RESTRICTION, "HARASSMENT",
                    Duration.ofHours(1), null, "operator", "");
            pest.newSession();
            HttpResponse<String> restricted = pest.post("/api/v1/matches", "{\"mode\":\"ONE_TO_ONE\"}");
            assertEquals(403, restricted.statusCode());
            assertTrue(restricted.body().contains("RESTRICTED"), restricted.body());
        } finally {
            redis.delete(redis.keys("age:lock:*"));
            redis.delete(redis.keys("ban:dev:*"));
            redis.delete(redis.keys("block:dev:*"));
        }
    }

    @Test
    void operatorSignInIsThrottledAfterRepeatedFailures() throws Exception {
        Guest attacker = Guest.open(port);
        try {
            for (int i = 0; i < 5; i++) {
                HttpResponse<String> wrong = attacker.post("/api/v1/admin/session",
                        "{\"username\":\"operator\",\"password\":\"wrong-password-" + i + "\"}");
                assertEquals(401, wrong.statusCode());
                assertTrue(wrong.body().contains("INVALID_CREDENTIALS"));
            }
            HttpResponse<String> locked = attacker.post("/api/v1/admin/session",
                    "{\"username\":\"operator\",\"password\":\"local-admin-pass\"}");
            assertEquals(429, locked.statusCode());
            assertTrue(locked.body().contains("LOGIN_THROTTLED"));
            assertFalse(attacker.hasCookie("SS_ADMIN"));

            HttpResponse<String> unknownUser = attacker.post("/api/v1/admin/session",
                    "{\"username\":\"nobody-" + System.nanoTime() + "\",\"password\":\"whatever-password\"}");
            assertEquals(401, unknownUser.statusCode());
            assertTrue(unknownUser.body().contains("INVALID_CREDENTIALS"));
        } finally {
            redis.delete(redis.keys("admin:login:fail:*"));
        }
    }

    @Test
    void concurrentGuestsAreNotReservedTwice() throws Exception {
        int guests = 6;
        ExecutorService pool = Executors.newFixedThreadPool(guests);
        List<Callable<String>> tasks = new ArrayList<>();
        for (int i = 0; i < guests; i++) {
            tasks.add(() -> {
                Guest guest = Guest.open(port);
                guest.post("/api/v1/matches", "{\"mode\":\"ONE_TO_ONE\",\"language\":\"\",\"interest\":\"\"}");
                return awaitRoom(guest);
            });
        }
        List<Future<String>> futures = pool.invokeAll(tasks);
        List<String> rooms = new ArrayList<>();
        for (Future<String> future : futures) {
            rooms.add(future.get());
        }
        pool.shutdown();
        assertEquals(guests, rooms.size());
        Set<String> unique = new HashSet<>(rooms);
        assertEquals(guests / 2, unique.size());
        for (String room : unique) {
            assertEquals(2, rooms.stream().filter(room::equals).count());
        }
    }

    @Test
    void thousandSeatCapHoldsUnderConcurrentJoins() throws Exception {
        String streamId = "s_" + "c".repeat(32);
        redis.delete("stream:viewers:" + streamId);
        int attempts = 1100;
        AtomicInteger admitted = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(32);
        List<Callable<Void>> tasks = new ArrayList<>();
        for (int i = 0; i < attempts; i++) {
            String guestId = "g_load_" + i;
            tasks.add(() -> {
                if (streams.claimSeat(streamId, guestId)) {
                    admitted.incrementAndGet();
                }
                return null;
            });
        }
        for (Future<Void> future : pool.invokeAll(tasks)) {
            future.get();
        }
        pool.shutdown();
        assertEquals(1000, admitted.get());
        assertEquals(1000L, redis.opsForZSet().size("stream:viewers:" + streamId));
        assertTrue(streams.claimSeat(streamId, "g_load_0"), "a seated viewer can rejoin when the stream is full");
    }

    @Test
    void streamRoomSizeCapsViewersAndBlocksASecondLive() throws Exception {
        Guest host = Guest.open(port);
        HttpResponse<String> created = host.post("/api/v1/streams",
                "{\"title\":\"Desk chat\",\"category\":\"general\",\"language\":\"en\",\"acknowledgedAdult\":true,\"acceptedGuidelines\":true,\"maxViewers\":3}");
        assertEquals(200, created.statusCode(), created.body());
        assertTrue(created.body().contains("\"maxViewers\":3"), created.body());
        String streamId = extract(created.body(), "streamId");

        HttpResponse<String> again = host.post("/api/v1/streams",
                "{\"title\":\"Second desk\",\"category\":\"general\",\"language\":\"en\",\"acknowledgedAdult\":true,\"acceptedGuidelines\":true,\"maxViewers\":1}");
        assertEquals(409, again.statusCode(), again.body());
        assertTrue(again.body().contains("STREAM_ALREADY_LIVE"), again.body());

        HttpResponse<String> badSize = Guest.open(port).post("/api/v1/streams",
                "{\"title\":\"Bad size\",\"category\":\"general\",\"language\":\"en\",\"acknowledgedAdult\":true,\"acceptedGuidelines\":true,\"maxViewers\":7}");
        assertEquals(400, badSize.statusCode(), badSize.body());

        redis.opsForHash().put("stream:" + streamId, "maxViewers", "3");
        redis.delete("stream:viewers:" + streamId);
        assertTrue(streams.claimSeat(streamId, "g_a"));
        assertTrue(streams.claimSeat(streamId, "g_b"));
        assertTrue(streams.claimSeat(streamId, "g_c"));
        assertFalse(streams.claimSeat(streamId, "g_d"), "a fourth viewer must be rejected");
        assertTrue(streams.claimSeat(streamId, "g_a"), "a seated viewer can rejoin");
    }

    @Test
    void voiceRoomCreateCapsMembersAndEndsWhenEmpty() throws Exception {
        Guest host = Guest.open(port);
        HttpResponse<String> created = host.post("/api/v1/voice-rooms",
                "{\"topic\":\"Late night chat\",\"category\":\"general\",\"language\":\"en\",\"acknowledgedAdult\":true,\"acceptedGuidelines\":true,\"maxParticipants\":2}");
        assertEquals(200, created.statusCode(), created.body());
        assertTrue(created.body().contains("\"maxParticipants\":2"), created.body());
        assertTrue(created.body().contains("\"participants\":1"), created.body());
        String roomId = extract(created.body(), "roomId");
        assertTrue(roomId.startsWith("v_"), roomId);

        Set<String> seated = redis.opsForZSet().range("voice:members:" + roomId, 0, -1);
        assertEquals(1, seated == null ? 0 : seated.size());
        String hostGuestId = seated.iterator().next();

        HttpResponse<String> listed = Guest.open(port).get("/api/v1/voice-rooms");
        assertEquals(200, listed.statusCode(), listed.body());
        assertTrue(listed.body().contains("Late night chat"), listed.body());

        HttpResponse<String> badSize = Guest.open(port).post("/api/v1/voice-rooms",
                "{\"topic\":\"Too big\",\"category\":\"general\",\"language\":\"en\",\"acknowledgedAdult\":true,\"acceptedGuidelines\":true,\"maxParticipants\":5}");
        assertEquals(400, badSize.statusCode(), badSize.body());

        HttpResponse<String> again = host.post("/api/v1/voice-rooms",
                "{\"topic\":\"Second room\",\"category\":\"general\",\"language\":\"en\",\"acknowledgedAdult\":true,\"acceptedGuidelines\":true,\"maxParticipants\":4}");
        assertEquals(409, again.statusCode(), again.body());
        assertTrue(again.body().contains("VOICE_ALREADY_IN"), again.body());

        assertTrue(voiceRooms.claimSeat(roomId, "g_voice_b"));
        assertFalse(voiceRooms.claimSeat(roomId, "g_voice_c"), "a third member must be rejected at cap 2");
        assertTrue(voiceRooms.claimSeat(roomId, hostGuestId), "creator can rejoin their seat");

        HttpResponse<String> leave = host.post("/api/v1/voice-rooms/" + roomId + "/leave", "");
        assertEquals(200, leave.statusCode(), leave.body());
        HttpResponse<String> stillOpen = Guest.open(port).get("/api/v1/voice-rooms/" + roomId);
        assertEquals(200, stillOpen.statusCode(), stillOpen.body());
        assertTrue(stillOpen.body().contains("\"status\":\"OPEN\""), stillOpen.body());

        redis.delete("voice:members:" + roomId);
        voiceRooms.sweep();
        HttpResponse<String> ended = Guest.open(port).get("/api/v1/voice-rooms/" + roomId);
        assertEquals(200, ended.statusCode(), ended.body());
        assertTrue(ended.body().contains("\"status\":\"ENDED\""), ended.body());
        HttpResponse<String> after = Guest.open(port).get("/api/v1/voice-rooms");
        assertFalse(after.body().contains("Late night chat"), after.body());
    }

    @Test
    void reactionsAreBatchedIntoOneTotal() {
        String streamId = "s_" + "d".repeat(32);
        for (int i = 0; i < 50; i++) {
            redis.opsForHash().increment("stream:reactions:" + streamId, "🔥", 1);
        }
        redis.opsForSet().add("stream:reactions-dirty", streamId);
        streams.flushReactions();
        assertFalse(redis.hasKey("stream:reactions:" + streamId));
        assertFalse(Boolean.TRUE.equals(redis.opsForSet().isMember("stream:reactions-dirty", streamId)));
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

    private String storedReportText() throws Exception {
        try (Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             ResultSet columns = connection.getMetaData().getColumns(null, "public", "abuse_reports", null)) {
            while (columns.next()) {
                String name = columns.getString("COLUMN_NAME");
                assertFalse(name.contains("message") || name.contains("transcript") || name.contains("chat"));
            }
        }
        StringBuilder dump = new StringBuilder();
        try (Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             ResultSet rows = connection.createStatement().executeQuery("select * from abuse_reports")) {
            int columns = rows.getMetaData().getColumnCount();
            while (rows.next()) {
                for (int i = 1; i <= columns; i++) {
                    dump.append(rows.getString(i)).append('\n');
                }
            }
        }
        return dump.toString();
    }

    private static String otherParticipant(String json) {
        for (String part : json.split("\\{")) {
            if (part.contains("\"self\":false")) {
                return extract(part, "participantRef");
            }
        }
        return "";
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
            return guest;
        }

        /** A fresh guest session in the same browser: the device cookie survives, the guest cookie does not. */
        void newSession() throws Exception {
            cookies.getCookieStore().getCookies().stream()
                    .filter(cookie -> "ss_guest".equals(cookie.getName()))
                    .toList()
                    .forEach(cookie -> cookies.getCookieStore().remove(null, cookie));
            HttpResponse<String> created = post("/api/v1/guest-sessions", "");
            if (created.statusCode() != 201) {
                throw new AssertionError(created.statusCode() + " " + created.body());
            }
        }

        String xsrf() {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(cookie -> "XSRF-TOKEN".equals(cookie.getName()) && !cookie.getValue().isEmpty())
                    .map(java.net.HttpCookie::getValue)
                    .reduce((first, second) -> second)
                    .orElse("");
        }

        String subject() throws Exception {
            return extract(get("/api/v1/guest-sessions/current").body(), "subjectRef");
        }

        static Guest openUnverified(int port) throws Exception {
            Guest guest = new Guest(port);
            guest.get("/api/v1/csrf");
            guest.csrf = guest.cookies.getCookieStore().getCookies().stream()
                    .filter(cookie -> "XSRF-TOKEN".equals(cookie.getName()))
                    .map(cookie -> cookie.getValue())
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

        HttpResponse<String> get(String path) throws Exception {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build();
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String path, String body) throws Exception {
            String token = cookies.getCookieStore().getCookies().stream()
                    .filter(cookie -> "XSRF-TOKEN".equals(cookie.getName()))
                    .map(java.net.HttpCookie::getValue)
                    .reduce((first, second) -> second)
                    .orElse(csrf);
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", token)
                    .POST(HttpRequest.BodyPublishers.ofString(body == null ? "{}" : body))
                    .build();
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }
}
