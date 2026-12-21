package com.asaa.cloud.iam;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.asaa.cli.Main;
import com.asaa.cloud.PostgresSupport;
import com.asaa.cloud.identity.AppUser;
import com.asaa.cloud.identity.CurrentUserService;
import com.asaa.cloud.tenancy.Role;
import com.asaa.cloud.tenancy.TenancyService;

/**
 * DEV-05 end to end: the real CLI ({@code cli/}) against the running API over HTTP, authenticated with a real
 * service-account API key (IAM-10) through the real security filter chain. Only the setup (a person who creates the
 * organization and the key) goes through services directly, because people sign in through the OIDC provider.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "asaa.cloud.provisioning.operations.poll-interval=PT0.1S")
class CliEndToEndIT {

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

    String orgSlug;
    String apiKey;

    record Result(int code, String out, String err) {
    }

    @BeforeEach
    void setUp() {
        String subject = "owner-" + UUID.randomUUID();
        AppUser owner = users.resolve(Jwt.withTokenValue("t").header("alg", "none")
            .issuer("https://idp.test/realms/asaa").subject(subject).claim("email", subject + "@example.test").build());
        orgSlug = "cli-" + UUID.randomUUID().toString().substring(0, 8);
        UUID org = tenancy.createOrganization(owner, orgSlug, "CLI test").id();
        UUID account = accounts.create(owner, org, "ci-" + UUID.randomUUID().toString().substring(0, 8), null, Role.MEMBER).id();
        apiKey = accounts.createKey(owner, org, account, "cli", 1).secret();
    }

    Result cli(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Map<String, String> env = new HashMap<>(Map.of("ASAA_API_URL", "http://localhost:" + port, "ASAA_API_KEY", apiKey));
        int code = Main.run(args, env, new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Result(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    @Test
    void theCliManagesProjectsAndResourcesWithAnApiKey() {
        Result whoami = cli("whoami");
        assertThat(whoami.code()).as(whoami.err()).isZero();
        assertThat(whoami.out()).contains(orgSlug).contains("MEMBER");

        assertThat(cli("projects", "create", "--org", orgSlug, "--slug", "web", "--name", "Web").code()).isZero();
        assertThat(cli("projects", "list", "--org", orgSlug).out()).contains("web");
        assertThat(cli("types", "list").out()).contains("storage.bucket");
        assertThat(cli("providers", "list").out()).contains("local-simulator").contains("true");

        Result created = cli("resources", "create", "--org", orgSlug, "--project", "web", "--type", "storage.bucket",
            "--name", "assets", "--set", "writeRole=ADMIN", "--idempotency-key", "cli-e2e-" + orgSlug, "--wait");
        assertThat(created.code()).as(created.err()).isZero();
        assertThat(created.out()).contains("CREATE").contains("SUCCEEDED");

        Result listed = cli("-o", "json", "resources", "list", "--org", orgSlug, "--project", "web");
        assertThat(listed.code()).isZero();
        List<?> resources = (List<?>) com.asaa.cli.Json.parse(listed.out());
        assertThat(resources).hasSize(1);
        Map<?, ?> bucket = (Map<?, ?>) resources.get(0);
        assertThat(bucket.get("state")).isEqualTo("ACTIVE");
        // Buckets come from the object store provider: real storage, not the simulator.
        assertThat(bucket.get("simulated")).isEqualTo(false);
        assertThat(bucket.get("provider")).isEqualTo("object-store");
        assertThat(((Map<?, ?>) bucket.get("spec")).get("writeRole")).isEqualTo("ADMIN");

        // Replaying the same Idempotency-Key does not create a second resource.
        Result replay = cli("resources", "create", "--org", orgSlug, "--project", "web", "--type", "storage.bucket",
            "--name", "assets", "--set", "writeRole=ADMIN", "--idempotency-key", "cli-e2e-" + orgSlug);
        assertThat(replay.code()).as(replay.err()).isZero();
        assertThat(cli("resources", "list", "--org", orgSlug, "--project", "web").out().lines().count()).isEqualTo(2);

        Result deleted = cli("resources", "delete", "--org", orgSlug, "--project", "web", (String) bucket.get("id"), "--wait");
        assertThat(deleted.code()).as(deleted.err()).isZero();
        assertThat(deleted.out()).contains("DELETE").contains("SUCCEEDED");
        assertThat(cli("resources", "list", "--org", orgSlug, "--project", "web").out()).contains("(none)");
    }

    @Test
    void theApiDecidesWhatTheKeyMayDo() {
        // MEMBER key: the audit log needs ADMIN, so the API refuses (exit 1) and the CLI shows why.
        Result audit = cli("audit", "list", "--org", orgSlug);
        assertThat(audit.code()).isEqualTo(1);
        assertThat(audit.err()).contains("403");

        Result valid = cli("whoami");
        assertThat(valid.code()).isZero();
        apiKey = apiKey.substring(0, apiKey.length() - 2) + (apiKey.endsWith("AA") ? "BB" : "AA");
        Result rejected = cli("whoami");
        assertThat(rejected.code()).isEqualTo(3);
        assertThat(rejected.err()).contains("Not authenticated");
    }
}
