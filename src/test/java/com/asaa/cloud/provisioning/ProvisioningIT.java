package com.asaa.cloud.provisioning;

import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.asaa.cloud.PostgresSupport;
import com.jayway.jsonpath.JsonPath;

/** Provisioning API against a real PostgreSQL, through the local simulated provider. */
@SpringBootTest
@AutoConfigureMockMvc
class ProvisioningIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    @Autowired
    MockMvc mvc;

    private static final String ISSUER = "https://idp.test/realms/asaa";
    private static final String VM = "{\"type\":\"compute.vm\",\"name\":\"%s\",\"spec\":{\"image\":\"debian-13\",\"vcpus\":2}}";

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static RequestPostProcessor user(String subject) {
        return jwt().jwt(j -> j.subject(subject).issuer(ISSUER).claim("email", subject + "@example.test"));
    }

    private String idOf(ResultActions result) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.id");
    }

    private String createOrg(RequestPostProcessor owner) throws Exception {
        String slug = unique("org");
        return idOf(mvc.perform(post("/api/v1/organizations").with(owner).contentType(MediaType.APPLICATION_JSON)
            .content("{\"slug\":\"" + slug + "\",\"name\":\"x\"}")).andExpect(status().isCreated()));
    }

    private String createProject(RequestPostProcessor who, String orgId) throws Exception {
        String slug = unique("prj");
        return idOf(mvc.perform(post("/api/v1/organizations/" + orgId + "/projects").with(who)
            .contentType(MediaType.APPLICATION_JSON).content("{\"slug\":\"" + slug + "\",\"name\":\"x\"}"))
            .andExpect(status().isCreated()));
    }

    private String resources(String orgId, String projectId) {
        return "/api/v1/organizations/" + orgId + "/projects/" + projectId + "/resources";
    }

    private ResultActions create(RequestPostProcessor who, String orgId, String projectId, String key, String body) throws Exception {
        var request = post(resources(orgId, projectId)).with(who).contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) {
            request = request.header("Idempotency-Key", key);
        }
        return mvc.perform(request);
    }

    @Test
    void discoveryListsTheSimulatedProviderAndItsTypes() throws Exception {
        RequestPostProcessor alice = user(unique("alice"));
        mvc.perform(get("/api/v1/providers")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/providers").with(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].id").value("local-simulator"))
            .andExpect(jsonPath("$[0].simulated").value(true))
            .andExpect(jsonPath("$[0].supportedTypes", hasItem("compute.vm")));
        mvc.perform(get("/api/v1/resource-types").with(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$[*].type", hasItem("storage.bucket")))
            .andExpect(jsonPath("$[?(@.type == 'compute.vm')].fields[*].name", hasItem("image")));
    }

    @Test
    void lifecycleCreateReadListDeleteIsAudited() throws Exception {
        RequestPostProcessor alice = user(unique("alice"));
        String org = createOrg(alice);
        String project = createProject(alice, org);
        String name = unique("vm");

        String id = idOf(create(alice, org, project, unique("key"), VM.formatted(name))
            .andExpect(status().isCreated())
            .andExpect(header().exists("Location"))
            .andExpect(jsonPath("$.state").value("ACTIVE"))
            .andExpect(jsonPath("$.simulated").value(true))
            .andExpect(jsonPath("$.provider").value("local-simulator"))
            .andExpect(jsonPath("$.spec.vcpus").value(2))
            .andExpect(jsonPath("$.spec.memoryGb").value(2))
            .andExpect(jsonPath("$.providerResourceId").exists()));

        mvc.perform(get(resources(org, project) + "/" + id).with(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value(name));
        mvc.perform(get(resources(org, project)).with(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$[*].id", hasItem(id)));

        mvc.perform(delete(resources(org, project) + "/" + id).with(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$.state").value("DELETED"));
        // Deleting again is a no-op, not an error.
        mvc.perform(delete(resources(org, project) + "/" + id).with(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$.state").value("DELETED"));
        mvc.perform(get(resources(org, project)).with(alice)).andExpect(jsonPath("$[*].id", not(hasItem(id))));
        mvc.perform(get(resources(org, project) + "?includeDeleted=true").with(alice)).andExpect(jsonPath("$[*].id", hasItem(id)));

        // The name is free again once the old resource is deleted.
        create(alice, org, project, unique("key"), VM.formatted(name)).andExpect(status().isCreated());

        mvc.perform(get("/api/v1/organizations/" + org + "/audit-events?limit=200").with(alice))
            .andExpect(jsonPath("$[*].action", hasItem("resource.create")))
            .andExpect(jsonPath("$[*].action", hasItem("resource.delete")));
    }

    @Test
    void idempotencyKeyReplaysAndRefusesADifferentRequest() throws Exception {
        RequestPostProcessor alice = user(unique("alice"));
        String org = createOrg(alice);
        String project = createProject(alice, org);
        String key = unique("key");
        String name = unique("vm");

        String first = idOf(create(alice, org, project, key, VM.formatted(name)).andExpect(status().isCreated()));
        String replay = idOf(create(alice, org, project, key, VM.formatted(name))
            .andExpect(status().isOk())
            .andExpect(header().string("Idempotent-Replayed", "true")));
        assertEquals(first, replay);

        create(alice, org, project, key, VM.formatted(unique("vm"))).andExpect(status().isConflict())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        mvc.perform(get(resources(org, project)).with(alice)).andExpect(jsonPath("$.length()").value(1));

        create(alice, org, project, null, VM.formatted(unique("vm"))).andExpect(status().isBadRequest());
        create(alice, org, project, "short", VM.formatted(unique("vm"))).andExpect(status().isBadRequest())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        // Same name under a new key: the live name is taken.
        create(alice, org, project, unique("key"), VM.formatted(name)).andExpect(status().isConflict());
    }

    @Test
    void invalidTypesAndSettingsGetProblemResponses() throws Exception {
        RequestPostProcessor alice = user(unique("alice"));
        String org = createOrg(alice);
        String project = createProject(alice, org);
        create(alice, org, project, unique("key"), "{\"type\":\"compute.quantum\",\"name\":\"" + unique("q") + "\"}")
            .andExpect(status().isBadRequest())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        create(alice, org, project, unique("key"),
                "{\"type\":\"compute.vm\",\"name\":\"" + unique("vm") + "\",\"spec\":{\"image\":\"debian-13\",\"vcpus\":999}}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.detail").value("'vcpus' must be between 1 and 16"));
        create(alice, org, project, unique("key"), "{\"type\":\"compute.vm\",\"name\":\"Bad Name\",\"spec\":{\"image\":\"debian-13\"}}")
            .andExpect(status().isBadRequest());
    }

    @Test
    void rolesAndTenantIsolationApplyToResources() throws Exception {
        RequestPostProcessor alice = user(unique("alice"));
        RequestPostProcessor victor = user(unique("victor"));
        RequestPostProcessor mallory = user(unique("mallory"));
        String org = createOrg(alice);
        String project = createProject(alice, org);
        String id = idOf(create(alice, org, project, unique("key"), VM.formatted(unique("vm"))).andExpect(status().isCreated()));

        String victorId = JsonPath.read(mvc.perform(get("/api/v1/me").with(victor)).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(put("/api/v1/organizations/" + org + "/members/" + victorId).with(alice)
            .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"VIEWER\"}")).andExpect(status().isOk());

        // VIEWER reads, but cannot create or delete.
        mvc.perform(get(resources(org, project) + "/" + id).with(victor)).andExpect(status().isOk());
        create(victor, org, project, unique("key"), VM.formatted(unique("vm"))).andExpect(status().isForbidden());
        mvc.perform(delete(resources(org, project) + "/" + id).with(victor)).andExpect(status().isForbidden());

        // Outsiders get 404 everywhere.
        mvc.perform(get(resources(org, project)).with(mallory)).andExpect(status().isNotFound());
        mvc.perform(get(resources(org, project) + "/" + id).with(mallory)).andExpect(status().isNotFound());
        create(mallory, org, project, unique("key"), VM.formatted(unique("vm"))).andExpect(status().isNotFound());
        mvc.perform(delete(resources(org, project) + "/" + id).with(mallory)).andExpect(status().isNotFound());

        // A resource id never resolves through another organization's project.
        String malloryOrg = createOrg(mallory);
        String malloryProject = createProject(mallory, malloryOrg);
        mvc.perform(get(resources(malloryOrg, malloryProject) + "/" + id).with(mallory)).andExpect(status().isNotFound());
        mvc.perform(delete(resources(malloryOrg, malloryProject) + "/" + id).with(mallory)).andExpect(status().isNotFound());
        mvc.perform(get(resources(org, project) + "/" + id).with(alice)).andExpect(jsonPath("$.state").value("ACTIVE"));

        mvc.perform(get("/api/v1/organizations/" + org + "/audit-events?limit=200").with(alice))
            .andExpect(jsonPath("$[?(@.outcome == 'DENIED' && @.actorUserId == '" + victorId + "')].action",
                hasItem("resource.create")));
    }
}
