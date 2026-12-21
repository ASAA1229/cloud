package com.asaa.cloud.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.asaa.cloud.PostgresSupport;
import com.asaa.cloud.iam.ApiKeySecret;
import com.asaa.cloud.identity.AppUser;
import com.asaa.cloud.identity.CurrentUserService;
import com.asaa.cloud.provisioning.ProviderAdapter;
import com.asaa.cloud.iam.ServiceAccountService;
import com.asaa.cloud.tenancy.Role;
import com.asaa.cloud.tenancy.TenancyService;

/**
 * OBS-03 over real HTTP: the Prometheus endpoint answers only with the scrape token, and the application metrics
 * move when API keys are used and provisioning operations finish.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "asaa.cloud.metrics.scrape-token=" + MetricsIT.TOKEN,
    // Its own provider, so no worker of another (cached) test context finishes this test's operations.
    "asaa.cloud.provisioning.local-simulator.enabled=false",
    "asaa.cloud.storage.object-store.enabled=false",
    "asaa.cloud.provisioning.operations.poll-interval=PT0.1S"})
@Import(MetricsIT.Providers.class)
class MetricsIT {

    @TestConfiguration
    static class Providers {
        @Bean
        ProviderAdapter metricsTestProvider() {
            return new ProviderAdapter() {
                public String id() {
                    return "test-metrics";
                }

                public String displayName() {
                    return "Metrics test provider";
                }

                public boolean simulated() {
                    return true;
                }

                public Set<String> supportedTypes() {
                    return Set.of("storage.bucket");
                }

                public Outcome provision(Request request) {
                    return Outcome.ok("metrics-" + request.resourceId());
                }

                public Outcome deprovision(String providerResourceId, String type) {
                    return Outcome.ok(providerResourceId);
                }
            };
        }
    }

    static final String TOKEN = "test-scrape-token-0123456789abcdef0123456789";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    @LocalServerPort
    int port;
    @Autowired
    CurrentUserService users;
    @Autowired
    TenancyService tenancy;
    @Autowired
    ServiceAccountService accounts;

    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> send(String method, String path, String bearer, String body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (bearer != null) {
            b.header("Authorization", "Bearer " + bearer);
        }
        if (body != null) {
            b.header("Content-Type", "application/json");
        }
        for (int i = 0; i < headers.length; i += 2) {
            b.header(headers[i], headers[i + 1]);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String scrape() throws Exception {
        HttpResponse<String> r = send("GET", "/actuator/prometheus", TOKEN, null);
        assertThat(r.statusCode()).isEqualTo(200);
        return r.body();
    }

    @Test
    void onlyTheScrapeTokenOpensTheEndpoint() throws Exception {
        assertThat(send("GET", "/actuator/prometheus", null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/actuator/prometheus", TOKEN + "x", null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/actuator/prometheus", ApiKeySecret.generate(UUID.randomUUID()).token(), null).statusCode())
            .isEqualTo(401);
        String body = scrape();
        assertThat(body).contains("jvm_memory_used_bytes").contains("application=\"asaa-cloud\"")
            .contains("asaa_provisioning_operations_active{");
        // The token opens metrics only, never the API.
        assertThat(send("GET", "/api/v1/me", TOKEN, null).statusCode()).isEqualTo(401);
    }

    @Test
    void apiKeyUseAndFinishedOperationsAreCounted() throws Exception {
        String subject = "owner-" + UUID.randomUUID();
        AppUser owner = users.resolve(Jwt.withTokenValue("t").header("alg", "none")
            .issuer("https://idp.test/realms/asaa").subject(subject).build());
        String slug = "met-" + UUID.randomUUID().toString().substring(0, 8);
        UUID org = tenancy.createOrganization(owner, slug, "Metrics").id();
        UUID project = tenancy.createProject(owner, org, "web", "Web").getId();
        UUID account = accounts.create(owner, org, "ci-" + UUID.randomUUID().toString().substring(0, 8), null, Role.MEMBER).id();
        String key = accounts.createKey(owner, org, account, "metrics", 1).secret();

        assertThat(send("GET", "/api/v1/me", ApiKeySecret.generate(UUID.randomUUID()).token(), null).statusCode()).isEqualTo(401);
        HttpResponse<String> created = send("POST", "/api/v1/organizations/" + org + "/projects/" + project + "/resources", key,
            "{\"type\":\"storage.bucket\",\"name\":\"metrics\",\"spec\":{}}", "Idempotency-Key", "metrics-" + slug);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(202);

        Instant deadline = Instant.now().plus(Duration.ofSeconds(30));
        String body = scrape();
        while (!(body.contains("asaa_provisioning_operations_finished_total{")
                && body.contains("asaa_provisioning_operation_duration_seconds_count{")) && Instant.now().isBefore(deadline)) {
            Thread.sleep(200);
            body = scrape();
        }
        assertThat(body)
            .containsPattern("asaa_auth_api_key_attempts_total\\{[^}]*outcome=\"accepted\"[^}]*\\} [1-9]")
            .containsPattern("asaa_auth_api_key_attempts_total\\{[^}]*outcome=\"rejected\"[^}]*\\} [1-9]")
            .containsPattern("asaa_provisioning_operations_finished_total\\{[^}]*kind=\"create\"[^}]*outcome=\"succeeded\"[^}]*\\} [1-9]")
            .contains("asaa_provisioning_operation_duration_seconds_count{");
        // No tenant or user identifiers in metric labels.
        assertThat(body).doesNotContain(org.toString()).doesNotContain(account.toString()).doesNotContain(slug);
    }
}
