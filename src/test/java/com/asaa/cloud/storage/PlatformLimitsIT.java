package com.asaa.cloud.storage;

import static com.asaa.cloud.ApiTestSupport.body;
import static com.asaa.cloud.ApiTestSupport.person;
import static com.asaa.cloud.ApiTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.asaa.cloud.ApiTestSupport;
import com.asaa.cloud.PostgresSupport;
import com.asaa.cloud.contract.ContractValidation;
import com.jayway.jsonpath.JsonPath;

/**
 * STO-06: limits on organizations per person and on stored bytes over all organizations. Uses its own database, because
 * the total counts everyone's objects. More threads than database connections (10), so a lock held while waiting for a
 * second connection would show as a timeout.
 */
@SpringBootTest(properties = {
    "asaa.cloud.provisioning.operations.poll-interval=PT0.1S",
    "asaa.cloud.quotas.organizations-per-person=3",
    "asaa.cloud.storage.max-object-bytes=1000",
    "asaa.cloud.storage.max-bytes-per-organization=4000",
    "asaa.cloud.storage.max-total-bytes=5000",
    "spring.datasource.hikari.connection-timeout=10000",
    "asaa.cloud.rate-limit.enabled=false"})
@AutoConfigureMockMvc
@Import(ContractValidation.class)
class PlatformLimitsIT {

