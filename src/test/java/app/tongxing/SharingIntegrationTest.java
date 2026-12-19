package app.tongxing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=${TEST_DB_URL:jdbc:h2:mem:tongxing;MODE=MySQL;DB_CLOSE_DELAY=-1}",
        "spring.datasource.username=${TEST_DB_USER:sa}", "spring.datasource.password=${TEST_DB_PASSWORD:}",
        "server.servlet.session.cookie.secure=false",
        "AMAP_ANDROID_KEY=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        "AMAP_WEB_SERVICE_KEY=bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
})
class SharingIntegrationTest {
    private static final String PASSWORD = "integration-test-password";
    @DynamicPropertySource
    static void adminConfiguration(DynamicPropertyRegistry properties) {
        String hash = new BCryptPasswordEncoder().encode(PASSWORD);
        properties.add("ADMIN_USERNAME", () -> "test_operator");
        properties.add("ADMIN_PASSWORD_HASH", () -> hash);
    }

    @LocalServerPort int port;
    final ObjectMapper json = new ObjectMapper();

    @Test
    void registrationNeedsOnlyUsernameAndPasswordAndStillAcceptsOldClients() throws Exception {
        Client client = new Client();
        client.mutate("POST", "/register", Map.of("username", "minimal", "password", PASSWORD), 201);
        client.mutate("POST", "/register", Map.of("username", "minimal", "password", PASSWORD), 409);
        client.login("minimal");
        assertThat(client.overview().at("/self/displayName").asText()).isEqualTo("minimal");

        Client old = new Client();
        old.mutate("POST", "/register", Map.of("username", "old_client", "password", PASSWORD,
                "displayName", "Original name", "enrollmentKey", "legacy-placeholder"), 201);
        old.login("old_client");
        assertThat(old.overview().at("/self/displayName").asText()).isEqualTo("Original name");
    }

    @Test
    void registrationErrorsIdentifyTheInvalidFields() throws Exception {
        var invalid = new Client().mutate("POST", "/register", Map.of("username", "!", "password", "123"), 400);
        assertThat(invalid.at("/fields/username").asText()).contains("3–32");
        assertThat(invalid.at("/fields/password").asText()).contains("10–64");
    }

    @Test
    void publicWebShellDoesNotOpenProtectedData() throws Exception {
        var visitor = new Client();
        for (String path : new String[]{"/", "/app", "/app/", "/app/app.js", "/app/maps.js", "/app/app.css",
                "/app/manifest.webmanifest", "/app/sw.js", "/app/brand.svg", "/admin/route-timeline.js"}) {
            var response = visitor.sendRoot("GET", path, "", "text/plain", null);
            assertThat(response.statusCode()).as(path).isEqualTo(200);
            assertThat(response.headers().firstValue("Content-Security-Policy")).isPresent();
        }
        assertThat(visitor.get("/overview").statusCode()).isEqualTo(401);
        assertThat(visitor.admin("GET", "/api/summary", "", null).statusCode()).isEqualTo(401);
    }

