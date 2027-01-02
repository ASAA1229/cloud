package com.asaa.cloud.provisioning;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.asaa.cloud.PostgresSupport;
import com.jayway.jsonpath.JsonPath;
import org.springframework.context.annotation.Import;
import com.asaa.cloud.contract.ContractValidation;

/**
 * The background worker against a real PostgreSQL, with a scripted test provider instead of the simulator.
 * The provider's behaviour is chosen by the resource name prefix (see {@link ScriptedProvider}).
 */
@SpringBootTest(properties = {
    "asaa.cloud.provisioning.local-simulator.enabled=false",
    "asaa.cloud.storage.object-store.enabled=false",
    "asaa.cloud.provisioning.operations.poll-interval=PT0.05S",
    "asaa.cloud.provisioning.operations.max-attempts=3",
    "asaa.cloud.provisioning.operations.call-timeout=PT3S",
    "asaa.cloud.provisioning.operations.backoff-base=PT1S",
    "asaa.cloud.provisioning.operations.backoff-max=PT4S",
    "asaa.cloud.provisioning.operations.deadline=PT2M"})
@AutoConfigureMockMvc
@Import(ContractValidation.class)
class OperationWorkerIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    /**
     * flaky-*: temporary failure on the first two calls, then success. broken-*: permanent failure.
     * down-*: always a temporary failure. hang-*: never answers. slow-*: waits until the test opens its gate.
     */
    static class ScriptedProvider implements ProviderAdapter {
        static final Map<String, CountDownLatch> GATES = new ConcurrentHashMap<>();
        final Map<UUID, AtomicInteger> calls = new ConcurrentHashMap<>();

        @Override
        public String id() {
            return "test-scripted";
        }

        @Override
        public String displayName() {
            return "Scripted test provider";
        }

        @Override
        public boolean simulated() {
            return true;
        }

        @Override
        public Set<String> supportedTypes() {
            return Set.of(ResourceCatalog.COMPUTE_VM, ResourceCatalog.STORAGE_BUCKET);
        }

        @Override
        public Outcome provision(Request request) {
            int call = calls.computeIfAbsent(request.resourceId(), k -> new AtomicInteger()).incrementAndGet();
            String name = request.name();
            try {
                if (name.startsWith("flaky-")) {
                    return call <= 2 ? Outcome.retryLater("busy (call " + call + ")") : Outcome.ok("t-" + request.resourceId());
                }
                if (name.startsWith("broken-")) {
                    return Outcome.failed("refused by test provider");
                }
                if (name.startsWith("down-")) {
                    return Outcome.retryLater("provider down");
                }
                if (name.startsWith("hang-")) {
                    Thread.sleep(60_000);
                }
                if (name.startsWith("slow-")) {
                    GATES.computeIfAbsent(name, k -> new CountDownLatch(1)).await(30, TimeUnit.SECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Outcome.retryLater("interrupted");
            }
            return Outcome.ok("t-" + request.resourceId());
        }

        @Override
        public Outcome deprovision(String providerResourceId, String type) {
            return Outcome.ok(providerResourceId);
        }
    }

    @TestConfiguration
    static class Providers {
        @Bean
        ScriptedProvider scriptedProvider() {
            return new ScriptedProvider();
        }
    }

    @Autowired
    MockMvc mvc;
    private final JdbcTemplate jdbc = PostgresSupport.owner();
    @Autowired
    OperationWorker worker;

    private static final String ISSUER = "https://idp.test/realms/asaa";
    private final RequestPostProcessor alice = user(unique("alice"));
    private String org;
    private String project;

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static RequestPostProcessor user(String subject) {
        return jwt().jwt(j -> j.subject(subject).issuer(ISSUER).claim("email", subject + "@example.test"));
    }

    private String json(org.springframework.test.web.servlet.RequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse().getContentAsString();
    }

    private void setUpTenant() throws Exception {
        org = JsonPath.read(json(post("/api/v1/organizations").with(alice).contentType(MediaType.APPLICATION_JSON)
            .content("{\"slug\":\"" + unique("org") + "\",\"name\":\"x\"}")), "$.id");
        project = JsonPath.read(json(post("/api/v1/organizations/" + org + "/projects").with(alice)
            .contentType(MediaType.APPLICATION_JSON).content("{\"slug\":\"" + unique("prj") + "\",\"name\":\"x\"}")), "$.id");
    }

    private String resources() {
        return "/api/v1/organizations/" + org + "/projects/" + project + "/resources";
    }

    private String operations() {
        return "/api/v1/organizations/" + org + "/operations/";
    }

    /** Creates a VM and returns {resourceId, operationId}. */
    private String[] createVm(String name) throws Exception {
        String body = mvc.perform(post(resources()).with(alice).header("Idempotency-Key", unique("key"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"compute.vm\",\"name\":\"" + name + "\",\"spec\":{\"image\":\"debian-13\"}}"))
            .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        return new String[] {JsonPath.read(body, "$.id"), JsonPath.read(body, "$.activeOperation.id")};
    }

    private String await(String path, Predicate<String> done, String what) throws Exception {
        String body = null;
        for (int i = 0; i < 400; i++) {
            body = json(get(path).with(alice));
            if (done.test(body)) {
                return body;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Timed out waiting for " + what + "; last: " + body);
    }

    private String awaitResource(String id, String state) throws Exception {
        return await(resources() + "/" + id, b -> state.equals(JsonPath.read(b, "$.state")), "resource " + state);
    }

    private String awaitOperation(String opId, Predicate<String> done) throws Exception {
        return await(operations() + opId, done, "operation " + opId);
    }

    private static Predicate<String> opState(String state) {
        return b -> state.equals(JsonPath.read(b, "$.state"));
    }

    @Test
    void temporaryFailuresAreRetriedUntilTheProviderSucceeds() throws Exception {
        setUpTenant();
        String[] vm = createVm(unique("flaky"));
        awaitResource(vm[0], "ACTIVE");
        String op = json(get(operations() + vm[1]).with(alice));
        assertEquals("SUCCEEDED", JsonPath.read(op, "$.state"));
        assertEquals(3, (int) JsonPath.read(op, "$.attempts"));
    }

    @Test
    void permanentFailureFailsAtOnceAndTheResourceCanBeDeleted() throws Exception {
        setUpTenant();
        String[] vm = createVm(unique("broken"));
        String failed = awaitResource(vm[0], "FAILED");
        assertEquals("refused by test provider", JsonPath.read(failed, "$.failureReason"));
        mvc.perform(get(operations() + vm[1]).with(alice))
            .andExpect(jsonPath("$.state").value("FAILED")).andExpect(jsonPath("$.attempts").value(1));
        // Never created at the provider, so deletion completes immediately.
        mvc.perform(delete(resources() + "/" + vm[0]).with(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$.state").value("DELETED"));
    }

    @Test
    void attemptsAreBoundedForAProviderThatStaysDown() throws Exception {
        setUpTenant();
        String[] vm = createVm(unique("down"));
        awaitResource(vm[0], "FAILED");
        mvc.perform(get(operations() + vm[1]).with(alice))
            .andExpect(jsonPath("$.state").value("FAILED"))
            .andExpect(jsonPath("$.attempts").value(3))
            .andExpect(jsonPath("$.lastError").value(containsString("gave up after 3 attempts")));
    }

    @Test
    void aHungProviderCallTimesOut() throws Exception {
        setUpTenant();
        String[] vm = createVm(unique("hang"));
        String failed = awaitResource(vm[0], "FAILED");
        assertTrue(((String) JsonPath.read(failed, "$.failureReason")).contains("timed out after 3000 ms"));
    }

    @Test
    void cancellingAQueuedOrRetryingCreateStopsIt() throws Exception {
        setUpTenant();
        String[] vm = createVm(unique("down"));
        // Wait for the first failed attempt; the operation is then PENDING until its retry.
        awaitOperation(vm[1], b -> (int) JsonPath.read(b, "$.attempts") >= 1 && "PENDING".equals(JsonPath.read(b, "$.state")));
        mvc.perform(post(operations() + vm[1] + "/cancel").with(alice)).andExpect(status().isOk());
        // Usually cancelled at once; if the retry had just started, the worker cancels it after that attempt.
        awaitOperation(vm[1], opState("CANCELLED"));
        String resource = awaitResource(vm[0], "FAILED");
        assertTrue(((String) JsonPath.read(resource, "$.failureReason")).startsWith("Cancelled"));
        mvc.perform(post(operations() + vm[1] + "/cancel").with(alice)).andExpect(status().isConflict());
    }

    @Test
    void cancellingARunningCreateLosesToAProviderThatAlreadySucceeded() throws Exception {
        setUpTenant();
        String name = unique("slow");
        CountDownLatch gate = ScriptedProvider.GATES.computeIfAbsent(name, k -> new CountDownLatch(1));
        String[] vm = createVm(name);
        awaitOperation(vm[1], opState("RUNNING"));

        mvc.perform(post(operations() + vm[1] + "/cancel").with(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$.state").value("RUNNING"))
            .andExpect(jsonPath("$.cancelRequested").value(true));
        // A delete cannot start while the create is still running.
        mvc.perform(delete(resources() + "/" + vm[0]).with(alice)).andExpect(status().isConflict());

        gate.countDown();
        awaitResource(vm[0], "ACTIVE");
        mvc.perform(get(operations() + vm[1]).with(alice))
            .andExpect(jsonPath("$.state").value("SUCCEEDED"))
            .andExpect(jsonPath("$.lastError").value(containsString("Cancellation arrived after")));

        // Delete operations cannot be cancelled.
        String deleting = json(delete(resources() + "/" + vm[0]).with(alice));
        String deleteOp = JsonPath.read(deleting, "$.activeOperation.id");
        mvc.perform(post(operations() + deleteOp + "/cancel").with(alice)).andExpect(status().isConflict());
        awaitResource(vm[0], "DELETED");
    }

    @Test
    void anOperationWhoseWorkerDiedIsReclaimedAndTheStaleResultIsDropped() throws Exception {
        setUpTenant();
        String name = unique("slow");
        CountDownLatch gate = ScriptedProvider.GATES.computeIfAbsent(name, k -> new CountDownLatch(1));
        String[] vm = createVm(name);
        awaitOperation(vm[1], opState("RUNNING"));

        // Simulate the first worker dying: its lease expires while its call is still blocked.
        jdbc.update("UPDATE resource_operation SET lease_until = now() - interval '1 second' WHERE id = ?::uuid", vm[1]);
        Thread second = Thread.ofVirtual().start(worker::runOne); // a second worker instance reclaims it
        awaitOperation(vm[1], b -> (int) JsonPath.read(b, "$.attempts") == 2);

        gate.countDown(); // both calls now return; only attempt 2 may record its result
        second.join(10_000);
        awaitResource(vm[0], "ACTIVE");
        mvc.perform(get(operations() + vm[1]).with(alice))
            .andExpect(jsonPath("$.state").value("SUCCEEDED"))
            .andExpect(jsonPath("$.attempts").value(2));
    }
}