    private static final int THREADS = 24;
    private static final PostgresSupport.Database DATABASE = PostgresSupport.createDatabase();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        DATABASE.register(registry);
    }

    @Autowired
    MockMvc mvc;
    private final JdbcTemplate jdbc = DATABASE.owner();

    ApiTestSupport api;

    @BeforeEach
    void setUp() {
        api = new ApiTestSupport(mvc);
        jdbc.update("DELETE FROM storage_object");
    }

    private ResultActions createOrg(RequestPostProcessor who) throws Exception {
        return mvc.perform(post("/api/v1/organizations").with(who).contentType(MediaType.APPLICATION_JSON)
            .content("{\"slug\":\"" + unique("org") + "\",\"name\":\"x\"}"));
    }

    private String newBucket(RequestPostProcessor owner) throws Exception {
        String org = api.createOrg(owner);
        String project = api.createProject(owner, org);
        String id = api.createActive(owner, org, project, "{\"type\":\"storage.bucket\",\"name\":\"" + unique("b") + "\",\"spec\":{}}");
        return "/api/v1/organizations/" + org + "/projects/" + project + "/buckets/" + id;
    }

    private ResultActions upload(RequestPostProcessor who, String bucket, String key, int bytes) throws Exception {
        return mvc.perform(put(bucket + "/objects").param("key", key).with(who).contentType("application/octet-stream")
            .content(new byte[bytes]));
    }

    private static List<Integer> atOnce(List<Callable<Integer>> calls) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Integer> statuses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(calls.size())) {
            List<Future<Integer>> futures = calls.stream().map(c -> pool.submit(() -> {
                start.await();
                return c.call();
            })).toList();
            start.countDown();
            for (Future<Integer> future : futures) {
                statuses.add(future.get());
            }
        }
        return statuses;
    }

    private long total() {
        return jdbc.queryForObject("SELECT coalesce(sum(size_bytes), 0) FROM storage_object", Long.class);
    }

    @Test
    void onePersonCannotCreateMoreOrganizationsThanAllowed() throws Exception {
        String subject = unique("alice");
        RequestPostProcessor alice = person(subject);
        List<Callable<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            calls.add(() -> createOrg(alice).andReturn().getResponse().getStatus());
        }
        List<Integer> statuses = atOnce(calls);
        assertThat(statuses).containsOnly(201, 422);
        assertThat(statuses.stream().filter(s -> s == 201)).hasSize(3);

        createOrg(alice).andExpect(status().is(422)).andExpect(jsonPath("$.title").value("Quota exceeded"))
            .andExpect(jsonPath("$.detail").value(containsString("one person may create 3 and you have created 3")));
        UUID id = jdbc.queryForObject("SELECT id FROM app_user WHERE subject = ?", UUID.class, subject);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE actor_user_id = ? AND action = 'organization.create' "
            + "AND outcome = 'DENIED'", Integer.class, id)).isEqualTo(THREADS - 3 + 1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE actor_user_id = ? AND action = 'organization.create' "
            + "AND outcome = 'SUCCESS'", Integer.class, id)).isEqualTo(3);

        // The limit is personal, and being a member elsewhere does not count.
        RequestPostProcessor bob = person(unique("bob"));
        String bobs = ApiTestSupport.idOf(createOrg(bob).andExpect(status().isCreated()));
        api.addMember(bob, bobs, alice, "OWNER");
        mvc.perform(get("/api/v1/organizations").with(alice)).andExpect(jsonPath("$.length()").value(4));
    }

    @Test
    void aPersonOverTheLimitKeepsEverythingTheyHave() throws Exception {
        String subject = unique("carol");
        RequestPostProcessor carol = person(subject);
        String first = api.createOrg(carol);
        UUID id = jdbc.queryForObject("SELECT id FROM app_user WHERE subject = ?", UUID.class, subject);
        for (int i = 0; i < 5; i++) { // from before the limit existed
            UUID org = UUID.randomUUID();
            jdbc.update("INSERT INTO organization (id, slug, name, created_at, created_by) VALUES (?, ?, 'x', now(), ?)", org, unique("old"), id);
            jdbc.update("INSERT INTO organization_membership (organization_id, user_id, role, created_at) VALUES (?, ?, 'OWNER', now())", org, id);
        }
        createOrg(carol).andExpect(status().is(422));
        mvc.perform(get("/api/v1/organizations").with(carol)).andExpect(jsonPath("$.length()").value(6));
        api.createProject(carol, first);
        mvc.perform(put("/api/v1/organizations/" + first).with(carol).contentType(MediaType.APPLICATION_JSON)
            .content("{\"slug\":\"" + unique("new") + "\",\"name\":\"renamed\"}")).andExpect(status().isOk());
    }

    @Test
    void uploadsOfManyOrganizationsTogetherCannotPassTheTotalLimit() throws Exception {
        List<RequestPostProcessor> owners = new ArrayList<>();
        List<String> buckets = new ArrayList<>();
        // One organization per caller: uploads to the same one already wait for each other.
        for (int i = 0; i < THREADS; i++) {
            owners.add(person(unique("owner")));
            buckets.add(newBucket(owners.get(i)));
        }
        for (int round = 0; round < 5; round++) {
            jdbc.update("DELETE FROM storage_object");
            List<Callable<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                int n = i;
                calls.add(() -> upload(owners.get(n), buckets.get(n), "f", 700).andReturn().getResponse().getStatus());
            }
            List<Integer> statuses = atOnce(calls);
            assertThat(statuses).containsOnly(201, 422);
            assertThat(statuses.stream().filter(s -> s == 201)).hasSize(7); // 7 x 700 = 4900 of 5000
            assertThat(total()).isEqualTo(4900);
        }
    }

    @Test
    void atTheTotalLimitReadingReplacingAndDeletingStillWork() throws Exception {
        RequestPostProcessor alice = person(unique("alice"));
        RequestPostProcessor bob = person(unique("bob"));
        String a = newBucket(alice);
        String b = newBucket(bob);
        for (int i = 0; i < 4; i++) {
            upload(alice, a, "f" + i, 1000).andExpect(status().isCreated());
        }
        String object = JsonPath.read(body(upload(bob, b, "g", 1000).andExpect(status().isCreated())), "$.id");
        // Bob is far below his organization's limit; the message names the platform and no other tenant's figures.
        upload(bob, b, "h", 1).andExpect(status().is(422))
            .andExpect(jsonPath("$.detail").value(containsString("Platform storage limit exceeded")));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE detail = 'platform storage limit' "
            + "AND outcome = 'DENIED' AND organization_id = ?::uuid", Integer.class, b.split("/")[4])).isEqualTo(1);

        // More than either limit is stored, as after an operator lowers it.
        jdbc.update("UPDATE storage_object SET size_bytes = 9000 WHERE id = ?::uuid", object);
        mvc.perform(get(b + "/objects/" + object + "/content").with(bob)).andExpect(status().isOk());
        upload(bob, b, "new", 1).andExpect(status().is(422));
        upload(bob, b, "g", 900).andExpect(status().isOk());
        mvc.perform(delete(b + "/objects/" + object).with(bob)).andExpect(status().isNoContent());
        upload(bob, b, "h", 1000).andExpect(status().isCreated());
        assertThat(total()).isEqualTo(5000);
    }
}
