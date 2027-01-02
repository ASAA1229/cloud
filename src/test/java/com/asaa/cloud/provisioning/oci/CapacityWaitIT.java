package com.asaa.cloud.provisioning.oci;

import static com.asaa.cloud.ApiTestSupport.body;
import static com.asaa.cloud.ApiTestSupport.idOf;
import static com.asaa.cloud.ApiTestSupport.person;
import static com.asaa.cloud.ApiTestSupport.resources;
import static com.asaa.cloud.ApiTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.asaa.cloud.ApiTestSupport;
import com.asaa.cloud.CloudApplication;
import com.asaa.cloud.PostgresSupport;
import com.asaa.cloud.contract.ContractValidation;
import com.asaa.cloud.provisioning.ProviderAdapter;
import com.asaa.cloud.provisioning.WorkerControl;
import com.jayway.jsonpath.JsonPath;

/**
 * Waiting for a free Oracle machine, with the real adapter against a {@link FakeOci} of its own. The background worker of
 * this context is off: every try is made by the test, and "ten minutes later" is a changed row, so nothing here depends
 * on timing.
 */
@SpringBootTest(properties = {
    "asaa.cloud.provisioning.local-simulator.enabled=false",
    "asaa.cloud.storage.object-store.enabled=false",
    "asaa.cloud.provisioning.operations.worker-enabled=false"})
@AutoConfigureMockMvc
@Import(ContractValidation.class)
class CapacityWaitIT {

    static final FakeOci ORACLE = new FakeOci();
    private static final FakeOci.Refusal TOO_MANY = new FakeOci.Refusal(429, "TooManyRequests", "User-rate limit exceeded.", null);

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    @TestConfiguration
    static class Oracle {
        @Bean
        ProviderAdapter oracleWithoutCapacity() {
            return TestOci.provider("oci-capacity-test", ORACLE);
        }
    }

    @Autowired
    MockMvc mvc;
    private final JdbcTemplate jdbc = PostgresSupport.owner();
    @Autowired
    ApplicationContext context;
    @Autowired
    Environment environment;
    @Autowired
    @Qualifier("oracleWithoutCapacity")
    ProviderAdapter oracle;

    private final RequestPostProcessor alice = person(unique("alice"));
    private ApiTestSupport api;
    private String org;
    private String project;

    @BeforeEach
    void aSubnetAndNoCapacity() throws Exception {
        api = new ApiTestSupport(mvc);
        org = api.createOrg(alice);
        project = api.createProject(alice, org);
        TestOci.allow(org);
        ORACLE.slowness = 0;
        ORACLE.launches.clear();
        created("{\"type\":\"network.vpc\",\"name\":\"net-1\"}");
        created("{\"type\":\"network.subnet\",\"name\":\"sub-1\",\"spec\":{\"network\":\"net-1\",\"cidr\":\"10.0.1.0/24\"}}");
        ORACLE.refuseLaunches = FakeOci.Refusal.NO_CAPACITY;
    }

    /** The free allowance is shared by all tests of this class, so none may leave a machine behind. */
    @AfterEach
    void removeMachines() {
        ORACLE.refuseLaunches = null;
        ORACLE.launchGate = null;
        ((OciProvider) oracle).callBudget = Duration.ofSeconds(22);
        ORACLE.live("instances").forEach(m -> m.put("lifecycleState", "TERMINATED"));
        jdbc.update("UPDATE cloud_resource SET state = 'DELETED' WHERE provider_id = 'oci-capacity-test'");
        jdbc.update("DELETE FROM resource_operation WHERE provider_id = 'oci-capacity-test'");
    }

    private void created(String json) throws Exception {
        String id = idOf(api.create(alice, org, project, json).andExpect(status().isAccepted()));
        work();
        assertThat((String) JsonPath.read(resource(id), "$.state")).isEqualTo("ACTIVE");
    }

    private String createMachine() throws Exception {
        return createMachine(alice);
    }

    private String createMachine(RequestPostProcessor who) throws Exception {
        return idOf(api.create(who, org, project, "{\"type\":\"compute.vm\",\"name\":\"web-1\",\"spec\":{\"subnet\":\"sub-1\",\"sshPublicKey\":\""
            + OciProviderTest.KEY + "\"}}").andExpect(status().isAccepted()));
    }

    private String resource(String id) throws Exception {
        return body(mvc.perform(get(resources(org, project) + "/" + id).with(alice)).andExpect(status().isOk()));
    }

