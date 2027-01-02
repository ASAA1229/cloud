package com.asaa.cloud.provisioning;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.asaa.cloud.PostgresSupport;
import com.jayway.jsonpath.JsonPath;
import org.springframework.context.annotation.Import;
import com.asaa.cloud.contract.ContractValidation;

/** Provisioning policies and approval requests against a real PostgreSQL (RES-06). */
@SpringBootTest(properties = "asaa.cloud.provisioning.operations.poll-interval=PT0.1S")
@AutoConfigureMockMvc
@Import(ContractValidation.class)
class PolicyApprovalIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    @Autowired
    MockMvc mvc;
    private final JdbcTemplate jdbc = PostgresSupport.owner();
    @Autowired
    ApprovalService approvalService;

    private static final String ISSUER = "https://idp.test/realms/asaa";

    // Fresh tenant per test: alice OWNER, carol ADMIN, bob and dave MEMBER, victor VIEWER, mallory outsider.
    private final RequestPostProcessor alice = user(unique("alice"));
    private final RequestPostProcessor carol = user(unique("carol"));
    private final RequestPostProcessor bob = user(unique("bob"));
    private final RequestPostProcessor dave = user(unique("dave"));
    private final RequestPostProcessor victor = user(unique("victor"));
    private final RequestPostProcessor mallory = user(unique("mallory"));
    private String org;
    private String project;

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static RequestPostProcessor user(String subject) {
        return jwt().jwt(j -> j.subject(subject).issuer(ISSUER).claim("email", subject + "@example.test"));
    }

    private String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    private String idOf(RequestPostProcessor who) throws Exception {
        return JsonPath.read(body(mvc.perform(get("/api/v1/me").with(who))), "$.id");
    }

    private void tenant() throws Exception {
        org = JsonPath.read(body(mvc.perform(post("/api/v1/organizations").with(alice).contentType(MediaType.APPLICATION_JSON)
            .content("{\"slug\":\"" + unique("org") + "\",\"name\":\"x\"}"))), "$.id");
        project = JsonPath.read(body(mvc.perform(post("/api/v1/organizations/" + org + "/projects").with(alice)
            .contentType(MediaType.APPLICATION_JSON).content("{\"slug\":\"" + unique("prj") + "\",\"name\":\"x\"}"))), "$.id");
        role(carol, "ADMIN");
        role(bob, "MEMBER");
        role(dave, "MEMBER");
        role(victor, "VIEWER");
    }

    private void role(RequestPostProcessor who, String role) throws Exception {
        mvc.perform(put("/api/v1/organizations/" + org + "/members/" + idOf(who)).with(alice)
            .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"" + role + "\"}")).andExpect(status().isOk());
    }

    private String orgPath() {
        return "/api/v1/organizations/" + org;
    }

    private String resources() {
        return orgPath() + "/projects/" + project + "/resources";
    }

    private ResultActions policy(RequestPostProcessor who, String json) throws Exception {
        return mvc.perform(put(orgPath() + "/policy").with(who).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions createVm(RequestPostProcessor who, String image, int vcpus) throws Exception {
        return mvc.perform(post(resources()).with(who).header("Idempotency-Key", unique("key")).contentType(MediaType.APPLICATION_JSON)
            .content("{\"type\":\"compute.vm\",\"name\":\"" + unique("vm") + "\",\"spec\":{\"image\":\"" + image + "\",\"vcpus\":" + vcpus + "}}"));
    }

    /** Creates a VM that needs approval; returns {resourceId, approvalId}. */
    private String[] requestBigVm(RequestPostProcessor who) throws Exception {
        String json = body(createVm(who, "debian-13", 4).andExpect(status().isAccepted())
            .andExpect(header().string("Location", containsString("/approvals/")))
            .andExpect(jsonPath("$.state").value("AWAITING_APPROVAL"))
            .andExpect(jsonPath("$.activeOperation").doesNotExist())
            .andExpect(jsonPath("$.pendingApproval.reasons").isNotEmpty()));
        return new String[] {JsonPath.read(json, "$.id"), JsonPath.read(json, "$.pendingApproval.id")};
    }

    private ResultActions decide(RequestPostProcessor who, String approvalId, String action, String json) throws Exception {
        var request = post(orgPath() + "/approvals/" + approvalId + "/" + action).with(who);
        if (json != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return mvc.perform(request);
    }

    private String awaitState(String resourceId, String state) throws Exception {
        String json = null;
        for (int i = 0; i < 100; i++) {
            json = body(mvc.perform(get(resources() + "/" + resourceId).with(alice)));
            if (state.equals(JsonPath.read(json, "$.state"))) {
                return json;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Resource never reached " + state + "; last: " + json);
    }

    @Test
    void policyIsReadableByMembersAndValidatedWhenAnAdminChangesIt() throws Exception {
        tenant();
        mvc.perform(get(orgPath() + "/policy").with(victor)).andExpect(status().isOk())
            .andExpect(jsonPath("$.isDefault").value(true));
        policy(bob, "{\"maxVcpusPerVm\":4}").andExpect(status().isForbidden());
        policy(carol, "{\"maxVcpus\":4}").andExpect(status().isBadRequest())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.detail").value("Invalid policy: unknown setting 'maxVcpus'"));
        policy(carol, "{\"approval\":{\"vcpusAbove\":\"many\"}}").andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.detail").value("Invalid policy: 'approval.vcpusAbove' has an invalid value"));
        policy(carol, "{\"allowedTypes\":[\"compute.quantum\"]}").andExpect(status().isBadRequest());
        policy(carol, "{\"maxVcpusPerVm\":99}").andExpect(status().isBadRequest());
        policy(carol, "{\"maxVcpusPerVm\":4,\"approval\":{\"always\":false,\"vcpusAbove\":2}}").andExpect(status().isOk())
            .andExpect(jsonPath("$.policy.maxVcpusPerVm").value(4))
            .andExpect(jsonPath("$.isDefault").value(false));
        mvc.perform(get(orgPath() + "/policy").with(bob)).andExpect(jsonPath("$.policy.approval.vcpusAbove").value(2));
        // explicit nulls (as generated SDK clients send them) mean "not set", not an error
        policy(carol, "{\"maxVcpusPerVm\":4,\"allowedTypes\":null,\"approval\":{\"always\":null,\"vcpusAbove\":2}}")
            .andExpect(status().isOk()).andExpect(jsonPath("$.policy.approval.always").value(false));
        mvc.perform(get(orgPath() + "/policy").with(mallory)).andExpect(status().isNotFound());
        mvc.perform(get(orgPath() + "/audit-events?limit=200").with(alice))
            .andExpect(jsonPath("$[*].action", hasItem("policy.update")));
    }

    @Test
    void hardPolicyRulesDenyCreatesAndTheDenialIsAudited() throws Exception {
        tenant();
        policy(carol, "{\"allowedTypes\":[\"compute.vm\"],\"allowedImages\":[\"debian-13\"],\"maxVcpusPerVm\":4}").andExpect(status().isOk());
        mvc.perform(post(resources()).with(bob).header("Idempotency-Key", unique("key")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"storage.bucket\",\"name\":\"" + unique("b") + "\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.title").value("Denied by policy"))
            .andExpect(jsonPath("$.detail").value(containsString("resource type 'storage.bucket' is not allowed")));
        createVm(bob, "ubuntu-24.04", 2).andExpect(status().isForbidden())
            .andExpect(jsonPath("$.detail").value(containsString("image 'ubuntu-24.04' is not allowed")));
        createVm(bob, "debian-13", 8).andExpect(status().isForbidden())
            .andExpect(jsonPath("$.detail").value(containsString("8 vCPUs is above the maximum of 4")));
        createVm(bob, "debian-13", 4).andExpect(status().isAccepted()).andExpect(jsonPath("$.state").value("REQUESTED"));
        mvc.perform(get(orgPath() + "/audit-events?limit=200").with(alice))
            .andExpect(jsonPath("$[?(@.outcome == 'DENIED')].detail", hasItem(containsString("provisioning policy does not allow"))));
    }

    @Test
    void anotherAdminApprovesAndTheResourceIsThenProvisioned() throws Exception {
        tenant();
        policy(carol, "{\"approval\":{\"always\":false,\"vcpusAbove\":2}}").andExpect(status().isOk());
        // Below the threshold: no approval needed.
        createVm(bob, "debian-13", 2).andExpect(status().isAccepted()).andExpect(jsonPath("$.state").value("REQUESTED"));

        String[] req = requestBigVm(bob);
        mvc.perform(get(orgPath() + "/approvals/" + req[1]).with(bob))
            .andExpect(jsonPath("$.reasons[0]").value("4 vCPUs is above the approval threshold of 2"));
        // Waiting requests already count against quota.
        mvc.perform(get(orgPath() + "/quotas").with(bob))
            .andExpect(jsonPath("$[?(@.metric == 'compute.vcpus')].used", hasItem(6)));
        mvc.perform(get(orgPath() + "/approvals?state=PENDING").with(victor)).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].id").value(req[1]))
            .andExpect(jsonPath("$[0].resourceName").exists())
            .andExpect(jsonPath("$[0].spec.vcpus").value(4));

        decide(bob, req[1], "approve", null).andExpect(status().isForbidden());   // MEMBER may not approve
        String[] own = requestBigVm(alice);
        decide(alice, own[1], "approve", null).andExpect(status().isForbidden())  // nobody approves their own
            .andExpect(jsonPath("$.detail").value(containsString("own request")));

        decide(carol, req[1], "approve", "{\"comment\":\"ok for the launch\"}").andExpect(status().isOk())
            .andExpect(jsonPath("$.state").value("APPROVED"))
            .andExpect(jsonPath("$.decisionComment").value("ok for the launch"));
        awaitState(req[0], "ACTIVE");
        decide(carol, req[1], "approve", null).andExpect(status().isConflict());

        mvc.perform(get(orgPath() + "/audit-events?limit=200").with(alice))
            .andExpect(jsonPath("$[*].action", hasItem("approval.request")))
            .andExpect(jsonPath("$[*].action", hasItem("approval.approve")))
            .andExpect(jsonPath("$[?(@.outcome == 'DENIED')].action", hasItem("approval.approve")));
    }

    @Test
    void rejectWithdrawAndDeleteEndAWaitingRequest() throws Exception {
        tenant();
        policy(carol, "{\"approval\":{\"always\":true}}").andExpect(status().isOk());
        String[] rejected = requestBigVm(bob);
        String[] withdrawn = requestBigVm(bob);
        String[] deleted = requestBigVm(bob);

        decide(carol, rejected[1], "reject", "{}").andExpect(status().isBadRequest());   // a reason is required
        decide(carol, rejected[1], "reject", "{\"comment\":\"too big\"}").andExpect(status().isOk())
            .andExpect(jsonPath("$.state").value("REJECTED"));
        String failed = awaitState(rejected[0], "FAILED");
        assertEquals("Rejected: too big", JsonPath.read(failed, "$.failureReason"));

        decide(victor, withdrawn[1], "withdraw", null).andExpect(status().isForbidden()); // VIEWER
        decide(dave, withdrawn[1], "withdraw", null).andExpect(status().isForbidden())    // another MEMBER
            .andExpect(jsonPath("$.detail").value(containsString("requester")));
        decide(bob, withdrawn[1], "withdraw", null).andExpect(status().isOk()).andExpect(jsonPath("$.state").value("WITHDRAWN"));
        awaitState(withdrawn[0], "FAILED");

        // Deleting a waiting resource withdraws its request and deletes at once (nothing exists at the provider).
        mvc.perform(delete(resources() + "/" + deleted[0]).with(bob)).andExpect(status().isOk())
            .andExpect(jsonPath("$.state").value("DELETED"));
        mvc.perform(get(orgPath() + "/approvals/" + deleted[1]).with(bob)).andExpect(jsonPath("$.state").value("WITHDRAWN"));
        mvc.perform(get(orgPath() + "/approvals?state=PENDING").with(bob)).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void approvalRechecksTheCurrentPolicy() throws Exception {
        tenant();
        policy(carol, "{\"approval\":{\"always\":false,\"vcpusAbove\":2}}").andExpect(status().isOk());
        String[] req = requestBigVm(bob);
        policy(carol, "{\"maxVcpusPerVm\":2,\"approval\":{\"always\":false,\"vcpusAbove\":2}}").andExpect(status().isOk());
        decide(carol, req[1], "approve", null).andExpect(status().isConflict())
            .andExpect(jsonPath("$.detail").value(containsString("no longer allows")));
        decide(carol, req[1], "reject", "{\"comment\":\"policy changed\"}").andExpect(status().isOk());
    }

    @Test
    void undecidedRequestsExpire() throws Exception {
        tenant();
        policy(carol, "{\"approval\":{\"always\":true},\"approvalTtlHours\":1}").andExpect(status().isOk());
        String[] req = requestBigVm(bob);
        jdbc.update("UPDATE approval_request SET expires_at = now() - interval '1 minute' WHERE id = ?::uuid", req[1]);
        decide(carol, req[1], "approve", null).andExpect(status().isConflict())
            .andExpect(jsonPath("$.detail").value(containsString("expired")));
        approvalService.expireOverdue();
        mvc.perform(get(orgPath() + "/approvals/" + req[1]).with(bob)).andExpect(jsonPath("$.state").value("EXPIRED"));
        String failed = awaitState(req[0], "FAILED");
        assertEquals("Approval request expired", JsonPath.read(failed, "$.failureReason"));
    }

    @Test
    void theDatabaseRefusesSelfApprovalAndOutsidersSeeNothing() throws Exception {
        tenant();
        policy(carol, "{\"approval\":{\"always\":true}}").andExpect(status().isOk());
        String[] req = requestBigVm(bob);
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
            "UPDATE approval_request SET state = 'APPROVED', decided_by = requested_by WHERE id = ?::uuid", req[1]));
        mvc.perform(get(orgPath() + "/approvals").with(mallory)).andExpect(status().isNotFound());
        mvc.perform(get(orgPath() + "/approvals/" + req[1]).with(mallory)).andExpect(status().isNotFound());
        decide(mallory, req[1], "approve", null).andExpect(status().isNotFound());
    }
}
