package com.strangerspace.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.strangerspace.ads.AdService;
import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdsIntegrationTest {

    @Autowired
    AdService ads;

    @Autowired
    StringRedisTemplate redis;

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        String storage = Files.createTempDirectory("ads-test").toString();
        IntegrationContainers.register(registry);
        registry.add("app.ads.geoip-dev-location", () -> "IN/MH/Mumbai");
        registry.add("app.ads.storage-dir", () -> storage);
        registry.add("app.ads.candidate-cache", () -> "0s");
        registry.add("app.maintenance.ad-flush-ms", () -> "600000");
    }

    @BeforeEach
    void operator() throws Exception {
        IntegrationContainers.ensureOperator();
    }

    @Test
    void servesOnlyMatchingCampaignsAndEnforcesRepeatRules() throws Exception {
        Client operator = Client.open(port);
        assertEquals(200, operator.json("POST", "/api/v1/admin/session", "{\"username\":\"operator\",\"password\":\"local-admin-pass\"}").statusCode());

        String india = launch(operator, "India", "\"targetCountries\":[\"IN\"],\"frequencyMode\":\"EVERY_ROTATION\",\"priority\":80");
        String us = launch(operator, "US", "\"targetCountries\":[\"US\"]");
        String session = launch(operator, "Maharashtra once", "\"targetRegions\":[\"IN/MH\"],\"frequencyMode\":\"ONCE_PER_SESSION\",\"priority\":20");
        String daily = launch(operator, "Twice a day", "\"frequencyMode\":\"MAX_PER_DAY\",\"frequencyLimit\":2,\"priority\":10");

        HttpResponse<String> scheduled = operator.json("POST", "/api/v1/admin/ads",
                body("Later", "\"startsAt\":\"" + Instant.now().plusSeconds(3600) + "\""));
        String later = id(scheduled.body());
        operator.raw("/api/v1/admin/ads/" + later + "/image", png());
        HttpResponse<String> started = operator.json("POST", "/api/v1/admin/ads/" + later + "/status", "{\"status\":\"ACTIVE\"}");
        assertTrue(started.body().contains("\"state\":\"SCHEDULED\""), started.body());

        Client visitor = Client.open(port).viewer("device-aaaaaaaaaaaaaaaa", "session-1111111111111111");
        String served = visitor.json("GET", "/api/v1/ads?placement=landing", null).body();
        assertTrue(served.contains(india) && served.contains(session) && served.contains(daily), served);
        assertFalse(served.contains(us), "a US campaign must not reach a visitor in India");
        assertFalse(served.contains(later), "a campaign scheduled for later must not run yet");
        assertTrue(served.indexOf(india) < served.indexOf(session) && served.indexOf(session) < served.indexOf(daily), "priority order");

        assertTrue(visitor.json("POST", "/api/v1/ads/" + session + "/impression", null).body().contains("true"));
        assertFalse(visitor.json("POST", "/api/v1/ads/" + session + "/impression", null).body().contains("true"), "once per session counts once");
        assertFalse(visitor.json("GET", "/api/v1/ads", null).body().contains(session));
        Client newTab = Client.open(port).viewer("device-aaaaaaaaaaaaaaaa", "session-2222222222222222");
        assertTrue(newTab.json("GET", "/api/v1/ads", null).body().contains(session), "a new browser session sees it again");

        assertTrue(visitor.json("POST", "/api/v1/ads/" + daily + "/impression", null).body().contains("true"));
        assertTrue(visitor.json("GET", "/api/v1/ads", null).body().contains("\"remaining\":1"));
        assertTrue(visitor.json("POST", "/api/v1/ads/" + daily + "/impression", null).body().contains("true"));
        assertFalse(visitor.json("POST", "/api/v1/ads/" + daily + "/impression", null).body().contains("true"), "the daily cap holds");
        assertFalse(visitor.json("GET", "/api/v1/ads", null).body().contains(daily));

        for (int i = 0; i < 3; i++) {
            visitor.json("POST", "/api/v1/ads/" + india + "/impression", null);
        }
        visitor.json("POST", "/api/v1/ads/" + india + "/click", null);
        assertEquals(204, visitor.json("POST", "/api/v1/ads/heartbeat", "{\"ids\":[\"" + india + "\"]}").statusCode());

        ads.flush();
        assertTrue(redis.keys("ad:day:" + india + ":*").isEmpty(), "counters move to Postgres on flush");
        String stats = operator.json("GET", "/api/v1/admin/ads/" + india + "/stats", null).body();
        assertTrue(stats.contains("\"impressions\":3,\"clicks\":1"), stats);
        assertTrue(stats.contains("{\"country\":\"IN\",\"impressions\":3,\"clicks\":1}"), stats);
        assertTrue(stats.contains("\"viewingNow\":1"), stats);

        String queue = operator.json("GET", "/api/v1/admin/ads/queue?location=US", null).body();
        assertTrue(queue.contains(us) && !queue.contains(india), queue);
    }

    @Test
    void rejectsUnsafeInputAndKeepsAdminEndpointsPrivate() throws Exception {
        Client operator = Client.open(port);
        operator.json("POST", "/api/v1/admin/session", "{\"username\":\"operator\",\"password\":\"local-admin-pass\"}");
        assertEquals(400, operator.json("POST", "/api/v1/admin/ads", body("Bad link", "\"clickUrl\":\"javascript:alert(1)\"")).statusCode());
        assertEquals(400, operator.json("POST", "/api/v1/admin/ads", body("Plain http", "\"clickUrl\":\"http://example.com\"")).statusCode());
        assertEquals(400, operator.json("POST", "/api/v1/admin/ads", body("Bad country", "\"targetCountries\":[\"XX\"]")).statusCode());

        String draft = id(operator.json("POST", "/api/v1/admin/ads", body("Draft", "")).body());
        assertEquals(409, operator.json("POST", "/api/v1/admin/ads/" + draft + "/status", "{\"status\":\"ACTIVE\"}").statusCode(), "no poster, no start");
        assertEquals(400, operator.raw("/api/v1/admin/ads/" + draft + "/image", "<svg/>".getBytes(StandardCharsets.UTF_8)).statusCode());

        Client stranger = Client.open(port);
        assertEquals(401, stranger.json("GET", "/api/v1/admin/ads", null).statusCode());
        assertEquals(401, stranger.json("POST", "/api/v1/admin/ads", body("Sneaky", "")).statusCode());
        assertEquals(200, stranger.json("GET", "/api/v1/ads", null).statusCode(), "serving is public");
        assertFalse(stranger.json("POST", "/api/v1/ads/" + UUID.randomUUID() + "/impression", null).body().contains("true"));
    }

    @Test
    void advertiserRequestsReachAdminsOnly() throws Exception {
        Client visitor = Client.open(port);
        String company = "Chai Corner " + UUID.randomUUID().toString().substring(0, 6);
        HttpResponse<String> missingLogo = visitor.multipart("/api/v1/ad-inquiries", inquiry(company, "asha@chaicorner.in"), null);
        assertEquals(400, missingLogo.statusCode(), missingLogo.body());
        assertEquals(400, visitor.multipart("/api/v1/ad-inquiries", inquiry(company, "not-an-email"), png()).statusCode());
        assertEquals(400, visitor.multipart("/api/v1/ad-inquiries", inquiry(company, "asha@chaicorner.in"), "<svg/>".getBytes(StandardCharsets.UTF_8)).statusCode());
        HttpResponse<String> sent = visitor.multipart("/api/v1/ad-inquiries", inquiry(company, "Asha@ChaiCorner.in"), png());
        assertEquals(201, sent.statusCode(), sent.body());

        assertEquals(401, visitor.json("GET", "/api/v1/admin/ad-inquiries", null).statusCode());

        Client operator = Client.open(port);
        operator.json("POST", "/api/v1/admin/session", "{\"username\":\"operator\",\"password\":\"local-admin-pass\"}");
        String listed = operator.json("GET", "/api/v1/admin/ad-inquiries?status=NEW", null).body();
        assertTrue(listed.contains(company) && listed.contains("asha@chaicorner.in") && listed.contains("+91 98765 43210"), listed);
        String inquiryId = id(listed.substring(listed.lastIndexOf("{\"id\"", listed.indexOf(company))));
        assertEquals(200, operator.raw("/api/v1/admin/ad-inquiries/" + inquiryId + "/logo", null).statusCode());
        assertTrue(operator.json("PATCH", "/api/v1/admin/ad-inquiries/" + inquiryId, "{\"status\":\"CONTACTED\"}").body().contains("\"status\":\"CONTACTED\""));
        assertFalse(operator.json("GET", "/api/v1/admin/ad-inquiries?status=NEW", null).body().contains(company));
        assertEquals(200, operator.json("DELETE", "/api/v1/admin/ad-inquiries/" + inquiryId, null).statusCode());
        assertFalse(operator.json("GET", "/api/v1/admin/ad-inquiries", null).body().contains(company));

        String online = visitor.json("GET", "/api/v1/stats/online", null).body();
        assertTrue(online.matches("\\{\"online\":(0|10|20|50|100)}"), online);
    }

    private static java.util.Map<String, String> inquiry(String company, String email) {
        java.util.Map<String, String> fields = new java.util.LinkedHashMap<>();
        fields.put("contactName", "Asha Rao");
        fields.put("companyName", company);
        fields.put("description", "Masala chai stalls across Pune, looking for a banner on the landing page.");
        fields.put("phone", "+91 98765 43210");
        fields.put("email", email);
        return fields;
    }

    private static String launch(Client operator, String name, String extra) throws Exception {
        String created = id(operator.json("POST", "/api/v1/admin/ads", body(name, extra)).body());
        HttpResponse<String> upload = operator.raw("/api/v1/admin/ads/" + created + "/image", png());
        assertEquals(200, upload.statusCode(), upload.body());
        HttpResponse<String> started = operator.json("POST", "/api/v1/admin/ads/" + created + "/status", "{\"status\":\"ACTIVE\"}");
        assertEquals(200, started.statusCode(), started.body());
        return created;
    }

    private static String body(String name, String extra) {
        return "{\"name\":\"" + name + "\",\"altText\":\"" + name + " poster\",\"clickUrl\":\"https://example.com/" + name.length() + "\""
                + (extra.isBlank() ? "" : "," + extra) + "}";
    }

    private static String id(String json) {
        Matcher matcher = Pattern.compile("\"id\":\"([0-9a-f-]{36})\"").matcher(json);
        if (!matcher.find()) {
            throw new AssertionError("no id in " + json);
        }
        return matcher.group(1);
    }

    private static byte[] png() {
        ByteBuffer ihdr = ByteBuffer.allocate(13).putInt(1200).putInt(300).put((byte) 8).put((byte) 2).put((byte) 0).put((byte) 0).put((byte) 0);
        byte[] type = "IHDR".getBytes(StandardCharsets.US_ASCII);
        CRC32 crc = new CRC32();
        crc.update(type);
        crc.update(ihdr.array());
        return ByteBuffer.allocate(8 + 4 + 4 + 13 + 4)
                .put(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'})
                .putInt(13).put(type).put(ihdr.array()).putInt((int) crc.getValue())
                .array();
    }

    static final class Client {
        final CookieManager cookies = new CookieManager();
        final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
        final int port;
        String device;
        String session;

        Client(int port) {
            this.port = port;
        }

        static Client open(int port) throws Exception {
            Client client = new Client(port);
            client.json("GET", "/api/v1/csrf", null);
            return client;
        }

        Client viewer(String device, String session) {
            this.device = device;
            this.session = session;
            return this;
        }

        HttpResponse<String> json(String method, String path, String body) throws Exception {
            HttpRequest.Builder builder = base(path).header("Content-Type", "application/json");
            builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
            return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> raw(String path, byte[] body) throws Exception {
            HttpRequest request = body == null ? base(path).GET().build()
                    : base(path).header("Content-Type", "image/png").POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> multipart(String path, java.util.Map<String, String> fields, byte[] logo) throws Exception {
            String boundary = "----test" + UUID.randomUUID();
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            for (var field : fields.entrySet()) {
                out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + field.getKey() + "\"\r\n\r\n"
                        + field.getValue() + "\r\n").getBytes(StandardCharsets.UTF_8));
            }
            if (logo != null) {
                out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"logo\"; filename=\"logo.png\"\r\n"
                        + "Content-Type: image/png\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                out.write(logo);
                out.write("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            HttpRequest request = base(path).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())).build();
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }

        private HttpRequest.Builder base(String path) {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
            cookies.getCookieStore().getCookies().stream()
                    .filter(cookie -> "XSRF-TOKEN".equals(cookie.getName()))
                    .map(HttpCookie::getValue)
                    .reduce((first, second) -> second)
                    .ifPresent(token -> builder.header("X-XSRF-TOKEN", token));
            if (device != null) {
                builder.header("X-Ad-Viewer", device).header("X-Ad-Session", session);
            }
            return builder;
        }
    }
}