    @Test
    void adminCanReadStoredRecordsWithoutChangingPartnerAccess() throws Exception {
        String username = "admin_target";
        var member = new Client();
        member.mutate("POST", "/register", Map.of("username", username, "password", PASSWORD), 201);
        member.login(username);
        var partner = new Client();
        partner.signIn("AdminPartner");
        String confirmation = member.mutate("POST", "/invite", "", 200).path("code").asText();
        partner.mutate("POST", "/pair", Map.of("code", confirmation), 204);
        String key = member.mutate("PUT", "/sharing", Map.of("enabled", true), 200).path("shareKey").asText();
        long now = System.currentTimeMillis();
        member.mutate("POST", "/positions", sample(key, 10.25, now), 204);

        var operator = new Client();
        assertThat(operator.admin("GET", "/", "", null).statusCode()).isEqualTo(200);
        assertThat(operator.admin("GET", "/api/accounts", "", null).statusCode()).isEqualTo(401);
        assertThat(member.admin("GET", "/api/accounts", "", null).statusCode()).isEqualTo(403);
        assertThat(member.admin("POST", "/login", "username=" + username + "&password=" + PASSWORD,
                member.adminToken()).statusCode()).isEqualTo(401);
        assertThat(operator.admin("POST", "/login", "username=test_operator&password=" + PASSWORD,
                operator.adminToken()).statusCode()).isEqualTo(204);
        assertThat(operator.get("/overview").statusCode()).isEqualTo(403);

        assertThat(member.admin("GET", "/api/summary", "", null).statusCode()).isEqualTo(403);
        var summary = json.readTree(operator.admin("GET", "/api/summary", "", null).body());
        assertThat(summary.path("hourly").size()).isEqualTo(24);
        assertThat(summary.at("/hourly/23").asInt()+summary.at("/hourly/22").asInt()).isPositive();
        assertThat(summary.path("sharing").asInt()).isPositive();
        assertThat(summary.path("paired").asInt()).isGreaterThanOrEqualTo(2);
        String filtered = "/api/accounts?search=" + username + "&filter=";
        assertThat(operator.admin("GET", filtered+"SHARING", "", null).body()).contains(username);
        assertThat(operator.admin("GET", filtered+"UNPAIRED", "", null).body()).doesNotContain(username);
        assertThat(operator.admin("GET", filtered+"DELAYED", "", null).body()).doesNotContain(username);
        partner.mutate("PUT", "/sharing", Map.of("enabled", true), 200);
        assertThat(operator.admin("GET", "/api/accounts?search=AdminPartner&filter=DELAYED", "", null).body())
                .contains("AdminPartner");
        var accounts = operator.admin("GET", "/api/accounts?search=" + username, "", null);
        assertThat(accounts.statusCode()).isEqualTo(200);
        assertThat(accounts.body()).doesNotContain("passwordHash", "shareKey", "JSESSIONID");
        String target = "/api/accounts/" + json.readTree(accounts.body()).at("/accounts/0/id").asText();
        String route = target + "/positions?from=" + (now - 1000) + "&to=" + (now + 1000);
        member.mutate("POST", "/messages", Map.of("text", "模拟动态"), 204);
        partner.mutate("POST", "/messages", Map.of("text", "模拟回复"), 204);
        var conversation = target + "/conversation";
        assertThat(member.admin("GET", conversation, "", null).statusCode()).isEqualTo(403);
        var thread = json.readTree(operator.admin("GET", conversation, "", null).body());
        assertThat(thread.at("/partner/displayName").asText()).isEqualTo("AdminPartner");
        assertThat(thread.at("/messages/0/text").asText()).isEqualTo("模拟回复");
        assertThat(thread.at("/messages/0/outgoing").asBoolean()).isFalse();
        assertThat(thread.at("/messages/1/text").asText()).isEqualTo("模拟动态");
        assertThat(thread.at("/messages/1/outgoing").asBoolean()).isTrue();
        assertThat(json.readTree(operator.admin("GET", conversation + "?before="
                + thread.at("/messages/0/id").asLong(), "", null).body()).path("messages").size()).isEqualTo(1);
        assertThat(operator.admin("GET", "/api/accounts?search=MIN_TAR", "", null).body()).contains(username);
        member.mutate("POST", "/saved-places", Map.of("name", "模拟地点", "point", Map.of("latitude", 10.25, "longitude", 20.5)), 200);
        assertThat(json.readTree(operator.admin("GET", target, "", null).body())
                .at("/status/lastLocation/latitude").asDouble()).isEqualTo(10.25);
        assertThat(json.readTree(operator.admin("GET", route, "", null).body()).size()).isEqualTo(1);
        assertThat(operator.admin("GET", target + "/activity", "", null).body()).contains("模拟动态");
        assertThat(operator.admin("GET", target + "/places", "", null).body()).contains("模拟地点");
        assertThat(member.admin("GET", target + "/activity", "", null).statusCode()).isEqualTo(403);
        member.mutate("PUT", "/sharing", Map.of("enabled", false), 200);
        assertThat(partner.overview().at("/partner/lastLocation").isNull()).isTrue();
        assertThat(json.readTree(operator.admin("GET", route, "", null).body()).size()).isEqualTo(1);

        assertThat(operator.admin("PUT", target, "{\"disabled\":true}", null).statusCode()).isEqualTo(403);
        assertThat(operator.admin("PUT", target, "{\"disabled\":true}", operator.adminToken()).statusCode()).isEqualTo(204);
        assertThat(partner.overview().at("/partner/sharing").asBoolean()).isFalse();
        assertThat(json.readTree(operator.admin("GET", route, "", null).body()).size()).isEqualTo(1);
        var otherSession = new Client();
        assertThat(otherSession.send("POST", "/login", "username=" + username + "&password=" + PASSWORD,
                "application/x-www-form-urlencoded", otherSession.token()).statusCode()).isEqualTo(401);
        assertThat(operator.admin("PUT", target, "{\"disabled\":false}", operator.adminToken()).statusCode()).isEqualTo(204);
        assertThat(member.get("/overview").statusCode()).isEqualTo(401);
        otherSession.login(username);
        assertThat(otherSession.overview().at("/self/sharing").asBoolean()).isFalse();
        assertThat(operator.admin("GET", "/api/audit", "", null).body())
                .contains("VIEW_ROUTE", "VIEW_CONVERSATION", "DISABLE_ACCOUNT", "ENABLE_ACCOUNT");
        String auditFilter = "/api/audit?username=" + username;
        var filteredAudit = operator.admin("GET", auditFilter + "&from=" + now + "&to=" + (now + 60_000), "", null);
        assertThat(filteredAudit.statusCode()).isEqualTo(200);
        var auditRows = json.readTree(filteredAudit.body());
        assertThat(auditRows).isNotEmpty().allSatisfy(row ->
                assertThat(row.path("username").asText()).isEqualTo(username));
        assertThat(json.readTree(operator.admin("GET", auditFilter + "&from=0&to=100", "", null).body()).size()).isZero();
        assertThat(operator.admin("GET", auditFilter + "&from=0", "", null).statusCode()).isEqualTo(400);
        var leaflet = operator.admin("GET", "/vendor/leaflet.js", "", null);
        assertThat(leaflet.statusCode()).isEqualTo(200);
        assertThat(leaflet.body()).contains("Leaflet");
    }