    private void due(String resourceId) {
        jdbc.update("UPDATE resource_operation SET next_attempt_at = now() - interval '1 second' WHERE resource_id = ?::uuid AND state = 'PENDING'", resourceId);
    }

    private void work() {
        while (WorkerControl.runOne(context)) {
            // until nothing is due
        }
    }

    private void nextTry(String resourceId) {
        due(resourceId);
        work();
    }

    private static Duration pause(String resource) {
        return Duration.between(Instant.now(), Instant.parse(JsonPath.read(resource, "$.activeOperation.nextAttemptAt")));
    }

    private static void assertWaiting(String resource) {
        assertThat((String) JsonPath.read(resource, "$.state")).isEqualTo("PROVISIONING");
        assertThat((Boolean) JsonPath.read(resource, "$.activeOperation.waitingForCapacity")).isTrue();
        assertThat((String) JsonPath.read(resource, "$.activeOperation.lastError")).contains("no free machine");
        assertThat(pause(resource)).isBetween(Duration.ofMinutes(7), Duration.ofMinutes(12));
    }

    @Test
    void aMachineIsCreatedOnceCapacityIsFree() throws Exception {
        String id = createMachine();
        work();
        String waiting = resource(id);
        assertWaiting(waiting);
        Instant created = Instant.parse(JsonPath.read(waiting, "$.activeOperation.createdAt"));
        Instant until = Instant.parse(JsonPath.read(waiting, "$.activeOperation.deadlineAt"));
        assertThat(Duration.between(created, until)).isEqualTo(Duration.ofHours(24));
        // Many more tries than an operation has attempts, and the end of the wait never moves.
        for (int i = 0; i < 12; i++) {
            nextTry(id);
            assertWaiting(resource(id));
            assertThat(Instant.parse(JsonPath.read(resource(id), "$.activeOperation.deadlineAt"))).isEqualTo(until);
        }
        ORACLE.refuseLaunches = null;
        ORACLE.slowness = 3;
        nextTry(id);
        // Accepted: no longer waiting for capacity, and the usual time limit applies to the start.
        String starting = resource(id);
        assertThat((Boolean) JsonPath.read(starting, "$.activeOperation.waitingForCapacity")).isFalse();
        assertThat(Instant.parse(JsonPath.read(starting, "$.activeOperation.deadlineAt"))).isBefore(Instant.now().plus(Duration.ofMinutes(16)));
        for (int i = 0; i < 5; i++) {
            nextTry(id);
        }
        assertThat((String) JsonPath.read(resource(id), "$.state")).isEqualTo("ACTIVE");
        assertThat(ORACLE.launches).hasSize(1);
        assertThat(ORACLE.live("instances")).hasSize(1);
    }

    @Test
    void tooManyRequestsWhileWaitingKeepsWaitingAndHonoursRetryAfter() throws Exception {
        String id = createMachine();
        work();
        ORACLE.refuseLaunches = TOO_MANY;
        for (int i = 0; i < 7; i++) {
            nextTry(id);
            assertWaiting(resource(id));
        }
        ORACLE.refuseLaunches = new FakeOci.Refusal(429, "TooManyRequests", "x", "3600");
        nextTry(id);
        assertThat(pause(resource(id))).isBetween(Duration.ofMinutes(59), Duration.ofMinutes(60));
    }

    @Test
    void tooManyRequestsWithoutAWaitFailsAsBeforeButNamesTheFirstCause() throws Exception {
        ORACLE.refuseLaunches = new FakeOci.Refusal(500, "InternalError", "Something broke", null);
        String id = createMachine();
        work();
        ORACLE.refuseLaunches = TOO_MANY;
        for (int i = 0; i < 4; i++) {
            nextTry(id);
        }
        String failed = resource(id);
        assertThat((String) JsonPath.read(failed, "$.state")).isEqualTo("FAILED");
        assertThat((String) JsonPath.read(failed, "$.failureReason"))
            .startsWith("Oracle Cloud is busy or temporarily unavailable (gave up after 5 attempts");
    }

    @Test
    void waitingCanBeCancelled() throws Exception {
        String id = createMachine();
        work();
        String op = JsonPath.read(resource(id), "$.activeOperation.id");
        mvc.perform(post("/api/v1/organizations/" + org + "/operations/" + op + "/cancel").with(alice)).andExpect(status().isOk());
        assertThat((String) JsonPath.read(resource(id), "$.state")).isEqualTo("FAILED");
        ORACLE.refuseLaunches = null;
        nextTry(id);
        assertThat(ORACLE.launches).isEmpty();
    }

