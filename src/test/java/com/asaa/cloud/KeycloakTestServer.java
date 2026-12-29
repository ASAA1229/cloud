package com.asaa.cloud;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.stream.Collectors;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;

import com.jayway.jsonpath.JsonPath;

/**
 * One real Keycloak per test JVM, running the realm file shipped in identity/keycloak/realm.
 * Its address uses "localhost" so the same issuer works for the API, the test code and a browser.
 */
public final class KeycloakTestServer {

    public static final String IMAGE = "quay.io/keycloak/keycloak:26.8.2";
    public static final String REALM = "asaa-cloud";
    private static final String ADMIN_PASSWORD = "it-admin-password";
    public static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private static GenericContainer<?> container;
    private static String baseUrl;

    private KeycloakTestServer() {
    }

    public static synchronized String baseUrl() {
        if (container == null) {
            container = new GenericContainer<>(IMAGE)
                .withCommand("start-dev", "--import-realm")
                .withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", "admin")
                .withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", ADMIN_PASSWORD)
                .withEnv("KC_HEALTH_ENABLED", "true")
                .withCopyFileToContainer(
                    MountableFile.forHostPath(Path.of("identity/keycloak/realm/asaa-cloud-realm.json")),
                    "/opt/keycloak/data/import/asaa-cloud-realm.json")
                .withExposedPorts(8080, 9000)
                .waitingFor(Wait.forHttp("/health/ready").forPort(9000).withStartupTimeout(Duration.ofMinutes(4)));
            container.start();
            baseUrl = "http://localhost:" + container.getMappedPort(8080);
        }
        return baseUrl;
    }

    public static String issuer() {
        return baseUrl() + "/realms/" + REALM;
    }

    public static String adminToken() throws Exception {
        String json = postForm(baseUrl() + "/realms/master/protocol/openid-connect/token", Map.of(
            "grant_type", "password", "client_id", "admin-cli", "username", "admin", "password", ADMIN_PASSWORD));
        return JsonPath.read(json, "$.access_token");
    }

    /** Admin REST call on the asaa-cloud realm; returns the response for the caller to check. */
    public static HttpResponse<String> admin(String method, String path, String json) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl() + "/admin/realms/" + REALM + path))
            .header("Authorization", "Bearer " + adminToken());
        if (json != null) {
            builder.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(json));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    public static String adminGet(String path) throws Exception {
        HttpResponse<String> response = admin("GET", path, null);
        assertThat(response.statusCode()).as("GET %s: %s", path, response.body()).isEqualTo(200);
        return response.body();
    }

    public static String postForm(String url, Map<String, String> form) throws Exception {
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
}
