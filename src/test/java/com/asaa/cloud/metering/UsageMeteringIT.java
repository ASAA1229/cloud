package com.asaa.cloud.metering;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.asaa.cloud.PostgresSupport;
import com.asaa.cloud.contract.ContractValidation;
import com.jayway.jsonpath.JsonPath;

/** Usage metering (BIL-01): the ledger follows the real provisioning lifecycle, and windows clip spans exactly. */
@SpringBootTest(properties = "asaa.cloud.provisioning.operations.poll-interval=PT0.1S")
@AutoConfigureMockMvc
@Import(ContractValidation.class)
class UsageMeteringIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    @Autowired
    MockMvc mvc;

    private final JdbcTemplate jdbc = PostgresSupport.owner();

    private static final String ISSUER = "https://idp.test/realms/asaa";

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static RequestPostProcessor user(String subject) {
        return jwt().jwt(j -> j.subject(subject).issuer(ISSUER).claim("email", subject + "@example.test"));
    }

    private String body(ResultActions result) throws Exception {
        return result.andReturn().getResponse().getContentAsString();
    }

    private String createOrg(RequestPostProcessor owner) throws Exception {
        return JsonPath.read(body(mvc.perform(post("/api/v1/organizations").with(owner).contentType(MediaType.APPLICATION_JSON)
            .content("{\"slug\":\"" + unique("org") + "\",\"name\":\"x\"}")).andExpect(status().isCreated())), "$.id");
    }

    private String createProject(RequestPostProcessor who, String orgId) throws Exception {
        return JsonPath.read(body(mvc.perform(post("/api/v1/organizations/" + orgId + "/projects").with(who)
            .contentType(MediaType.APPLICATION_JSON).content("{\"slug\":\"" + unique("prj") + "\",\"name\":\"x\"}"))
            .andExpect(status().isCreated())), "$.id");
    }

    private String awaitState(RequestPostProcessor who, String path, String state) throws Exception {
        String json = null;
        for (int i = 0; i < 150; i++) {
            json = body(mvc.perform(get(path).with(who)).andExpect(status().isOk()));
            if (state.equals(JsonPath.read(json, "$.state"))) {
                return json;
            }
            Thread.sleep(100);
        }
        throw new AssertionError(path + " never reached " + state + "; last: " + json);
    }

    private String usage(String orgId) {
        return "/api/v1/organizations/" + orgId + "/usage";
    }

    @Test
    void ledgerFollowsTheLifecycleAndLabelsSimulatedUsage() throws Exception {
        RequestPostProcessor alice = user(unique("alice"));
        String org = createOrg(alice);
        String project = createProject(alice, org);
        String resources = "/api/v1/organizations/" + org + "/projects/" + project + "/resources";
        String id = JsonPath.read(body(mvc.perform(post(resources).with(alice).header("Idempotency-Key", unique("key-usage"))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"type\":\"compute.vm\",\"name\":\"" + unique("vm") + "\",\"spec\":{\"image\":\"debian-13\",\"vcpus\":2}}"))
            .andExpect(status().isAccepted())), "$.id");
        awaitState(alice, resources + "/" + id, "ACTIVE");

        List<String> events = jdbc.queryForList("SELECT event FROM usage_event WHERE resource_id = ? ORDER BY id",
            String.class, UUID.fromString(id));
        assertEquals(List.of("START"), events);

        mvc.perform(get(usage(org)).with(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$.unit").value("resource-seconds"))
            .andExpect(jsonPath("$.lines.length()").value(1))
            .andExpect(jsonPath("$.lines[0].projectId").value(project))
            .andExpect(jsonPath("$.lines[0].resourceType").value("compute.vm"))
            .andExpect(jsonPath("$.lines[0].providerId").value("local-simulator"))
            .andExpect(jsonPath("$.lines[0].simulated").value(true))
            .andExpect(jsonPath("$.lines[0].billable").value(false))
            .andExpect(jsonPath("$.lines[0].resources").value(1))
            .andExpect(jsonPath("$.billableResourceSeconds").value(0));

        mvc.perform(delete(resources + "/" + id).with(alice)).andExpect(status().isAccepted());
        awaitState(alice, resources + "/" + id, "DELETED");
        Map<String, Object> span = jdbc.queryForMap("""
            SELECT s.occurred_at AS started, e.occurred_at AS stopped FROM usage_event s
            JOIN usage_event e ON e.resource_id = s.resource_id AND e.event = 'STOP'
            WHERE s.resource_id = ? AND s.event = 'START'""", UUID.fromString(id));
        Instant started = ((Timestamp) span.get("started")).toInstant();
        Instant stopped = ((Timestamp) span.get("stopped")).toInstant();
        assertTrue(!stopped.isBefore(started));

        // A window that ends before the resource started holds no usage; one that covers it holds the whole span.
        mvc.perform(get(usage(org)).with(alice).param("from", started.minusSeconds(3600).toString())
                .param("to", started.minusSeconds(1).toString()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.lines.length()").value(0));
        long expected = (stopped.toEpochMilli() - started.toEpochMilli()) / 1000;
        mvc.perform(get(usage(org)).with(alice).param("from", started.minusSeconds(60).toString())
                .param("to", stopped.plusSeconds(60).toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines[0].resourceSeconds").value((int) expected))
            .andExpect(jsonPath("$.simulatedResourceSeconds").value((int) expected));
    }

    @Test
    void windowsClipSpansAndOpenSpansRunToTheWindowEnd() throws Exception {
        String subject = unique("bob");
        RequestPostProcessor bob = user(subject);
        String org = createOrg(bob);
        String project = createProject(bob, org);
        UUID userId = jdbc.queryForObject("SELECT id FROM app_user WHERE subject = ?", UUID.class, subject);
        UUID closed = resource(org, project, userId, "storage.bucket");
        UUID open = resource(org, project, userId, "compute.vm");
        event(org, project, closed, "storage.bucket", "START", "2020-01-01T00:00:00Z");
        event(org, project, closed, "storage.bucket", "STOP", "2020-01-01T10:00:00Z");
        event(org, project, open, "compute.vm", "START", "2020-01-02T00:00:00Z");

        // 02:00-05:00 inside a 00:00-10:00 span: 3 hours.
        mvc.perform(get(usage(org)).with(bob).param("from", "2020-01-01T02:00:00Z").param("to", "2020-01-01T05:00:00Z"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines.length()").value(1))
            .andExpect(jsonPath("$.lines[0].resourceType").value("storage.bucket"))
            .andExpect(jsonPath("$.lines[0].resourceSeconds").value(10800))
            .andExpect(jsonPath("$.lines[0].resourceHours").value(3.0))
            .andExpect(jsonPath("$.lines[0].billable").value(true))
            .andExpect(jsonPath("$.billableResourceSeconds").value(10800));
        // Whole first day: the closed span (10 h); the open one has not started yet.
        mvc.perform(get(usage(org)).with(bob).param("from", "2020-01-01T00:00:00Z").param("to", "2020-01-02T00:00:00Z"))
            .andExpect(jsonPath("$.lines.length()").value(1))
            .andExpect(jsonPath("$.lines[0].resourceSeconds").value(36000));
        // Second day, first hour: only the open span, which runs to the window end.
        mvc.perform(get(usage(org)).with(bob).param("from", "2020-01-01T12:00:00Z").param("to", "2020-01-02T01:00:00Z"))
            .andExpect(jsonPath("$.lines.length()").value(1))
            .andExpect(jsonPath("$.lines[0].resourceType").value("compute.vm"))
            .andExpect(jsonPath("$.lines[0].resourceSeconds").value(3600));

        // A second STOP for the same resource is refused by the ledger, and rows cannot be edited.
        UsageLedger ledgerCheck = new UsageLedger(jdbc);
        ledgerCheck.stop(closed, Instant.parse("2020-01-03T00:00:00Z"));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM usage_event WHERE resource_id = ? AND event = 'STOP'",
            Integer.class, closed));
        assertThrows(DataAccessException.class, () -> jdbc.update(
            "UPDATE usage_event SET occurred_at = now() WHERE resource_id = ?", closed));
    }

    @Test
    void usageNeedsAdminAndAValidWindow() throws Exception {
        RequestPostProcessor owner = user(unique("owner"));
        String memberSubject = unique("member");
        RequestPostProcessor member = user(memberSubject);
        RequestPostProcessor outsider = user(unique("outsider"));
        String org = createOrg(owner);
        mvc.perform(get("/api/v1/me").with(member)).andExpect(status().isOk());
        UUID memberId = jdbc.queryForObject("SELECT id FROM app_user WHERE subject = ?", UUID.class, memberSubject);
        mvc.perform(put("/api/v1/organizations/" + org + "/members/" + memberId).with(owner)
            .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"MEMBER\"}")).andExpect(status().is2xxSuccessful());

        mvc.perform(get(usage(org))).andExpect(status().isUnauthorized());
        mvc.perform(get(usage(org)).with(member)).andExpect(status().isForbidden());
        mvc.perform(get(usage(org)).with(outsider)).andExpect(status().isNotFound());
        mvc.perform(get(usage(org)).with(owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.lines.length()").value(0));
        mvc.perform(get(usage(org)).with(owner).param("from", "2024-02-01T00:00:00Z").param("to", "2024-01-01T00:00:00Z"))
            .andExpect(status().isBadRequest());
        mvc.perform(get(usage(org)).with(owner).param("from", "2022-01-01T00:00:00Z").param("to", "2024-01-01T00:00:00Z"))
            .andExpect(status().isBadRequest());
        mvc.perform(get(usage(org)).with(owner).param("from", "not-a-time")).andExpect(status().isBadRequest());
        assertTrue(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE organization_id = ? AND action = 'usage.read' "
            + "AND outcome = 'DENIED'", Integer.class, UUID.fromString(org)) >= 2);
    }

    private UUID resource(String org, String project, UUID createdBy, String type) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO cloud_resource (id, organization_id, project_id, type, name, provider_id, simulated, state, spec,
                                        provider_resource_id, created_at, created_by, updated_at)
            VALUES (?, ?, ?, ?, ?, 'metering-test-provider', false, 'DELETED', '{}', 'x', now(), ?, now())""",
            id, UUID.fromString(org), UUID.fromString(project), type, unique("res"), createdBy);
        return id;
    }

    private void event(String org, String project, UUID resource, String type, String event, String at) {
        jdbc.update("""
            INSERT INTO usage_event (organization_id, project_id, resource_id, resource_type, provider_id, simulated, event, occurred_at)
            VALUES (?, ?, ?, ?, 'metering-test-provider', false, ?, ?)""",
            UUID.fromString(org), UUID.fromString(project), resource, type, event, Timestamp.from(Instant.parse(at)));
    }
}