    @Test
    void accountSearchUsesLiteralSubstringsAndPagesFilteredResults() throws Exception {
        for (int i = 0; i <= 20; i++) {
            new Client().mutate("POST", "/register", Map.of("username", "page002_" + String.format("%02d", i),
                    "password", PASSWORD), 201);
        }
        new Client().mutate("POST", "/register", Map.of("username", "page002x99", "password", PASSWORD), 201);
        var operator = new Client();
        assertThat(operator.admin("POST", "/login", "username=test_operator&password=" + PASSWORD,
                operator.adminToken()).statusCode()).isEqualTo(204);
        String path = "/api/accounts?search=002_";
        var first = json.readTree(operator.admin("GET", path, "", null).body());
        assertThat(first.path("accounts").size()).isEqualTo(20);
        var second = json.readTree(operator.admin("GET", path + "&after=" + first.path("next").asText(), "", null).body());
        assertThat(second.path("accounts").size()).isEqualTo(1);
        assertThat(second.at("/accounts/0/username").asText()).isEqualTo("page002_20");
        assertThat(second.path("next").isNull()).isTrue();
    }

    @Test
    void changingDisplayNameKeepsLoginAndUpdatesTheBoundPartner() throws Exception {
        Client member = new Client();
        Client partner = new Client();
        String username = "profile_" + UUID.randomUUID().toString().substring(0, 8);
        member.mutate("POST", "/register", Map.of("username", username, "password", PASSWORD), 201);
        member.login(username);
        partner.signIn("ProfilePartner");
        String code = member.mutate("POST", "/invite", "", 200).path("code").asText();
        partner.mutate("POST", "/pair", Map.of("code", code), 204);
        member.mutate("PUT", "/account/profile", Map.of("displayName", "  "), 400);
        assertThat(member.mutate("PUT", "/account/profile", Map.of("displayName", "  山雀  "), 200)
                .path("displayName").asText()).isEqualTo("山雀");
        assertThat(partner.overview().at("/partner/displayName").asText()).isEqualTo("山雀");
        new Client().login(username);
    }

    @Test
    void memberCanChangePasswordAndInvalidateAllOldSessions() throws Exception {
        String username = "member_pw_" + UUID.randomUUID().toString().substring(0, 8);
        Client first = new Client();
        first.mutate("POST", "/register", Map.of("username", username, "password", PASSWORD), 201);
        first.login(username);
        Client second = new Client();
        second.login(username);
        String replacement = "integration-new-password";
        first.mutate("PUT", "/account/password", Map.of("currentPassword", "incorrect-password", "newPassword", replacement), 400);
        first.mutate("PUT", "/account/password", Map.of("currentPassword", PASSWORD, "newPassword", replacement), 204);
        assertThat(first.get("/overview").statusCode()).isEqualTo(401);
        assertThat(second.get("/overview").statusCode()).isEqualTo(401);
        assertThat(first.send("POST", "/login", "username=" + username + "&password=" + PASSWORD,
                "application/x-www-form-urlencoded", first.token()).statusCode()).isEqualTo(401);
        assertThat(first.send("POST", "/login", "username=" + username + "&password=" + replacement,
                "application/x-www-form-urlencoded", first.token()).statusCode()).isEqualTo(204);
        assertThat(first.get("/overview").statusCode()).isEqualTo(200);
    }

