package com.asaa.cloud.iam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.asaa.cloud.PostgresSupport;
import com.asaa.cloud.contract.ContractValidation;
import com.jayway.jsonpath.JsonPath;

/**
 * IAM-10 against a real PostgreSQL, through the real security filter chain: API keys are sent as
 * {@code Authorization: Bearer asaa_sk_...}, exactly as the CLI and SDKs will send them. People are simulated with
 * JWT principals. Every response is checked against the committed OpenAPI contract.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(ContractValidation.class)
class ServiceAccountIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    @Autowired
    MockMvc mvc;
    private final JdbcClient jdbc = JdbcClient.create(PostgresSupport.owner());

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static RequestPostProcessor person(String subject) {
        return jwt().jwt(j -> j.subject(subject).issuer("https://idp.test/realms/asaa").claim("email", subject + "@example.test"));
    }

    private static RequestPostProcessor key(String token) {
        return request -> {
            request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
            return request;
        };
    }

    private String createOrg(RequestPostProcessor owner) throws Exception {
        String slug = unique("org");
        String json = mvc.perform(post("/api/v1/organizations").with(owner).contentType(MediaType.APPLICATION_JSON)
                .content("{\"slug\":\"" + slug + "\",\"name\":\"Org\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(json, "$.id");
    }

    private String createAccount(RequestPostProcessor admin, String orgId, String role) throws Exception {
        String json = mvc.perform(post("/api/v1/organizations/" + orgId + "/service-accounts").with(admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + unique("ci") + "\",\"description\":\"pipeline\",\"role\":\"" + role + "\"}"))
            .andExpect(status().isCreated())
            .andExpect(header().exists("Location"))
            .andExpect(jsonPath("$.role").value(role))
            .andExpect(jsonPath("$.state").value("ACTIVE"))
            .andReturn().getResponse().getContentAsString();
        return JsonPath.read(json, "$.id");
    }

    private String createKey(RequestPostProcessor admin, String orgId, String accountId) throws Exception {
        String json = mvc.perform(post(keys(orgId, accountId)).with(admin).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"deploy\",\"expiresInDays\":30}"))
            .andExpect(status().isCreated())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.key.state").value("ACTIVE"))
            .andReturn().getResponse().getContentAsString();
        String secret = JsonPath.read(json, "$.secret");
        assertThat(secret).startsWith("asaa_sk_");
        return secret;
    }

    private static String accounts(String orgId) {
        return "/api/v1/organizations/" + orgId + "/service-accounts";
    }

    private static String keys(String orgId, String accountId) {
        return accounts(orgId) + "/" + accountId + "/keys";
    }

    @Test
    void aKeyActsAsItsServiceAccountWithinItsRoleAndOrganizationOnly() throws Exception {
        RequestPostProcessor alice = person(unique("alice"));
        String orgId = createOrg(alice);
        String otherOrg = createOrg(person(unique("bob")));
        String accountId = createAccount(alice, orgId, "MEMBER");
        String token = createKey(alice, orgId, accountId);

        String me = mvc.perform(get("/api/v1/me").with(key(token)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.organizations[0].id").value(orgId))
            .andExpect(jsonPath("$.organizations[0].role").value("MEMBER"))
            .andReturn().getResponse().getContentAsString();
        String accountUserId = JsonPath.read(me, "$.id");

        // MEMBER may create projects, so the key may too; the project is attributed to the service account.
        mvc.perform(post("/api/v1/organizations/" + orgId + "/projects").with(key(token)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"slug\":\"" + unique("prj") + "\",\"name\":\"From CI\"}"))
            .andExpect(status().isCreated());
        // Below its role: 403. Other tenants: 404, as for any outsider.
        mvc.perform(get("/api/v1/organizations/" + orgId + "/audit-events").with(key(token))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/organizations/" + otherOrg).with(key(token))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/organizations/" + otherOrg + "/projects").with(key(token))).andExpect(status().isNotFound());

        mvc.perform(get("/api/v1/organizations/" + orgId + "/audit-events?limit=200").with(alice))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[*].action", hasItems("service_account.create", "api_key.create", "project.create")))
            .andExpect(jsonPath("$[?(@.action == 'project.create')].actorUserId", hasItem(accountUserId)));

        // last_used_at is recorded; the secret is never listed again.
        mvc.perform(get(keys(orgId, accountId)).with(alice))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].lastUsedAt").isNotEmpty())
            .andExpect(jsonPath("$[0].secret").doesNotExist());
    }

    @Test
    void invalidRevokedExpiredAndDisabledKeysAreAllRejected() throws Exception {
        RequestPostProcessor alice = person(unique("alice"));
        String orgId = createOrg(alice);
        String accountId = createAccount(alice, orgId, "VIEWER");
        String token = createKey(alice, orgId, accountId);
        mvc.perform(get("/api/v1/organizations/" + orgId).with(key(token))).andExpect(status().isOk());

        String wrongSecret = token.substring(0, token.length() - 4) + (token.endsWith("AAAA") ? "BBBB" : "AAAA");
        mvc.perform(get("/api/v1/me").with(key(wrongSecret))).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/me").with(key("asaa_sk_not-a-key"))).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/me").with(key(ApiKeySecret.generate(UUID.randomUUID()).token()))).andExpect(status().isUnauthorized());

        // Expired
        String expiring = createKey(alice, orgId, accountId);
        UUID expiringId = ApiKeySecret.parse(expiring).orElseThrow().keyId();
        jdbc.sql("UPDATE api_key SET created_at = now() - interval '2 days', expires_at = now() - interval '1 day' WHERE id = :id")
            .param("id", expiringId).update();
        mvc.perform(get("/api/v1/me").with(key(expiring))).andExpect(status().isUnauthorized());
        mvc.perform(get(keys(orgId, accountId)).with(alice))
            .andExpect(jsonPath("$[?(@.id == '" + expiringId + "')].state", hasItem("EXPIRED")));

        // Revoked
        UUID keyId = ApiKeySecret.parse(token).orElseThrow().keyId();
        mvc.perform(delete(keys(orgId, accountId) + "/" + keyId).with(alice))
            .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("REVOKED"));
        mvc.perform(get("/api/v1/me").with(key(token))).andExpect(status().isUnauthorized());

        // Disabled account: its other keys stop working, its membership is gone, it can get no new keys.
        String second = createKey(alice, orgId, accountId);
        mvc.perform(get("/api/v1/me").with(key(second))).andExpect(status().isOk());
        mvc.perform(delete(accounts(orgId) + "/" + accountId).with(alice))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.state").value("DISABLED"))
            .andExpect(jsonPath("$.role").doesNotExist());
        mvc.perform(get("/api/v1/me").with(key(second))).andExpect(status().isUnauthorized());
        mvc.perform(get(keys(orgId, accountId)).with(alice)).andExpect(jsonPath("$[*].state", not(hasItem("ACTIVE"))));
        mvc.perform(post(keys(orgId, accountId)).with(alice).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"again\"}"))
            .andExpect(status().isConflict());
    }

    @Test
    void serviceAccountsCannotEscalateOrActAsAPerson() throws Exception {
        RequestPostProcessor alice = person(unique("alice"));
        String orgId = createOrg(alice);
        String accountId = createAccount(alice, orgId, "ADMIN");
        String token = createKey(alice, orgId, accountId);
        String accountUserId = JsonPath.read(mvc.perform(get(accounts(orgId) + "/" + accountId).with(alice))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.userId");

        // Even as ADMIN it may read service accounts but not create them, mint keys, change roles,
        // create organizations, or decide approvals.
        mvc.perform(get(accounts(orgId)).with(key(token))).andExpect(status().isOk());
        mvc.perform(post(accounts(orgId)).with(key(token)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + unique("sa") + "\",\"role\":\"ADMIN\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(post(keys(orgId, accountId)).with(key(token)).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"self\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/organizations/" + orgId + "/members/" + accountUserId).with(key(token))
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"OWNER\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/organizations").with(key(token)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"slug\":\"" + unique("org") + "\",\"name\":\"x\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/organizations/" + orgId + "/approvals/" + UUID.randomUUID() + "/approve").with(key(token))
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());

        // A person cannot raise a service account's role through the membership API either.
        mvc.perform(put("/api/v1/organizations/" + orgId + "/members/" + accountUserId).with(alice)
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"OWNER\"}"))
            .andExpect(status().isConflict());
        // And the service never creates an OWNER service account.
        mvc.perform(post(accounts(orgId)).with(alice).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + unique("sa") + "\",\"role\":\"OWNER\"}"))
            .andExpect(status().isBadRequest());

        mvc.perform(get("/api/v1/organizations/" + orgId + "/audit-events?limit=200").with(alice))
            .andExpect(jsonPath("$[?(@.outcome == 'DENIED' && @.actorUserId == '" + accountUserId + "')].action",
                hasItems("service_account.create", "api_key.create", "membership.set_role", "approval.approve")));
    }

    @Test
    void onlyAdminsManageServiceAccountsAndKeyLimitsHold() throws Exception {
        RequestPostProcessor alice = person(unique("alice"));
        String bobSubject = unique("bob");
        RequestPostProcessor bob = person(bobSubject);
        RequestPostProcessor mallory = person(unique("mallory"));
        String orgId = createOrg(alice);
        String bobId = JsonPath.read(mvc.perform(get("/api/v1/me").with(bob)).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(put("/api/v1/organizations/" + orgId + "/members/" + bobId).with(alice)
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"MEMBER\"}"))
            .andExpect(status().isOk());
        String accountId = createAccount(alice, orgId, "VIEWER");

        mvc.perform(get(accounts(orgId)).with(bob)).andExpect(status().isForbidden());
        mvc.perform(post(keys(orgId, accountId)).with(bob).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(get(accounts(orgId)).with(mallory)).andExpect(status().isNotFound());
        mvc.perform(get(accounts(orgId) + "/" + accountId).with(mallory)).andExpect(status().isNotFound());

        // Validation
        mvc.perform(post(keys(orgId, accountId)).with(alice).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"x\",\"expiresInDays\":0}"))
            .andExpect(status().isBadRequest());
        mvc.perform(post(keys(orgId, accountId)).with(alice).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"x\",\"expiresInDays\":366}"))
            .andExpect(status().isBadRequest());
        mvc.perform(post(accounts(orgId)).with(alice).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Not Valid\",\"role\":\"VIEWER\"}"))
            .andExpect(status().isBadRequest());

        // At most two active keys, enough to rotate.
        createKey(alice, orgId, accountId);
        createKey(alice, orgId, accountId);
        mvc.perform(post(keys(orgId, accountId)).with(alice).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"third\"}"))
            .andExpect(status().isConflict());

        // A service account of another organization is not found here.
        String otherOrg = createOrg(alice);
        mvc.perform(get(accounts(otherOrg) + "/" + accountId).with(alice)).andExpect(status().isNotFound());
        mvc.perform(get(keys(otherOrg, accountId)).with(alice)).andExpect(status().isNotFound());

        // Duplicate name in the same organization
        String name = unique("dup");
        String body = "{\"name\":\"" + name + "\",\"role\":\"VIEWER\"}";
        mvc.perform(post(accounts(orgId)).with(alice).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated());
        mvc.perform(post(accounts(orgId)).with(alice).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isConflict());
    }
}
