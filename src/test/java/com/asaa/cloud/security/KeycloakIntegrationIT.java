package com.asaa.cloud.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;

import com.asaa.cloud.PostgresSupport;
import com.jayway.jsonpath.JsonPath;

/**
 * End-to-end check against a real Keycloak running the realm file shipped in identity/keycloak/realm:
 * the realm imports with the intended security settings, and the API accepts only tokens from that realm
 * that carry the asaa-cloud-api audience. Needs Docker; skipped in the no-Docker mode (ASAA_TEST_DATABASE_URL).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DisabledIfEnvironmentVariable(named = "ASAA_TEST_DATABASE_URL", matches = ".+",
    disabledReason = "Needs Docker for Keycloak; no-Docker mode is active")
class KeycloakIntegrationIT {

    static final String IMAGE = "quay.io/keycloak/keycloak:26.8.2";
    static final String REALM = "asaa-cloud";
    static final String ADMIN_PASSWORD = "it-admin-password";
    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    static GenericContainer<?> keycloak;
    static String baseUrl;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        PostgresSupport.register(registry);
        startKeycloak();
        registry.add("asaa.cloud.oidc.issuer-uri", () -> baseUrl + "/realms/" + REALM);
        registry.add("asaa.cloud.oidc.audience", () -> "asaa-cloud-api");
    }

    @LocalServerPort
    int port;

    static synchronized void startKeycloak() throws Exception {
        if (keycloak != null) {
            return;
        }
        keycloak = new GenericContainer<>(IMAGE)
            .withCommand("start-dev", "--import-realm")
            .withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", "admin")
            .withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", ADMIN_PASSWORD)
            .withEnv("KC_HEALTH_ENABLED", "true")
            .withCopyFileToContainer(
                MountableFile.forHostPath(Path.of("identity/keycloak/realm/asaa-cloud-realm.json")),
                "/opt/keycloak/data/import/asaa-cloud-realm.json")
            .withExposedPorts(8080, 9000)
            .waitingFor(Wait.forHttp("/health/ready").forPort(9000).withStartupTimeout(Duration.ofMinutes(4)));
        keycloak.start();
        baseUrl = "http://" + keycloak.getHost() + ":" + keycloak.getMappedPort(8080);

        String admin = adminToken();
        createServiceClient(admin, "it-with-audience", "it-secret-1", true);
        createServiceClient(admin, "it-without-audience", "it-secret-2", false);
    }

    static String adminToken() throws Exception {
        String json = postForm(baseUrl + "/realms/master/protocol/openid-connect/token", Map.of(
            "grant_type", "password", "client_id", "admin-cli", "username", "admin", "password", ADMIN_PASSWORD));
        return JsonPath.read(json, "$.access_token");
    }

    /** Test-only confidential client using client credentials; the shipped realm has no such client. */
    static void createServiceClient(String adminToken, String clientId, String secret, boolean withAudience) throws Exception {
        String mappers = withAudience ? """
            ,"protocolMappers":[{"name":"aud","protocol":"openid-connect","protocolMapper":"oidc-audience-mapper",
              "config":{"included.custom.audience":"asaa-cloud-api","access.token.claim":"true"}}]""" : "";
        String body = """
            {"clientId":"%s","enabled":true,"publicClient":false,"secret":"%s","serviceAccountsEnabled":true,
             "standardFlowEnabled":false,"directAccessGrantsEnabled":false%s}""".formatted(clientId, secret, mappers);
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(baseUrl + "/admin/realms/" + REALM + "/clients"))
                .header("Authorization", "Bearer " + adminToken).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("create client %s: %s", clientId, response.body()).isEqualTo(201);
    }

    static String clientToken(String clientId, String secret) throws Exception {
        String json = postForm(baseUrl + "/realms/" + REALM + "/protocol/openid-connect/token", Map.of(
            "grant_type", "client_credentials", "client_id", clientId, "client_secret", secret));
        return JsonPath.read(json, "$.access_token");
    }

    static String postForm(String url, Map<String, String> form) throws Exception {
        String body = form.entrySet().stream()
            .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
            .collect(Collectors.joining("&"));
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("POST %s: %s", url, response.body()).isEqualTo(200);
        return response.body();
    }

    static String adminGet(String path) throws Exception {
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(baseUrl + "/admin/realms/" + REALM + path))
                .header("Authorization", "Bearer " + adminToken()).GET().build(),
            HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("GET %s", path).isEqualTo(200);
        return response.body();
    }

    HttpResponse<String> api(String method, String path, String token, String json) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (json != null) {
            builder.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(json));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void realmImportsWithMandatoryMfaAndHardenedSettings() throws Exception {
        String realm = adminGet("");
        assertThat((Boolean) JsonPath.read(realm, "$.bruteForceProtected")).isTrue();
        assertThat((String) JsonPath.read(realm, "$.passwordPolicy")).contains("length(12)");
        assertThat((Integer) JsonPath.read(realm, "$.accessTokenLifespan")).isLessThanOrEqualTo(300);

        String totp = adminGet("/authentication/required-actions/CONFIGURE_TOTP");
        assertThat((Boolean) JsonPath.read(totp, "$.enabled")).isTrue();
        assertThat((Boolean) JsonPath.read(totp, "$.defaultAction")).as("every new user must set up an authenticator").isTrue();

        String console = adminGet("/clients?clientId=asaa-cloud-console");
        assertThat((Boolean) JsonPath.read(console, "$[0].publicClient")).isTrue();
        assertThat((Boolean) JsonPath.read(console, "$[0].directAccessGrantsEnabled")).as("no password grant").isFalse();
        assertThat((Boolean) JsonPath.read(console, "$[0].implicitFlowEnabled")).isFalse();
        assertThat((String) JsonPath.read(console, "$[0].attributes['pkce.code.challenge.method']")).isEqualTo("S256");
        List<String> audiences = JsonPath.read(console, "$[0].protocolMappers[*].config['included.custom.audience']");
        assertThat(audiences).contains("asaa-cloud-api");
    }

    @Test
    void tokenFromRealmWithAudienceIsAcceptedAndProvisionsUser() throws Exception {
        String token = clientToken("it-with-audience", "it-secret-1");

        HttpResponse<String> me = api("GET", "/api/v1/me", token, null);
        assertThat(me.statusCode()).as(me.body()).isEqualTo(200);
        assertThat((String) JsonPath.read(me.body(), "$.id")).isNotBlank();

        HttpResponse<String> created = api("POST", "/api/v1/organizations", token,
            "{\"slug\":\"kc-it-" + System.nanoTime() % 100000 + "\",\"name\":\"Keycloak IT\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
    }

    @Test
    void tokenWithoutApiAudienceIsRejected() throws Exception {
        String token = clientToken("it-without-audience", "it-secret-2");
        assertThat(api("GET", "/api/v1/me", token, null).statusCode()).isEqualTo(401);
    }

    @Test
    void tamperedTokenIsRejected() throws Exception {
        String token = clientToken("it-with-audience", "it-secret-1");
        String[] parts = token.split("\\.");
        String payload = new String(java.util.Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
            .replaceFirst("\"sub\":\"[^\"]+\"", "\"sub\":\"someone-else\"");
        String forged = parts[0] + "." + java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + "." + parts[2];
        assertThat(api("GET", "/api/v1/me", forged, null).statusCode()).isEqualTo(401);
    }
}
