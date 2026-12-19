package com.asaa.cloud.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.asaa.cloud.PostgresSupport;
import com.asaa.cloud.sdk.ApiClient;
import com.asaa.cloud.sdk.ApiException;
import com.asaa.cloud.sdk.api.PlatformApi;
import com.asaa.cloud.sdk.api.PoliciesAndApprovalsApi;
import com.asaa.cloud.sdk.api.ProvisioningApi;
import com.asaa.cloud.sdk.api.TenancyApi;
import com.asaa.cloud.sdk.model.ApprovalRule;
import com.asaa.cloud.sdk.model.ApprovalView;
import com.asaa.cloud.sdk.model.CommentRequest;
import com.asaa.cloud.sdk.model.CreateRequest;
import com.asaa.cloud.sdk.model.CreateResourceRequest;
import com.asaa.cloud.sdk.model.OperationView;
import com.asaa.cloud.sdk.model.OrganizationView;
import com.asaa.cloud.sdk.model.Problem;
import com.asaa.cloud.sdk.model.ProjectView;
import com.asaa.cloud.sdk.model.ProvisioningPolicy;
import com.asaa.cloud.sdk.model.ResourceView;
import com.asaa.cloud.sdk.model.RoleRequest;
import com.asaa.cloud.sdk.model.Usage;