    @Test
    void onlyAuthenticatedClientsReceiveTheAndroidMapConfiguration() throws Exception {
        Client client = new Client();
        assertThat(client.get("/overview").statusCode()).isEqualTo(401);
        client.signIn("Map_config");
        var overview = client.overview();
        assertThat(overview.path("mapConfig").path("amapAndroidKey").asText())
                .isEqualTo("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        assertThat(overview.path("mapConfig").path("placeNamesAvailable").asBoolean()).isTrue();
        assertThat(overview.toString()).doesNotContain("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
    }

    @Test
    void pairingConsentPositionHistoryAndRevocation() throws Exception {
        Client alice = new Client();
        Client bob = new Client();
        Client stranger = new Client();
        assertThat(alice.get("/overview").statusCode()).isEqualTo(401);
        assertThat(alice.rawPost("/register").statusCode()).isEqualTo(403);
        alice.signIn("Alice");
        bob.signIn("Bob");
        stranger.signIn("Stranger");

        String code = alice.mutate("POST", "/invite", "", 200).path("code").asText();
        alice.mutate("POST", "/pair", Map.of("code", code), 409);
        bob.mutate("POST", "/pair", Map.of("code", code), 204);
        stranger.mutate("POST", "/pair", Map.of("code", code), 409);
        assertThat(alice.overview().at("/partner/displayName").asText()).isEqualTo("Bob");
        assertThat(alice.overview().at("/partner/sharing").asBoolean()).isFalse();

        String aliceKey = alice.mutate("PUT", "/sharing", Map.of("enabled", true), 200).path("shareKey").asText();
        String bobKey = bob.mutate("PUT", "/sharing", Map.of("enabled", true), 200).path("shareKey").asText();
        long now = System.currentTimeMillis();
        Map<String, Object> sample = sample(aliceKey, 34.7600, now);
        alice.mutate("POST", "/positions", sample, 204);
        alice.mutate("POST", "/positions", sample, 204);
        alice.mutate("POST", "/positions", sample(aliceKey, 34.7500, now - 5000), 204);
        bob.mutate("POST", "/positions", sample(bobKey, 34.7700, now), 204);
        assertThat(alice.overview().at("/partner/lastLocation/latitude").asDouble()).isEqualTo(34.7700);
        assertThat(bob.overview().at("/partner/lastLocation/latitude").asDouble()).isEqualTo(34.7600);
        assertThat(bob.overview().at("/partner/lastLocation/battery").asInt()).isEqualTo(76);
        JsonNode history = bob.route(true, now - 10_000, now + 10_000);
        assertThat(history.size()).isEqualTo(2);
        assertThat(history.get(0).path("latitude").asDouble()).isEqualTo(34.7500);
        assertThat(stranger.overview().path("partner").isNull()).isTrue();
        assertThat(stranger.route(true, now - 10_000, now + 10_000).size()).isZero();

        alice.mutate("PUT", "/sharing", Map.of("enabled", false, "locationUnavailable", true), 200);
        assertThat(bob.overview().at("/partner/locationUnavailable").asBoolean()).isTrue();
        alice.mutate("POST", "/positions", sample(aliceKey, 34.7800, now), 409);
        assertThat(bob.overview().at("/partner/lastLocation").isNull()).isTrue();
        assertThat(bob.route(true, now - 10_000, now + 10_000).size()).isZero();
        assertThat(alice.route(false, now - 10_000, now + 10_000).size()).isEqualTo(2);

        String replacement = alice.mutate("PUT", "/sharing", Map.of("enabled", true), 200)
                .path("shareKey").asText();
        assertThat(replacement).isNotEqualTo(aliceKey);
        alice.mutate("POST", "/positions", sample(aliceKey, 34.7800, now), 409);
        alice.mutate("POST", "/positions", sample(replacement, 200, now), 400);
        alice.mutate("DELETE", "/positions", "", 204);
        assertThat(alice.route(false, now - 10_000, now + 10_000).size()).isZero();

        bob.mutate("DELETE", "/pair", "", 204);
        assertThat(alice.overview().path("partner").isNull()).isTrue();
        assertThat(bob.route(false, now - 10_000, now + 10_000).size()).isZero();
        String rebind = alice.mutate("POST", "/invite", "", 200).path("code").asText();
        bob.mutate("POST", "/pair", Map.of("code", rebind), 204);
        bob.mutate("PUT", "/sharing", Map.of("enabled", true), 200);
        assertThat(alice.route(true, now - 10_000, now + 10_000).size()).isZero();
        bob.mutate("POST", "/logout", "", 204);
        assertThat(bob.get("/overview").statusCode()).isEqualTo(401);
    }

    @Test
    void inviteIsConsumedByOnlyOneConcurrentApplicant() throws Exception {
        Client inviter = new Client();
        Client first = new Client();
        Client second = new Client();
        inviter.signIn("Inviter");
        first.signIn("First");
        second.signIn("Second");
        String code = inviter.mutate("POST", "/invite", "", 200).path("code").asText();
        var result1 = CompletableFuture.supplyAsync(() -> first.accept(code));
        var result2 = CompletableFuture.supplyAsync(() -> second.accept(code));
        assertThat(new int[]{result1.get(), result2.get()}).containsExactlyInAnyOrder(204, 409);
    }

    @Test
    void companionActivityRespectsPairingLocationConsentAndAccountDeletion() throws Exception {
        Client alice = new Client();
        Client bob = new Client();
        Client outsider = new Client();
        alice.signIn("Alice");
        bob.signIn("Bob");
        outsider.signIn("Outsider");
        outsider.mutate("POST", "/sos", "", 409);
        String invite = alice.mutate("POST", "/invite", "", 200).path("code").asText();
        bob.mutate("POST", "/pair", Map.of("code", invite), 204);
        alice.mutate("POST", "/messages", Map.of("text", "到家告诉我"), 204);
        alice.mutate("POST", "/reminders", "", 204);
        alice.mutate("POST", "/sos", "", 204);
        assertThat(outsider.feed().path("events").size()).isZero();
        assertThat(bob.feed().at("/events/0/kind").asText()).isEqualTo("SOS");
        assertThat(bob.feed().at("/events/2/text").asText()).isEqualTo("到家告诉我");

        alice.mutate("POST", "/places", Map.of("name", "家", "latitude", 34.76, "longitude", 113.65, "radius", 250), 410);
        alice.mutate("PUT", "/usage-sharing", Map.of("enabled", true), 204);
        String key = alice.mutate("PUT", "/sharing", Map.of("enabled", true), 200).path("shareKey").asText();
        long time = System.currentTimeMillis();
        alice.mutate("POST", "/positions", sample(key, 34.77, time - 2000), 204);
        var arrival = new java.util.HashMap<>(sample(key, 34.76, time - 1000));
        arrival.put("screenDate", "2026-11-21");
        arrival.put("screenMinutes", 73);
        alice.mutate("POST", "/positions", arrival, 204);
        assertThat(bob.feed().at("/events/0/kind").asText()).isEqualTo("SOS");
        assertThat(bob.overview().at("/partner/screenMinutes").asInt()).isEqualTo(73);
        alice.mutate("POST", "/positions", sample(key, 34.77, time), 204);
        assertThat(bob.feed().at("/events/0/kind").asText()).isEqualTo("SOS");
        alice.mutate("PUT", "/usage-sharing", Map.of("enabled", false), 204);
        assertThat(bob.overview().at("/partner/screenMinutes").isNull()).isTrue();
        alice.mutate("DELETE", "/account", Map.of("password", "wrong-password"), 403);
        alice.mutate("DELETE", "/account", Map.of("password", PASSWORD), 204);
        assertThat(bob.overview().path("partner").isNull()).isTrue();
        assertThat(bob.feed().path("events").size()).isZero();
        assertThat(alice.get("/overview").statusCode()).isEqualTo(401);
    }

    @Test
    void resumesOnlyActiveSharingAndRestrictsOptionalReportsToConsentingPartners() throws Exception {
        Client alice = new Client();
        Client bob = new Client();
        Client outsider = new Client();
        alice.signIn("Alice");
        bob.signIn("Bob");
        outsider.signIn("Outsider");
        String invite = alice.mutate("POST", "/invite", "", 200).path("code").asText();
        bob.mutate("POST", "/pair", Map.of("code", invite), 204);

        String currentPair = alice.overview().path("pairId").asText();
        String wrongPair = UUID.randomUUID().toString();
        alice.mutate("PUT", "/sharing", Map.of("enabled", true, "pairId", wrongPair), 409);
        alice.mutate("PUT", "/app-usage-sharing", Map.of("enabled", true, "pairId", wrongPair), 409);
        alice.mutate("PUT", "/device-status-sharing", Map.of("enabled", true, "pairId", wrongPair), 409);
        assertThat(currentPair).isEqualTo(bob.overview().path("pairId").asText());
        assertThat(alice.overview().at("/self/appUsageEnabled").asBoolean()).isFalse();
        outsider.mutate("POST", "/routine", Map.of("resting", true), 409);
        alice.mutate("POST", "/routine", Map.of("resting", true), 204);
        assertThat(bob.feed().at("/events/0/kind").asText()).isEqualTo("ROUTINE");
        assertThat(bob.feed().at("/events/0/text").asText()).isEqualTo("开始休息");
        assertThat(outsider.feed().path("events").isEmpty()).isTrue();

        assertThat(alice.get("/sharing").statusCode()).isEqualTo(409);
        Map<String, Object> enableForPair = Map.of("enabled", true, "pairId", currentPair);
        String key = alice.mutate("PUT", "/sharing", enableForPair, 200).path("shareKey").asText();
        assertThat(alice.mutate("PUT", "/sharing", enableForPair, 200).path("shareKey").asText()).isEqualTo(key);
        var resumed = alice.get("/sharing");
        assertThat(resumed.statusCode()).isEqualTo(200);
        assertThat(json.readTree(resumed.body()).path("shareKey").asText()).isEqualTo(key);
        assertThat(bob.get("/sharing").statusCode()).isEqualTo(409);

        long now = System.currentTimeMillis();
        String date = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString();
        Map<String, Object> report = Map.of("shareKey", key, "date", date,
                "recordedAt", now, "apps", java.util.List.of(Map.of("name", "阅读", "seconds", 120)));
        alice.mutate("PUT", "/app-usage", report, 409);
        assertThat(bob.get("/app-usage").statusCode()).isEqualTo(404);
        alice.mutate("PUT", "/app-usage-sharing", Map.of("enabled", true), 204);
        alice.mutate("PUT", "/app-usage", report, 204);
        assertThat(outsider.get("/app-usage").statusCode()).isEqualTo(404);
        assertThat(json.readTree(bob.get("/app-usage").body()).at("/apps/0/seconds").asInt()).isEqualTo(120);

        var position = new java.util.HashMap<>(sample(key, 34.76, now));
        position.put("deviceModel", "Test Phone");
        position.put("networkType", "WIFI");
        position.put("unlockedAt", now - 1000);
        alice.mutate("POST", "/positions", position, 204);
        assertThat(bob.overview().at("/partner/device").isNull()).isTrue();
        alice.mutate("PUT", "/device-status-sharing", Map.of("enabled", true), 204);
        position.put("id", UUID.randomUUID().toString());
        position.put("recordedAt", now + 1);
        alice.mutate("POST", "/positions", position, 204);
        assertThat(bob.overview().at("/partner/device/model").asText()).isEqualTo("Test Phone");
        assertThat(bob.overview().at("/partner/device/unlockedAt").asLong()).isEqualTo(now - 1000);
        position.put("id", UUID.randomUUID().toString());
        position.put("recordedAt", now + 2);
        position.put("networkType", "VPN");
        position.remove("unlockedAt");
        alice.mutate("POST", "/positions", position, 204);
        assertThat(bob.overview().at("/partner/device/network").asText()).isEqualTo("WIFI");
        assertThat(bob.overview().at("/partner/device/unlockedAt").asLong()).isEqualTo(now - 1000);
        assertThat(bob.feed().path("events").findValuesAsText("text")).doesNotContain("VPN");
        for (int i = 1; i <= 8; i++) {
            position.put("id", UUID.randomUUID().toString());
            position.put("recordedAt", now + i * 5000L);
            position.put("latitude", 34.76 + i * .00015);
            position.put("accuracy", 6);
            alice.mutate("POST", "/positions", position, 204);
        }
        assertThat(bob.overview().at("/partner/device/motion").asText()).isEqualTo("MOVING");
        alice.mutate("PUT", "/device-status-sharing", Map.of("enabled", false), 204);
        assertThat(bob.overview().at("/partner/device").isNull()).isTrue();

        alice.mutate("PUT", "/app-usage-sharing", Map.of("enabled", false), 204);
        assertThat(bob.get("/app-usage").statusCode()).isEqualTo(404);
        alice.mutate("PUT", "/app-usage-sharing", Map.of("enabled", true), 204);
        assertThat(json.readTree(bob.get("/app-usage").body()).path("apps").isEmpty()).isTrue();
        alice.mutate("PUT", "/sharing", Map.of("enabled", false), 200);
        assertThat(alice.get("/sharing").statusCode()).isEqualTo(409);
        assertThat(bob.get("/app-usage").statusCode()).isEqualTo(404);
        alice.mutate("PUT", "/sharing", Map.of("enabled", true), 200);
        alice.mutate("PUT", "/app-usage", report, 409);
    }

    @Test
    void namedWifiRequiresExplicitChoiceAndAChange() throws Exception {
        Client first = new Client();
        Client second = new Client();
        first.signIn("First");
        second.signIn("Second");
        second.mutate("POST", "/pair", Map.of("code", first.mutate("POST", "/invite", "", 200).path("code").asText()), 204);
        String key = first.mutate("PUT", "/sharing", Map.of("enabled", true), 200).path("shareKey").asText();
        first.mutate("PUT", "/device-status-sharing", Map.of("enabled", true), 204);
        long now = System.currentTimeMillis();
        var reading = new java.util.HashMap<>(sample(key, 34.76, now));
        reading.put("networkType", "WIFI");
        reading.put("wifiName", "测试网络");
        first.mutate("POST", "/positions", reading, 204);
        assertThat(second.overview().toString()).doesNotContain("测试网络");
        reading.put("shareWifiName", true);
        for (int i = 1; i <= 2; i++) {
            reading.put("id", UUID.randomUUID().toString());
            reading.put("recordedAt", now + i);
            first.mutate("POST", "/positions", reading, 204);
        }
        assertThat(second.overview().at("/partner/device/wifiName").asText()).isEqualTo("测试网络");
        assertThat(second.feed().path("events").findValuesAsText("text")).containsOnlyOnce("已连接 Wi-Fi · 测试网络");
        reading.put("id", UUID.randomUUID().toString());
        reading.put("recordedAt", now + 3);
        reading.put("wifiName", "客厅");
        first.mutate("POST", "/positions", reading, 204);
        assertThat(second.feed().at("/events/0/text").asText()).contains("客厅");
        first.mutate("PUT", "/device-status-sharing", Map.of("enabled", false), 204);
        assertThat(second.feed().toString()).doesNotContain("测试网络", "客厅");
        assertThat(second.overview().toString()).doesNotContain("客厅");
    }

    @Test
    void labelSelectionAvoidsUnrelatedShopsAndRedactedNetworks() throws Exception {
        assertThat(SharingService.safeWifi("<unknown ssid>")).isNull();
        assertThat(SharingService.safeWifi("00:11:22:33:44:55")).isNull();
        var result = json.readTree("""
                {"regeocode":{"aois":[{"distance":"0","name":"春风小区"}],
                "pois":[{"name":"便利店","distance":1},{"name":"春风公园","distance":"52"}]}}
                """);
        assertThat(AmapPlaceNames.areaName(result)).isEqualTo("春风小区");
        ((com.fasterxml.jackson.databind.node.ObjectNode) result.path("regeocode")).remove("aois");
        assertThat(AmapPlaceNames.areaName(result)).isEqualTo("春风公园");
    }

    @Test
    void checkInsAndLowBatteryReachOnlyPartnerAndSosLocationRequiresLiveConsent() throws Exception {
        Client alice = new Client();
        Client bob = new Client();
        Client outsider = new Client();
        alice.signIn("Alice");
        bob.signIn("Bob");
        outsider.signIn("Outsider");
        String invite = alice.mutate("POST", "/invite", "", 200).path("code").asText();
        bob.mutate("POST", "/pair", Map.of("code", invite), 204);

        outsider.mutate("POST", "/check-ins", Map.of("kind", "GOOD_NIGHT"), 409);
        alice.mutate("POST", "/check-ins", Map.of("kind", "INVALID"), 400);
        alice.mutate("POST", "/check-ins", Map.of("kind", "ARRIVED"), 204);
        assertThat(bob.feed().at("/events/0/text").asText()).isEqualTo("我到了");

        long now = System.currentTimeMillis();
        String aliceKey = alice.mutate("PUT", "/sharing", Map.of("enabled", true), 200).path("shareKey").asText();
        var reading = new java.util.HashMap<>(sample(aliceKey, 34.76, now - 5000));
        reading.put("battery", 15);
        reading.put("charging", false);
        reading.put("networkType", "WIFI");
        alice.mutate("POST", "/positions", reading, 204);
        assertThat(bob.feed().at("/events/0/kind").asText()).isEqualTo("CHECK_IN");
        alice.mutate("PUT", "/device-status-sharing", Map.of("enabled", true), 204);
        reading.put("battery", 17);
        reading.put("id", UUID.randomUUID().toString());
        reading.put("recordedAt", now - 4000);
        alice.mutate("POST", "/positions", reading, 204);
        reading.put("battery", 14);
        reading.put("id", UUID.randomUUID().toString());
        reading.put("recordedAt", now - 3000);
        alice.mutate("POST", "/positions", reading, 204);
        assertThat(bob.feed().at("/events/0/text").asText()).isEqualTo("电量仅剩 14%");
        reading.put("id", UUID.randomUUID().toString());
        reading.put("recordedAt", now - 2000);
        alice.mutate("POST", "/positions", reading, 204);
        assertThat(bob.feed().path("events").size()).isEqualTo(2);

        alice.mutate("POST", "/sos", Map.of("includeLocation", true), 204);
        var help = bob.feed().at("/events/0");
        assertThat(help.path("hasLocation").asBoolean()).isTrue();
        assertThat(help.has("latitude")).isFalse();
        String url = "/sos/" + help.path("id").asLong();
        var location = bob.get(url);
        assertThat(location.statusCode()).isEqualTo(200);
        assertThat(json.readTree(location.body()).path("latitude").asDouble()).isEqualTo(34.76);
        assertThat(outsider.get(url).statusCode()).isEqualTo(404);
        alice.mutate("PUT", "/sharing", Map.of("enabled", false), 200);
        alice.mutate("PUT", "/sharing", Map.of("enabled", true), 200);
        assertThat(bob.get(url).statusCode()).isEqualTo(404);
        assertThat(bob.feed().at("/events/0/hasLocation").asBoolean()).isFalse();

        String bobKey = bob.mutate("PUT", "/sharing", Map.of("enabled", true), 200).path("shareKey").asText();
        bob.mutate("POST", "/positions", sample(bobKey, 34.78, now - 360_000), 204);
        bob.mutate("POST", "/sos", Map.of("includeLocation", true), 204);
        assertThat(alice.feed().at("/events/0/hasLocation").asBoolean()).isFalse();
    }

    @Test
    void stopsLegacyFencesAndSharesOnlyCurrentOptedInScreenState() throws Exception {
        Client alice = new Client();
        Client bob = new Client();
        alice.signIn("Alice");
        bob.signIn("Bob");
        bob.mutate("POST", "/pair", Map.of("code", alice.mutate("POST", "/invite", "", 200).path("code").asText()), 204);
        assertThat(json.readTree(alice.get("/places").body()).isEmpty()).isTrue();
        String key = alice.mutate("PUT", "/sharing", Map.of("enabled", true), 200).path("shareKey").asText();
        Map<String, String> snapshot = Map.of("shareKey", key, "state", "UNLOCKED");
        alice.mutate("PUT", "/live-screen", snapshot, 409);
        alice.mutate("PUT", "/live-screen-sharing", Map.of("enabled", true), 204);
        alice.mutate("PUT", "/live-screen", snapshot, 204);
        assertThat(bob.overview().at("/partner/liveScreen/state").asText()).isEqualTo("UNLOCKED");
        assertThat(bob.feed().path("events").isEmpty()).isTrue();
        alice.mutate("PUT", "/live-screen-sharing", Map.of("enabled", false), 204);
        assertThat(bob.overview().at("/partner/liveScreen").isNull()).isTrue();

        alice.mutate("PUT", "/journey-sharing", Map.of("enabled", true), 204);
        long now = System.currentTimeMillis();
        // The detector accepts slightly future device times, allowing a full baseline to be tested without waiting.
        for (int offset : new int[]{-110, -50, 10, 70}) {
            alice.mutate("POST", "/positions", sample(key, 34.76, now + offset * 1000L), 204);
        }
        assertThat(bob.overview().at("/partner/journey/state").asText()).isEqualTo("STOPPED");
        assertThat(bob.feed().path("events").isEmpty()).isTrue();
        alice.mutate("PUT", "/journey-sharing", Map.of("enabled", false), 204);
        assertThat(bob.overview().at("/partner/journey").isNull()).isTrue();
    }

    @Test
    void sosIsIdempotentAndOnlyItsRecipientCanAcknowledgeIt() throws Exception {
        Client sender = new Client();
        Client recipient = new Client();
        Client stranger = new Client();
        sender.signIn("sos_sender");
        recipient.signIn("sos_receiver");
        stranger.signIn("sos_stranger");
        long now = System.currentTimeMillis();
        String code = sender.mutate("POST", "/invite", "", 200).path("code").asText();
        recipient.mutate("POST", "/pair", Map.of("code", code), 204);
        sender.mutate("PUT", "/sharing", Map.of("enabled", true), 200);
        var request = Map.of("requestId", UUID.randomUUID().toString(), "includeLocation", true);
        long id = sender.mutate("POST", "/sos/requests", request, 200).path("id").asLong();
        assertThat(id).isPositive();
        assertThat(sender.mutate("POST", "/sos/requests", request, 200).path("id").asLong()).isEqualTo(id);
        String path = "/sos/" + id;
        sender.mutate("PUT", path + "/receipt", Map.of("viewed", true), 404);
        stranger.mutate("PUT", path + "/receipt", Map.of("viewed", true), 404);
        recipient.mutate("PUT", path + "/receipt", Map.of("viewed", false), 204);
        assertThat(sender.feed().at("/events/0/receivedAt").asLong()).isPositive();
        assertThat(sender.feed().at("/events/0/viewedAt").isNull()).isTrue();
        recipient.mutate("PUT", path + "/receipt", Map.of("viewed", true), 204);
        recipient.mutate("PUT", path + "/receipt", Map.of("viewed", false), 204);
        assertThat(sender.feed().at("/events/0/viewedAt").asLong()).isPositive();
        var fix = Map.of("point", Map.of("latitude", 34.75, "longitude", 113.65), "accuracy", 8, "recordedAt", now);
        sender.mutate("PUT", path + "/fix", fix, 204);
        assertThat(recipient.get(path).statusCode()).isEqualTo(200);
        assertThat(stranger.get(path).statusCode()).isEqualTo(404);
    }

    @Test
    void notifiesOnceAfterConfirmedArrivalAtASavedPlace() throws Exception {
        Client watcher = new Client();
        Client traveler = new Client();
        watcher.signIn("watcher");
        traveler.signIn("traveler");
        String code = watcher.mutate("POST", "/invite", "", 200).path("code").asText();
        traveler.mutate("POST", "/pair", Map.of("code", code), 204);
        String key = traveler.mutate("PUT", "/sharing", Map.of("enabled", true), 200).path("shareKey").asText();
        long now = System.currentTimeMillis();
        traveler.mutate("POST", "/positions", sample(key, 34.76, now - 60_000), 204);
        var place = watcher.mutate("POST", "/saved-places",
                Map.of("name", "家", "point", Map.of("latitude", 34.75, "longitude", 113.65)), 200);
        String path = "/saved-places/" + place.path("id").asText() + "/watch";
        traveler.mutate("PUT", path, Map.of("enabled", true), 404);
        watcher.mutate("PUT", path, Map.of("enabled", true), 204);
        traveler.mutate("POST", "/positions", sample(key, 34.75, now - 40_000), 204);
        assertThat(watcher.feed().path("events").isEmpty()).isTrue();
        traveler.mutate("POST", "/positions", sample(key, 34.75, now - 15_000), 204);
        traveler.mutate("POST", "/positions", sample(key, 34.75, now), 204);
        assertThat(watcher.feed().path("events").findValuesAsText("text")).containsExactly("到达 家");
        assertThat(traveler.feed().path("events").isEmpty()).isTrue();
        assertThat(json.readTree(watcher.get("/saved-places").body()).at("/0/watching").asBoolean()).isFalse();
    }

    private Map<String, Object> sample(String shareKey, double latitude, long time) {
        return Map.of("id", UUID.randomUUID().toString(), "shareKey", shareKey,
                "latitude", latitude, "longitude", 113.65, "accuracy", 8,
                "battery", 76, "charging", true, "recordedAt", time);
    }

    private final class Client {
        private final HttpClient http = HttpClient.newBuilder().cookieHandler(new CookieManager())
                .connectTimeout(Duration.ofSeconds(5)).build();

        void signIn(String name) throws Exception {
            String username = name.toLowerCase(java.util.Locale.ROOT) + UUID.randomUUID().toString().substring(0, 8);
            mutate("POST", "/register", Map.of("username", username,
                    "password", PASSWORD, "displayName", name), 201);
            login(username);
        }

        void login(String username) throws Exception {
            HttpResponse<String> login = send("POST", "/login", "username=" + username + "&password=" + PASSWORD,
                    "application/x-www-form-urlencoded", token());
            assertThat(login.statusCode()).isEqualTo(204);
        }

        int accept(String code) {
            try {
                return send("POST", "/pair", json.writeValueAsString(Map.of("code", code)),
                        "application/json", token()).statusCode();
            } catch (Exception error) {
                throw new IllegalStateException(error);
            }
        }

        JsonNode mutate(String method, String path, Object body, int status) throws Exception {
            HttpResponse<String> response = send(method, path, body instanceof String text
                    ? text : json.writeValueAsString(body), "application/json", token());
            assertThat(response.statusCode()).as("%s %s %s", method, path, response.body()).isEqualTo(status);
            return json.readTree(response.body());
        }

        JsonNode feed() throws Exception {
            return json.readTree(get("/feed").body());
        }

        JsonNode overview() throws Exception {
            HttpResponse<String> response = get("/overview");
            assertThat(response.statusCode()).isEqualTo(200);
            return json.readTree(response.body());
        }

        JsonNode route(boolean partner, long from, long to) throws Exception {
            HttpResponse<String> response = get("/positions?partner=" + partner + "&from=" + from + "&to=" + to);
            assertThat(response.statusCode()).isEqualTo(200);
            return json.readTree(response.body());
        }

        HttpResponse<String> rawPost(String path) throws Exception {
            return send("POST", path, "{}", "application/json", null);
        }

        HttpResponse<String> get(String path) throws Exception {
            return send("GET", path, "", "application/json", null);
        }

        private JsonNode token() throws Exception {
            return json.readTree(get("/csrf").body());
        }

        private JsonNode adminToken() throws Exception {
            return json.readTree(admin("GET", "/csrf", "", null).body());
        }

        private HttpResponse<String> admin(String method, String path, String body, JsonNode token) throws Exception {
            return sendRoot(method, "/admin" + path, body, path.equals("/login")
                    ? "application/x-www-form-urlencoded" : "application/json", token);
        }

        private HttpResponse<String> send(String method, String path, String body, String contentType, JsonNode token)
                throws Exception {
            return sendRoot(method, "/api" + path, body, contentType, token);
        }

        private HttpResponse<String> sendRoot(String method, String path, String body, String contentType, JsonNode token)
                throws Exception {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                    .timeout(Duration.ofSeconds(10)).header("Content-Type", contentType)
                    .method(method, HttpRequest.BodyPublishers.ofString(body));
            if (token != null) request.header(token.path("header").asText(), token.path("token").asText());
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