    @Test
    void waitingCanBeDeletedInOneStep() throws Exception {
        String id = createMachine();
        work();
        mvc.perform(delete(resources(org, project) + "/" + id).with(alice)).andExpect(status().isAccepted());
        ORACLE.refuseLaunches = null;
        work();
        assertThat((String) JsonPath.read(resource(id), "$.state")).isEqualTo("DELETED");
        assertThat(ORACLE.launches).isEmpty();
    }

    @Test
    void deletingDuringATryAlsoRemovesTheMachineThatTryCreates() throws Exception {
        String id = createMachine();
        work();
        ORACLE.refuseLaunches = null;
        ORACLE.launchGate = new CountDownLatch(1);
        due(id);
        long before = ORACLE.count("POST", "/instances");
        Thread running = Thread.ofVirtual().start(this::work);
        for (int i = 0; i < 200 && ORACLE.count("POST", "/instances") == before; i++) {
            Thread.sleep(25);
        }
        assertThat((String) JsonPath.read(resource(id), "$.activeOperation.state")).isEqualTo("RUNNING");
        mvc.perform(delete(resources(org, project) + "/" + id).with(alice)).andExpect(status().isAccepted());
        // Not before the running try can no longer create anything.
        String deleting = resource(id);
        assertThat((String) JsonPath.read(deleting, "$.activeOperation.kind")).isEqualTo("DELETE");
        assertThat(pause(deleting)).isGreaterThan(Duration.ofSeconds(30));
        ORACLE.launchGate.countDown();
        running.join(20_000);
        assertThat(ORACLE.live("instances")).hasSize(1);
        assertThat((String) JsonPath.read(resource(id), "$.state")).isEqualTo("DELETING");
        nextTry(id);
        nextTry(id);
        assertThat((String) JsonPath.read(resource(id), "$.state")).isEqualTo("DELETED");
        assertThat(ORACLE.live("instances")).isEmpty();
    }

    @Test
    void theWaitEndsAfterADayWithTheRealCause() throws Exception {
        String id = createMachine();
        work();
        // The last try, five minutes before the end: another pause would not fit.
        jdbc.update("UPDATE resource_operation SET capacity_wait_until = now() + interval '5 minutes', deadline_at = now() + interval '5 minutes' WHERE resource_id = ?::uuid", id);
        ORACLE.refuseLaunches = TOO_MANY;
        nextTry(id);
        String failed = resource(id);
        assertThat((String) JsonPath.read(failed, "$.state")).isEqualTo("FAILED");
        assertThat((String) JsonPath.read(failed, "$.failureReason")).contains("no free machine").contains("kept trying").doesNotContain("fewer requests");
    }

    @Test
    void aServerThatSleptPastTheEndReportsTheRealCauseToo() throws Exception {
        String id = createMachine();
        work();
        jdbc.update("UPDATE resource_operation SET deadline_at = now() - interval '1 minute' WHERE resource_id = ?::uuid", id);
        ORACLE.refuseLaunches = null;
        nextTry(id);
        assertThat((String) JsonPath.read(resource(id), "$.failureReason")).contains("no free machine");
        assertThat(ORACLE.launches).isEmpty();
    }

    private void expire(String resourceId) {
        jdbc.update("UPDATE resource_operation SET deadline_at = now() - interval '1 minute' WHERE resource_id = ?::uuid", resourceId);
    }

    /** The next try launches the machine, but its answer is lost. */
    private void launchWithoutAnAnswer(String resourceId) {
        ORACLE.refuseLaunches = null;
        ORACLE.failAfterDoing("POST", "/instances");
        nextTry(resourceId);
        assertThat(ORACLE.launches).hasSize(1);
    }