/**
 * The generated Java SDK (sdk/java, DEV-06) against the running service over real HTTP: proves the contract
 * is usable by a client, not just self-consistent. The SDK is generated from the committed contract in the
 * generate-test-sources phase with sdk/java/generator-config.json.
 *
 * Tokens: the identity provider is replaced by a decoder that accepts only "sdk-test-token.&lt;subject&gt;", so the
 * whole HTTP path (bearer header, resource server, user provisioning) runs without Keycloak.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "asaa.cloud.provisioning.operations.poll-interval=PT0.1S")
@Import(SdkClientIT.TestTokens.class)
class SdkClientIT {

    private static final String ISSUER = "https://idp.test/realms/asaa";
    private static final String TOKEN_PREFIX = "sdk-test-token.";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    @TestConfiguration
    static class TestTokens {
        @Bean
        @Primary
        JwtDecoder testTokenDecoder() {
            return token -> {
                if (!token.startsWith(TOKEN_PREFIX)) {
                    throw new BadJwtException("Not a test token");
                }
                String subject = token.substring(TOKEN_PREFIX.length());
                Instant now = Instant.now();
                return Jwt.withTokenValue(token).header("alg", "none").subject(subject).issuer(ISSUER)
                    .claim("email", subject + "@example.test").issuedAt(now).expiresAt(now.plusSeconds(300)).build();
            };
        }
    }

    @LocalServerPort
    int port;

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** A client as an application would configure it: base URI plus a bearer token (none for anonymous). */
    private ApiClient client(String subject) {
        ApiClient client = new ApiClient().setScheme("http").setHost("localhost").setPort(port);
        if (subject != null) {
            client.setRequestInterceptor(request -> request.header("Authorization", "Bearer " + TOKEN_PREFIX + subject));
        }
        return client;
    }

    private Problem problemOf(ApiException e) throws Exception {
        return client(null).getObjectMapper().readValue(e.getResponseBody(), Problem.class);
    }

    private static <T> T await(String what, Supplier<T> poll, java.util.function.Predicate<T> done) throws Exception {
        T last = null;
        for (int i = 0; i < 100; i++) {
            last = poll.get();
            if (done.test(last)) {
                return last;
            }
            Thread.sleep(100);
        }
        throw new AssertionError(what + " never happened; last: " + last);
    }

    private interface Call<T> {
        T call() throws ApiException;
    }

    private static <T> Supplier<T> unchecked(Call<T> call) {
        return () -> {
            try {
                return call.call();
            } catch (ApiException e) {
                throw new AssertionError("HTTP " + e.getCode() + ": " + e.getResponseBody(), e);
            }
        };
    }

    private static CreateResourceRequest vm(String name, int vcpus) {
        return new CreateResourceRequest().type("compute.vm").name(name).spec(Map.of("image", "debian-13", "vcpus", vcpus));
    }

    @Test
    void publicEndpointsNeedNoTokenAndTheRestRequireOne() throws Exception {
        PlatformApi platform = new PlatformApi(client(null));
        assertThat(platform.getPlatformOverview()).containsEntry("platform", "ASAA Cloud");
        assertThat(platform.getServiceManifest()).isNotEmpty();

        assertThatThrownBy(() -> new TenancyApi(client(null)).getMe())
            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo(401));
    }

    @Test
    void tenancyAndProvisioningLifecycleThroughTheSdk() throws Exception {
        String alice = unique("alice");
        TenancyApi tenancy = new TenancyApi(client(alice));
        ProvisioningApi provisioning = new ProvisioningApi(client(alice));

        assertThat(tenancy.getMe().getEmail()).isEqualTo(alice + "@example.test");
        OrganizationView org = tenancy.createOrganization(new CreateRequest().slug(unique("org")).name("SDK org"));
        assertThat(org.getRole()).isEqualTo(OrganizationView.RoleEnum.OWNER);
        ProjectView project = tenancy.createProject(org.getId(), new CreateRequest().slug(unique("prj")).name("SDK project"));
        assertThat(tenancy.listProjects(org.getId())).extracting(ProjectView::getId).contains(project.getId());

        assertThat(provisioning.listProviders()).anySatisfy(p -> assertThat(p.getSimulated()).isTrue());
        assertThat(provisioning.listResourceTypes()).extracting(t -> t.getType()).contains("compute.vm", "storage.bucket");

        // create is asynchronous: 202 with the queued operation, then the worker provisions it
        String key = UUID.randomUUID().toString();
        ResourceView created = provisioning.createResource(org.getId(), project.getId(), key, vm(unique("vm"), 2));
        assertThat(created.getActiveOperation()).isNotNull();
        OperationView done = await("create operation finished",
            unchecked(() -> provisioning.getOperation(org.getId(), created.getActiveOperation().getId())),
            op -> op.getState() == OperationView.StateEnum.SUCCEEDED);
        assertThat(done.getKind()).isEqualTo(OperationView.KindEnum.CREATE);
        ResourceView active = provisioning.getResource(org.getId(), project.getId(), created.getId());
        assertThat(active.getState()).isEqualTo(ResourceView.StateEnum.ACTIVE);
        assertThat(active.getSimulated()).isTrue();

        // the same Idempotency-Key replays the original resource instead of creating another
        ResourceView replay = provisioning.createResource(org.getId(), project.getId(), key,
            vm(created.getName(), 2));
        assertThat(replay.getId()).isEqualTo(created.getId());

        List<Usage> quotas = provisioning.listQuotas(org.getId());
        assertThat(quotas).anySatisfy(u -> {
            assertThat(u.getMetric()).isEqualTo("compute.vm.count");
            assertThat(u.getUsed()).isEqualTo(1L);
        });

        provisioning.deleteResource(org.getId(), project.getId(), created.getId());
        await("resource deleted", unchecked(() -> provisioning.getResource(org.getId(), project.getId(), created.getId())),
            r -> r.getState() == ResourceView.StateEnum.DELETED);
        assertThat(provisioning.listResourceOperations(org.getId(), project.getId(), created.getId()))
            .extracting(OperationView::getKind).contains(OperationView.KindEnum.CREATE, OperationView.KindEnum.DELETE);
    }

    @Test
    void errorsArriveAsProblemDetails() throws Exception {
        String alice = unique("alice");
        String mallory = unique("mallory");
        OrganizationView org = new TenancyApi(client(alice))
            .createOrganization(new CreateRequest().slug(unique("org")).name("x"));

        // a non-member cannot even learn that the organization exists
        ApiException notFound = catchApi(() -> new TenancyApi(client(mallory)).getOrganization(org.getId()));
        assertThat(notFound.getCode()).isEqualTo(404);
        assertThat(notFound.getResponseHeaders().firstValue("Content-Type")).hasValueSatisfying(
            v -> assertThat(v).startsWith("application/problem+json"));
        assertThat(problemOf(notFound).getStatus()).isEqualTo(404);

        ApiException invalid = catchApi(() -> new TenancyApi(client(alice))
            .createOrganization(new CreateRequest().slug("Not A Slug!").name("x")));
        assertThat(invalid.getCode()).isEqualTo(400);
        assertThat(problemOf(invalid).getTitle()).isNotBlank();
    }

    @Test
    void policyApprovalFlowThroughTheSdk() throws Exception {
        String alice = unique("alice");
        String bob = unique("bob");
        TenancyApi aliceTenancy = new TenancyApi(client(alice));
        OrganizationView org = aliceTenancy.createOrganization(new CreateRequest().slug(unique("org")).name("x"));
        ProjectView project = aliceTenancy.createProject(org.getId(), new CreateRequest().slug(unique("prj")).name("x"));
        UUID bobId = new TenancyApi(client(bob)).getMe().getId();
        aliceTenancy.setMemberRole(org.getId(), bobId, new RoleRequest().role(RoleRequest.RoleEnum.ADMIN));

        PoliciesAndApprovalsApi alicePolicies = new PoliciesAndApprovalsApi(client(alice));
        var policy = alicePolicies.putPolicy(org.getId(),
            new ProvisioningPolicy().approval(new ApprovalRule().vcpusAbove(2)));
        assertThat(policy.getIsDefault()).isFalse();
        assertThat(policy.getPolicy().getApproval().getVcpusAbove()).isEqualTo(2);
        assertThat(policy.getPolicy().getAllowedTypes()).isNull();

        ProvisioningApi aliceProvisioning = new ProvisioningApi(client(alice));
        ResourceView big = aliceProvisioning.createResource(org.getId(), project.getId(), UUID.randomUUID().toString(),
            vm(unique("big"), 4));
        assertThat(big.getState()).isEqualTo(ResourceView.StateEnum.AWAITING_APPROVAL);
        ApprovalView pending = big.getPendingApproval();
        assertThat(pending.getState()).isEqualTo(ApprovalView.StateEnum.PENDING);

        // separation of duties: the requester cannot approve their own request
        ApiException self = catchApi(() -> alicePolicies.approveRequest(org.getId(), pending.getId(), new CommentRequest()));
        assertThat(self.getCode()).isEqualTo(403);

        ApprovalView approved = new PoliciesAndApprovalsApi(client(bob))
            .approveRequest(org.getId(), pending.getId(), new CommentRequest().comment("ok"));
        assertThat(approved.getState()).isEqualTo(ApprovalView.StateEnum.APPROVED);
        assertThat(approved.getDecidedBy()).isEqualTo(bobId);
        await("approved resource provisioned",
            unchecked(() -> aliceProvisioning.getResource(org.getId(), project.getId(), big.getId())),
            r -> r.getState() == ResourceView.StateEnum.ACTIVE);
        assertThat(alicePolicies.listApprovals(org.getId(), "APPROVED")).extracting(ApprovalView::getId)
            .contains(pending.getId());
    }

    /**
     * The TypeScript SDK (sdk/typescript) against the same running service: runs its compiled smoke script with Node.
     * Skipped when the SDK has not been built, unless ASAA_REQUIRE_TS_SDK=true (CI sets it, so CI cannot skip it).
     */
    @Test
    void typescriptSdkAgainstTheRunningService() throws Exception {
        Path smoke = Path.of("sdk", "typescript", "dist", "smoke.js");
        if (!Files.isRegularFile(smoke)) {
            String hint = "build it: ./mvnw -f sdk/typescript/pom.xml generate-sources, then npm install and npm run build in sdk/typescript";
            if (Boolean.parseBoolean(System.getenv("ASAA_REQUIRE_TS_SDK"))) {
                fail("TypeScript SDK is not built; " + hint);
            }
            Assumptions.abort("TypeScript SDK is not built; " + hint);
        }
        Path node = nodeExecutable();
        ProcessBuilder builder = new ProcessBuilder(node.toString(), smoke.toAbsolutePath().toString()).redirectErrorStream(true);
        builder.environment().put("ASAA_CLOUD_URL", "http://localhost:" + port);
        builder.environment().put("ASAA_CLOUD_TOKEN_PREFIX", TOKEN_PREFIX);
        Process process = builder.start();
        process.getOutputStream().close();
        var output = new java.io.ByteArrayOutputStream();
        Thread pump = Thread.ofVirtual().start(() -> {
            try {
                process.getInputStream().transferTo(output);
            } catch (java.io.IOException ignored) {
                // the process ended
            }
        });
        if (!process.waitFor(Duration.ofSeconds(90).toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)) {
            process.destroyForcibly();
            fail("TypeScript SDK smoke timed out");
        }
        pump.join(Duration.ofSeconds(5));
        String log = output.toString(StandardCharsets.UTF_8);
        assertThat(process.exitValue()).as(log).isZero();
        assertThat(log).contains("TypeScript SDK smoke: OK");
    }

    /** Node as an absolute path (NODE, else the first node on PATH), so no relative command is ever executed. */
    private static Path nodeExecutable() {
        String explicit = System.getenv("NODE");
        if (explicit != null && Path.of(explicit).isAbsolute() && Files.isExecutable(Path.of(explicit))) {
            return Path.of(explicit);
        }
        String name = System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win") ? "node.exe" : "node";
        for (String dir : System.getenv().getOrDefault("PATH", "").split(java.io.File.pathSeparator)) {
            if (dir.isBlank()) {
                continue;
            }
            Path candidate = Path.of(dir).toAbsolutePath().resolve(name);
            if (Files.isExecutable(candidate)) {
                return candidate;
            }
        }
        return fail("Node.js is required to run the TypeScript SDK smoke but was not found on PATH");
    }

    private static ApiException catchApi(Call<?> call) {
        try {
            call.call();
        } catch (ApiException e) {
            return e;
        }
        throw new AssertionError("Expected the call to fail");
    }
}
