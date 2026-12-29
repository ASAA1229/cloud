package com.asaa.cloud.tenancy;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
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
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.asaa.cloud.PostgresSupport;
import com.jayway.jsonpath.JsonPath;
import org.springframework.context.annotation.Import;
import com.asaa.cloud.contract.ContractValidation;

/**
 * Tenant isolation and role checks against a real PostgreSQL. Users are simulated with signed-in JWT principals;
 * each test uses fresh, unique users and slugs so the suite can share one database.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(ContractValidation.class)
class TenancyIsolationIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    @Autowired
    MockMvc mvc;

    private static final String ISSUER = "https://idp.test/realms/asaa";

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static RequestPostProcessor user(String subject) {
        return jwt().jwt(j -> j.subject(subject).issuer(ISSUER).claim("email", subject + "@example.test"));
    }

    private String body(String slug, String name) {
        return "{\"slug\":\"" + slug + "\",\"name\":\"" + name + "\"}";
    }

    private String userId(RequestPostProcessor who) throws Exception {
        String json = mvc.perform(get("/api/v1/me").with(who)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        return JsonPath.read(json, "$.id");
    }

    private String createOrg(RequestPostProcessor owner) throws Exception {
        String slug = unique("org");
        String json = mvc.perform(post("/api/v1/organizations").with(owner)
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, "Org " + slug)))
            .andExpect(status().isCreated())
            .andExpect(header().exists("Location"))
            .andExpect(jsonPath("$.role").value("OWNER"))
            .andReturn().getResponse().getContentAsString();
        return JsonPath.read(json, "$.id");
    }

    private String createProject(RequestPostProcessor who, String orgId) throws Exception {
        String slug = unique("prj");
        String json = mvc.perform(post("/api/v1/organizations/" + orgId + "/projects").with(who)
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, "Project " + slug)))
            .andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        return JsonPath.read(json, "$.id");
    }

    private void setRole(RequestPostProcessor admin, String orgId, String userId, String role, int expectedStatus) throws Exception {
        mvc.perform(put("/api/v1/organizations/" + orgId + "/members/" + userId).with(admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"" + role + "\"}"))
            .andExpect(status().is(expectedStatus));
    }

    @Test
    void requestsWithoutTokenAreRejected() throws Exception {
        mvc.perform(get("/api/v1/organizations")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/organizations").contentType(MediaType.APPLICATION_JSON).content(body(unique("org"), "x")))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void creatorBecomesOwnerAndSeesOrganization() throws Exception {
        RequestPostProcessor alice = user(unique("alice"));
        String orgId = createOrg(alice);
        mvc.perform(get("/api/v1/me").with(alice))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.organizations[0].id").value(orgId))
            .andExpect(jsonPath("$.organizations[0].role").value("OWNER"));
        mvc.perform(get("/api/v1/organizations/" + orgId + "/audit-events").with(alice))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[*].action", hasItem("organization.create")));
    }

    @Test
    void outsiderCannotSeeOrTouchAnotherTenantAndAttemptsAreAudited() throws Exception {
        RequestPostProcessor alice = user(unique("alice"));
        RequestPostProcessor mallory = user(unique("mallory"));
        String orgId = createOrg(alice);
        String projectId = createProject(alice, orgId);
        String malloryId = userId(mallory);

        // 404, not 403: an outsider must not learn that the organization exists.
        mvc.perform(get("/api/v1/organizations/" + orgId).with(mallory)).andExpect(status().isNotFound())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        mvc.perform(get("/api/v1/organizations/" + orgId + "/projects").with(mallory)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/organizations/" + orgId + "/projects/" + projectId).with(mallory)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/organizations/" + orgId + "/members").with(mallory)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/organizations/" + orgId + "/audit-events").with(mallory)).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/organizations/" + orgId + "/projects").with(mallory)
                .contentType(MediaType.APPLICATION_JSON).content(body(unique("prj"), "x")))
            .andExpect(status().isNotFound());
        setRole(mallory, orgId, malloryId, "OWNER", 404);

        mvc.perform(get("/api/v1/organizations").with(mallory))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[*].id", not(hasItem(orgId))));

        mvc.perform(get("/api/v1/organizations/" + orgId + "/audit-events?limit=200").with(alice))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.outcome == 'DENIED' && @.actorUserId == '" + malloryId + "')].action",
                hasItem("project.create")));
    }

    @Test
    void projectIdFromAnotherOrganizationNeverResolves() throws Exception {
        RequestPostProcessor alice = user(unique("alice"));
        RequestPostProcessor carol = user(unique("carol"));
        String aliceOrg = createOrg(alice);
        String aliceProject = createProject(alice, aliceOrg);
        String carolOrg = createOrg(carol);

        // Carol owns her own organization, but asking for Alice's project through it must not find it.
        mvc.perform(get("/api/v1/organizations/" + carolOrg + "/projects/" + aliceProject).with(carol))
            .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/organizations/" + carolOrg + "/projects").with(carol))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[*].id", not(hasItem(aliceProject))));
    }

    @Test
    void rolesLimitWhatMembersCanDo() throws Exception {
        RequestPostProcessor alice = user(unique("alice"));
        RequestPostProcessor victor = user(unique("victor"));
        RequestPostProcessor adam = user(unique("adam"));
        String orgId = createOrg(alice);
        String aliceId = userId(alice);
        String victorId = userId(victor);
        String adamId = userId(adam);

        setRole(alice, orgId, victorId, "VIEWER", 200);
        mvc.perform(get("/api/v1/organizations/" + orgId).with(victor))
            .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("VIEWER"));
        mvc.perform(get("/api/v1/organizations/" + orgId + "/projects").with(victor)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/organizations/" + orgId + "/projects").with(victor)
                .contentType(MediaType.APPLICATION_JSON).content(body(unique("prj"), "x")))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/organizations/" + orgId + "/audit-events").with(victor)).andExpect(status().isForbidden());
        setRole(victor, orgId, victorId, "ADMIN", 403);

        setRole(alice, orgId, victorId, "MEMBER", 200);
        createProject(victor, orgId);

        // ADMIN can manage non-owner roles but cannot touch OWNER.
        setRole(alice, orgId, adamId, "ADMIN", 200);
        setRole(adam, orgId, victorId, "VIEWER", 200);
        setRole(adam, orgId, victorId, "OWNER", 403);
        setRole(adam, orgId, aliceId, "MEMBER", 403);

        // The last OWNER cannot be demoted.
        setRole(alice, orgId, aliceId, "ADMIN", 409);
    }

    private void remove(RequestPostProcessor who, String orgId, String userId, int expectedStatus) throws Exception {
        mvc.perform(delete("/api/v1/organizations/" + orgId + "/members/" + userId).with(who))
            .andExpect(status().is(expectedStatus));
    }

    @Test
    void removedMemberLosesAccessAndOwnersAreProtected() throws Exception {
        RequestPostProcessor alice = user(unique("alice"));
        RequestPostProcessor adam = user(unique("adam"));
        RequestPostProcessor victor = user(unique("victor"));
        String orgId = createOrg(alice);
        String aliceId = userId(alice);
        String adamId = userId(adam);
        String victorId = userId(victor);
        setRole(alice, orgId, adamId, "ADMIN", 200);
        setRole(alice, orgId, victorId, "MEMBER", 200);

        remove(user(unique("mallory")), orgId, victorId, 404);
        remove(victor, orgId, adamId, 403);
        remove(adam, orgId, aliceId, 403);
        remove(alice, orgId, aliceId, 409);

        remove(adam, orgId, victorId, 204);
        mvc.perform(get("/api/v1/organizations/" + orgId).with(victor)).andExpect(status().isNotFound());
        remove(adam, orgId, victorId, 404);
        mvc.perform(get("/api/v1/organizations/" + orgId + "/audit-events").with(alice))
            .andExpect(jsonPath("$[?(@.outcome == 'SUCCESS')].action", hasItem("membership.remove")))
            .andExpect(jsonPath("$[?(@.outcome == 'DENIED')].action", hasItem("membership.remove")));
    }

    @Test
    void validationErrorsNameTheField() throws Exception {
        mvc.perform(post("/api/v1/organizations").with(user(unique("alice")))
                .contentType(MediaType.APPLICATION_JSON).content(body("Bad Slug!", "")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.detail").value("name: must not be blank; slug: 3-40 characters: lowercase letters, "
                + "digits and hyphens; no leading or trailing hyphen"));
    }

    @Test
    void outOfRangeQueryParameterIsABadRequestNotAServerError() throws Exception {
        RequestPostProcessor alice = user(unique("alice"));
        String orgId = createOrg(alice);
        for (String limit : new String[] {"0", "201"}) {
            mvc.perform(get("/api/v1/organizations/" + orgId + "/audit-events?limit=" + limit).with(alice))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        }
    }

    @Test
    void invalidAndDuplicateInputGetsProblemResponses() throws Exception {
        RequestPostProcessor alice = user(unique("alice"));
        mvc.perform(post("/api/v1/organizations").with(alice)
                .contentType(MediaType.APPLICATION_JSON).content(body("Bad Slug!", "x")))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        String slug = unique("dup");
        mvc.perform(post("/api/v1/organizations").with(alice)
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, "First")))
            .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/organizations").with(user(unique("bob")))
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, "Second")))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.title").value("Conflict"));

        mvc.perform(get("/api/v1/organizations/not-a-uuid").with(alice)).andExpect(status().isBadRequest());
    }
}
