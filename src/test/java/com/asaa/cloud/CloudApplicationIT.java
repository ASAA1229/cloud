package com.asaa.cloud;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Boots the full application (Flyway migrations, security, JPA validation) against PostgreSQL
 * and checks what is public and what is closed. See {@link PostgresSupport} for the database.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CloudApplicationIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    @LocalServerPort
    int port;

    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void healthIsUp() throws Exception {
        HttpResponse<String> response = get("/actuator/health");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"");
    }

    @Test
    void metricsAreClosedWithoutAScrapeToken() throws Exception {
        assertThat(get("/actuator/prometheus").statusCode()).isEqualTo(401);
        HttpRequest withAnyBearer = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/prometheus"))
            .header("Authorization", "Bearer ").GET().build();
        assertThat(http.send(withAnyBearer, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
    }

    @Test
    void overviewApiIsPublic() throws Exception {
        HttpResponse<String> response = get("/api/v1/platform/overview");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(v -> assertThat(v).startsWith("application/json"));
        assertThat(response.body()).contains("\"platform\":\"ASAA Cloud\"");
    }

    @Test
    void consoleIsPublicAndServedWithSecurityHeaders() throws Exception {
        HttpResponse<String> response = get("/");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("/app.js");
        assertThat(response.headers().firstValue("Content-Security-Policy"))
            .hasValueSatisfying(csp -> assertThat(csp).contains("script-src 'self'").contains("frame-ancestors 'none'"));
        assertThat(response.headers().firstValue("Referrer-Policy")).hasValue("no-referrer");
        assertThat(response.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
        assertThat(response.headers().firstValue("X-Frame-Options")).hasValue("DENY");
    }

    @Test
    void consoleConfigIsPublicAndReportsSignInDisabledWithoutProvider() throws Exception {
        HttpResponse<String> response = get("/api/v1/platform/console-config");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"authEnabled\":false");
    }

    @Test
    void apiDescriptionIsNotPublishedByDefault() throws Exception {
        // Production runs with the default configuration: no generated OpenAPI document and no Swagger UI.
        assertThat(get("/v3/api-docs").statusCode()).isEqualTo(404);
        assertThat(get("/v3/api-docs.yaml").statusCode()).isIn(401, 404);
        assertThat(get("/swagger-ui.html").statusCode()).isIn(401, 404);
        assertThat(get("/swagger-ui/index.html").statusCode()).isIn(401, 404);
    }

    @Test
    void sensitiveActuatorEndpointsAreNotExposed() throws Exception {
        assertThat(get("/actuator/env").statusCode()).isIn(401, 404);
        assertThat(get("/actuator/beans").statusCode()).isIn(401, 404);
    }

    @Test
    void tenancyApiRequiresBearerToken() throws Exception {
        HttpResponse<String> response = get("/api/v1/me");
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValueSatisfying(v -> assertThat(v).startsWith("Bearer"));
        assertThat(response.headers().firstValue("X-Request-Id")).isPresent();
    }

    @Test
    void anyTokenIsRejectedWhenNoIdentityProviderIsConfigured() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/me"))
            .header("Authorization", "Bearer eyJhbGciOiJub25lIn0.eyJzdWIiOiJ4In0.").GET().build();
        assertThat(http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
    }
}