    private long audited(String action, String outcome, String targetId) {
        return jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action = ? AND outcome = ? AND target_id = ?", Long.class,
            action, outcome, targetId);
    }

    @Test
    void aMachineWhoseAnswerWasLostIsFoundAfterTheEndOfTheWait() throws Exception {
        String id = createMachine();
        work();
        launchWithoutAnAnswer(id);
        expire(id);
        long launchCalls = ORACLE.count("POST", "/instances");
        nextTry(id);
        String found = resource(id);
        assertThat((String) JsonPath.read(found, "$.state")).isEqualTo("ACTIVE");
        assertThat((String) JsonPath.read(found, "$.address")).isEqualTo("203.0.113.7");
        assertThat(ORACLE.count("POST", "/instances")).isEqualTo(launchCalls);
    }

    @Test
    void aMachineFoundWhileItStartsGetsTheUsualTimeToFinish() throws Exception {
        String id = createMachine();
        work();
        ORACLE.slowness = 3;
        launchWithoutAnAnswer(id);
        expire(id);
        nextTry(id);
        String starting = resource(id);
        assertThat((String) JsonPath.read(starting, "$.state")).isEqualTo("PROVISIONING");
        assertThat((Boolean) JsonPath.read(starting, "$.activeOperation.waitingForCapacity")).isFalse();
        for (int i = 0; i < 5; i++) {
            nextTry(id);
        }
        assertThat((String) JsonPath.read(resource(id), "$.state")).isEqualTo("ACTIVE");
        assertThat(ORACLE.launches).hasSize(1);
    }

    @Test
    void anExpiredCreateWithoutAWaitIsLookedForToo() throws Exception {
        ORACLE.refuseLaunches = null;
        ORACLE.failAfterDoing("POST", "/instances");
        String id = createMachine();
        work();
        expire(id);
        nextTry(id);
        assertThat((String) JsonPath.read(resource(id), "$.state")).isEqualTo("ACTIVE");
        assertThat(ORACLE.launches).hasSize(1);
    }

    /** Also a refusal by Oracle is no proof that nothing exists. */
    @Test
    void whenTheLookFailsNothingIsClaimedAndDeleteRemovesTheMachine() throws Exception {
        String id = createMachine();
        work();
        launchWithoutAnAnswer(id);
        expire(id);
        ORACLE.failNext("GET", "/instances", 404, "NotAuthorizedOrNotFound", "x");
        nextTry(id);
        String failed = resource(id);
        assertThat((String) JsonPath.read(failed, "$.state")).isEqualTo("FAILED");
        assertThat((String) JsonPath.read(failed, "$.failureReason")).contains("no free machine").contains("may exist there")
            .contains("Delete removes it").doesNotContain("none became free");
        mvc.perform(delete(resources(org, project) + "/" + id).with(alice)).andExpect(status().isAccepted());
        for (int i = 0; i < 3; i++) {
            nextTry(id);
        }
        assertThat((String) JsonPath.read(resource(id), "$.state")).isEqualTo("DELETED");
        assertThat(ORACLE.live("instances")).isEmpty();
    }

    @Test
    void aSlowTryDoesNotEndTheWait() throws Exception {
        String id = createMachine();
        work();
        String until = JsonPath.read(resource(id), "$.activeOperation.deadlineAt");
        ((OciProvider) oracle).callBudget = Duration.ofMillis(100);
        nextTry(id);
        String slow = resource(id);
        assertThat((Boolean) JsonPath.read(slow, "$.activeOperation.waitingForCapacity")).isTrue();
        assertThat((String) JsonPath.read(slow, "$.activeOperation.deadlineAt")).isEqualTo(until);
        assertThat((String) JsonPath.read(slow, "$.activeOperation.lastError")).contains("no free machine");
        ((OciProvider) oracle).callBudget = Duration.ofSeconds(22);
        nextTry(id);
        assertWaiting(resource(id));
    }

    @Test
    void aRefusedDeleteLeavesNoAuditEventAboutACancelledWait() throws Exception {
        String id = createMachine();
        work();
        String op = JsonPath.read(resource(id), "$.activeOperation.id");
        jdbc.update("UPDATE cloud_resource SET provider_id = 'switched-off' WHERE id = ?::uuid", id);
        mvc.perform(delete(resources(org, project) + "/" + id).with(alice)).andExpect(status().isConflict());
        jdbc.update("UPDATE cloud_resource SET provider_id = 'oci-capacity-test' WHERE id = ?::uuid", id);
        assertWaiting(resource(id));
        assertThat(audited("operation.cancel", "SUCCESS", op)).isZero();
        mvc.perform(delete(resources(org, project) + "/" + id).with(alice)).andExpect(status().isAccepted());
        assertThat(audited("operation.cancel", "SUCCESS", op)).isEqualTo(1);
        assertThat(audited("resource.delete", "SUCCESS", id)).isEqualTo(1);
    }

    private void policy(String json) throws Exception {
        mvc.perform(put("/api/v1/organizations/" + org + "/policy").with(alice).contentType(MediaType.APPLICATION_JSON).content(json))
            .andExpect(status().isOk());
    }

    /** Capacity is free again, but the rules have changed meanwhile. */
    private void assertRefused(String id, String reason) throws Exception {
        ORACLE.refuseLaunches = null;
        nextTry(id);
        String refused = resource(id);
        assertThat((String) JsonPath.read(refused, "$.state")).isEqualTo("FAILED");
        assertThat((String) JsonPath.read(refused, "$.failureReason")).startsWith("Not created: ").contains(reason);
        assertThat(ORACLE.launches).isEmpty();
        assertThat(audited("resource.create", "DENIED", id)).isEqualTo(1);
    }

    @Test
    void aPolicyThatForbidsTheMachineMeanwhileEndsTheWait() throws Exception {
        String id = createMachine();
        work();
        policy("{\"allowedTypes\":[\"network.vpc\"]}");
        assertRefused(id, "policy no longer allows this");
    }

    @Test
    void aPolicyThatAsksForAnApprovalMeanwhileEndsTheWait() throws Exception {
        String id = createMachine();
        work();
        policy("{\"approval\":{\"always\":true}}");
        assertRefused(id, "asks for an approval first");
    }

    @Test
    void aLowerQuotaEndsTheWait() throws Exception {
        String id = createMachine();
        work();
        jdbc.update("INSERT INTO organization_quota (organization_id, metric, limit_value) VALUES (?::uuid, 'compute.vm.count', 1)", org);
        nextTry(id);
        assertWaiting(resource(id)); // it still fits
        jdbc.update("UPDATE organization_quota SET limit_value = 0 WHERE organization_id = ?::uuid", org);
        assertRefused(id, "compute.vm.count (limit 0");
    }

    @Test
    void aRequesterWithoutTheRightMeanwhileEndsTheWait() throws Exception {
        RequestPostProcessor bob = person(unique("bob"));
        api.addMember(alice, org, bob, "MEMBER");
        String id = createMachine(bob);
        work();
        assertWaiting(resource(id));
        api.addMember(alice, org, bob, "VIEWER");
        assertRefused(id, "may no longer create resources");
    }

    /** It was launched while the rules allowed it, so it is shown as what it is: a running machine. */
    @Test
    void aMachineThatAlreadyExistsIsShownEvenIfTheRulesChanged() throws Exception {
        String id = createMachine();
        work();
        launchWithoutAnAnswer(id);
        policy("{\"allowedTypes\":[\"network.vpc\"]}");
        nextTry(id);
        assertThat((String) JsonPath.read(resource(id), "$.state")).isEqualTo("ACTIVE");
        assertThat(ORACLE.launches).hasSize(1);
        assertThat(audited("resource.create", "DENIED", id)).isZero();
    }

    @Test
    void waitingSurvivesARestartAndNeverCreatesTwoMachines() throws Exception {
        String id = createMachine();
        work();
        // The next try launches the machine, but its answer is lost and the server stops before recording anything.
        ORACLE.refuseLaunches = null;
        ORACLE.failAfterDoing("POST", "/instances");
        nextTry(id);
        assertThat(ORACLE.launches).hasSize(1);
        jdbc.update("UPDATE resource_operation SET state = 'RUNNING', lease_until = now() - interval '1 second' WHERE resource_id = ?::uuid AND state = 'PENDING'", id);
        // A new server on the same database, with its own background worker.
        try (var restarted = new SpringApplicationBuilder(CloudApplication.class, Oracle.class).web(WebApplicationType.SERVLET).run(
                "--server.port=0",
                "--spring.datasource.url=" + environment.getProperty("spring.datasource.url"),
                "--spring.datasource.username=" + environment.getProperty("spring.datasource.username"),
                "--spring.datasource.password=" + environment.getProperty("spring.datasource.password"),
                "--asaa.cloud.provisioning.local-simulator.enabled=false",
                "--asaa.cloud.storage.object-store.enabled=false",
                "--asaa.cloud.provisioning.operations.poll-interval=PT0.05S",
                "--asaa.cloud.provisioning.operations.backoff-base=PT0.05S")) {
            assertThat(restarted.isRunning()).isTrue();
            String done = api.await(alice, org, project, id, "ACTIVE");
            assertThat((String) JsonPath.read(done, "$.address")).isEqualTo("203.0.113.7");
        }
        assertThat(ORACLE.launches).hasSize(1);
        assertThat(ORACLE.live("instances")).hasSize(1);
    }
}
