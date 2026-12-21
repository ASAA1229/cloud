package com.asaa.cloud;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.jayway.jsonpath.JsonPath;

/** Small helpers shared by the platform-services integration tests: people, organizations, projects, resources. */
public final class ApiTestSupport {

    public static final String ISSUER = "https://idp.test/realms/asaa";

    private final MockMvc mvc;

    public ApiTestSupport(MockMvc mvc) {
        this.mvc = mvc;
    }

    public static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    public static RequestPostProcessor person(String subject) {
        return jwt().jwt(j -> j.subject(subject).issuer(ISSUER).claim("email", subject + "@example.test"));
    }

    public static String body(ResultActions result) throws Exception {
        return result.andReturn().getResponse().getContentAsString();
    }

    public static String idOf(ResultActions result) throws Exception {
        return JsonPath.read(body(result), "$.id");
    }

    public String createOrg(RequestPostProcessor owner) throws Exception {
        return idOf(mvc.perform(post("/api/v1/organizations").with(owner).contentType(MediaType.APPLICATION_JSON)
            .content("{\"slug\":\"" + unique("org") + "\",\"name\":\"x\"}")).andExpect(status().isCreated()));
    }

    public String createProject(RequestPostProcessor who, String orgId) throws Exception {
        return idOf(mvc.perform(post("/api/v1/organizations/" + orgId + "/projects").with(who)
            .contentType(MediaType.APPLICATION_JSON).content("{\"slug\":\"" + unique("prj") + "\",\"name\":\"x\"}"))
            .andExpect(status().isCreated()));
    }

    /** Makes the person known (first request), then gives them a role in the organization. */
    public void addMember(RequestPostProcessor admin, String orgId, RequestPostProcessor person, String role) throws Exception {
        String me = body(mvc.perform(get("/api/v1/me").with(person)).andExpect(status().isOk()));
        String userId = JsonPath.read(me, "$.id");
        mvc.perform(put("/api/v1/organizations/" + orgId + "/members/" + userId).with(admin)
            .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"" + role + "\"}")).andExpect(status().isOk());
    }

    public static String resources(String orgId, String projectId) {
        return "/api/v1/organizations/" + orgId + "/projects/" + projectId + "/resources";
    }

    public ResultActions create(RequestPostProcessor who, String orgId, String projectId, String json) throws Exception {
        return mvc.perform(post(resources(orgId, projectId)).with(who).header("Idempotency-Key", unique("key-test"))
            .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    /** Polls until the resource reaches the state and no operation is active; returns its JSON. */
    public String await(RequestPostProcessor who, String orgId, String projectId, String id, String state) throws Exception {
        String json = null;
        for (int i = 0; i < 150; i++) {
            json = body(mvc.perform(get(resources(orgId, projectId) + "/" + id).with(who)).andExpect(status().isOk()));
            if (state.equals(JsonPath.read(json, "$.state")) && JsonPath.read(json, "$.activeOperation") == null) {
                return json;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Resource " + id + " did not reach " + state + ": " + json);
    }

    public String createActive(RequestPostProcessor who, String orgId, String projectId, String json) throws Exception {
        String id = idOf(create(who, orgId, projectId, json).andExpect(status().isAccepted()));
        await(who, orgId, projectId, id, "ACTIVE");
        return id;
    }
}
