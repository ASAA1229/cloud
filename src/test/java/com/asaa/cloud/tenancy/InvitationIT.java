package com.asaa.cloud.tenancy;

import static com.asaa.cloud.ApiTestSupport.ISSUER;
import static com.asaa.cloud.ApiTestSupport.body;
import static com.asaa.cloud.ApiTestSupport.idOf;
import static com.asaa.cloud.ApiTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.asaa.cloud.ApiTestSupport;
import com.asaa.cloud.PostgresSupport;
import com.asaa.cloud.contract.ContractValidation;
import com.jayway.jsonpath.JsonPath;

/** IAM-11: only the verified owner of the invited address can answer, and nobody gains more than the inviter may grant. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(ContractValidation.class)
class InvitationIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    @Autowired
    MockMvc mvc;

    private final JdbcClient jdbc = JdbcClient.create(PostgresSupport.owner());

    ApiTestSupport api;
    RequestPostProcessor owner;
    String orgId;
    String email;

    @BeforeEach
    void organization() throws Exception {
        api = new ApiTestSupport(mvc);
        owner = verified(unique("owner"));
        orgId = api.createOrg(owner);
        email = unique("guest") + "@example.test";
    }

    private static RequestPostProcessor person(String subject, String email, Boolean verified) {
        return jwt().jwt(j -> {
            j.subject(subject).issuer(ISSUER).claim("email", email);
            if (verified != null) {
                j.claim("email_verified", verified);
            }
        });
    }

    private static RequestPostProcessor verified(String subject) {
        return person(subject, subject + "@example.test", true);
    }

    private ResultActions invite(RequestPostProcessor who, String address, String role) throws Exception {
        return mvc.perform(post("/api/v1/organizations/" + orgId + "/invitations").with(who)
            .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"" + address + "\",\"role\":\"" + role + "\"}"));
    }

    private ResultActions answer(RequestPostProcessor who, String id, String action) throws Exception {
        return mvc.perform(post("/api/v1/me/invitations/" + id + "/" + action).with(who));
    }

    private ResultActions mine(RequestPostProcessor who) throws Exception {
        return mvc.perform(get("/api/v1/me/invitations").with(who)).andExpect(status().isOk());
    }

    private String userId(RequestPostProcessor who) throws Exception {
        return JsonPath.read(body(mvc.perform(get("/api/v1/me").with(who))), "$.id");
    }

    private void expectState(String state) throws Exception {
        mvc.perform(get("/api/v1/organizations/" + orgId + "/invitations").with(owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].state").value(state));
    }

    @Test
    void verifiedPersonSeesAndAcceptsWithTheInvitedRole() throws Exception {
        String id = idOf(invite(owner, email.toUpperCase(), "MEMBER").andExpect(status().isCreated())
            .andExpect(jsonPath("$.email").value(email)).andExpect(jsonPath("$.state").value("PENDING")));
        RequestPostProcessor guest = person(unique("sub"), email, true);
        mine(guest).andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].id").value(id)).andExpect(jsonPath("$[0].role").value("MEMBER"));

        answer(guest, id, "accept").andExpect(status().isOk()).andExpect(jsonPath("$.id").value(orgId)).andExpect(jsonPath("$.role").value("MEMBER"));
        mvc.perform(get("/api/v1/organizations/" + orgId).with(guest)).andExpect(jsonPath("$.role").value("MEMBER"));
        answer(guest, id, "accept").andExpect(status().isNotFound());
        mine(guest).andExpect(jsonPath("$", hasSize(0)));
        expectState("ACCEPTED");
        mvc.perform(get("/api/v1/organizations/" + orgId + "/audit-events").with(owner))
            .andExpect(jsonPath("$[*].action", hasItems("invitation.create", "invitation.accept")));
    }

    @Test
    void unverifiedOrDifferentEmailCannotSeeOrAnswer() throws Exception {
        String id = idOf(invite(owner, email, "ADMIN").andExpect(status().isCreated()));
        for (RequestPostProcessor other : new RequestPostProcessor[] {
                person(unique("sub"), email, false), person(unique("sub"), email, null), verified(unique("other"))}) {
            mine(other).andExpect(jsonPath("$", hasSize(0)));
            answer(other, id, "accept").andExpect(status().isNotFound());
            answer(other, id, "decline").andExpect(status().isNotFound());
        }
        // An address that is no longer verified, or was changed, stops counting at once.
        String subject = unique("sub");
        mine(person(subject, email, true)).andExpect(jsonPath("$", hasSize(1)));
        mine(person(subject, email, false)).andExpect(jsonPath("$", hasSize(0)));
        mine(person(subject, email, true)).andExpect(jsonPath("$", hasSize(1)));
        mine(person(subject, "changed-" + email, null)).andExpect(jsonPath("$", hasSize(0)));
        expectState("PENDING");
    }

    @Test
    void answerIsTheSameWhetherOrNotAnAccountExists() throws Exception {
        String known = unique("known");
        userId(verified(known));
        String withAccount = body(invite(owner, known + "@example.test", "VIEWER").andExpect(status().isCreated()));
        String without = body(invite(owner, email, "VIEWER").andExpect(status().isCreated()));
        assertThat(shape(withAccount, known + "@example.test")).isEqualTo(shape(without, email));
    }

    private static String shape(String json, String address) {
        return json.replace(address, "EMAIL").replaceAll("[0-9a-f]{8}-[0-9a-f-]{27}", "ID").replaceAll("\\d{4}-\\d\\d-\\d\\dT[0-9:.]+Z", "TIME");
    }

    @Test
    void rolesLimitWhoMayInviteAndWhat() throws Exception {
        RequestPostProcessor admin = verified(unique("admin"));
        RequestPostProcessor member = verified(unique("member"));
        api.addMember(owner, orgId, admin, "ADMIN");
        api.addMember(owner, orgId, member, "MEMBER");
        invite(verified(unique("mallory")), email, "VIEWER").andExpect(status().isNotFound());
        invite(member, email, "VIEWER").andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/organizations/" + orgId + "/invitations").with(member)).andExpect(status().isForbidden());
        invite(admin, email, "OWNER").andExpect(status().isForbidden());
        invite(admin, "not-an-email", "VIEWER").andExpect(status().isBadRequest());
        String id = idOf(invite(admin, email, "ADMIN").andExpect(status().isCreated()));
        invite(admin, email, "VIEWER").andExpect(status().isConflict());

        // The inviter lost the right to grant ADMIN before the answer: the invitation grants nothing.
        mvc.perform(put("/api/v1/organizations/" + orgId + "/members/" + userId(admin)).with(owner)
            .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"MEMBER\"}")).andExpect(status().isOk());
        RequestPostProcessor guest = person(unique("sub"), email, true);
        answer(guest, id, "accept").andExpect(status().isConflict());
        mvc.perform(get("/api/v1/organizations/" + orgId).with(guest)).andExpect(status().isNotFound());
    }

    @Test
    void declinedWithdrawnAndExpiredInvitationsCannotBeAccepted() throws Exception {
        RequestPostProcessor guest = person(unique("sub"), email, true);
        String declined = idOf(invite(owner, email, "VIEWER").andExpect(status().isCreated()));
        answer(guest, declined, "decline").andExpect(status().isNoContent());
        answer(guest, declined, "accept").andExpect(status().isNotFound());
        expectState("DECLINED");

        String withdrawn = idOf(invite(owner, email, "VIEWER").andExpect(status().isCreated()));
        String path = "/api/v1/organizations/" + orgId + "/invitations/" + withdrawn;
        RequestPostProcessor stranger = verified(unique("stranger"));
        String otherOrg = api.createOrg(stranger);
        mvc.perform(delete("/api/v1/organizations/" + otherOrg + "/invitations/" + withdrawn).with(stranger)).andExpect(status().isNotFound());
        mvc.perform(delete(path).with(owner)).andExpect(status().isNoContent());
        mvc.perform(delete(path).with(owner)).andExpect(status().isNotFound());
        answer(guest, withdrawn, "accept").andExpect(status().isNotFound());

        String expired = idOf(invite(owner, email, "VIEWER").andExpect(status().isCreated()));
        jdbc.sql("UPDATE organization_invitation SET created_at = now() - interval '8 days', expires_at = now() - interval '1 day' WHERE id = :id")
            .param("id", UUID.fromString(expired)).update();
        mine(guest).andExpect(jsonPath("$", hasSize(0)));
        answer(guest, expired, "accept").andExpect(status().isNotFound());
        invite(owner, email, "VIEWER").andExpect(status().isCreated()); // an expired one does not block a new one
        expectState("PENDING");
    }

    @Test
    void removedMemberCannotReturnThroughAnOlderInvitation() throws Exception {
        RequestPostProcessor guest = person(unique("sub"), email, true);
        String id = idOf(invite(owner, email, "MEMBER").andExpect(status().isCreated()));
        api.addMember(owner, orgId, guest, "VIEWER");
        answer(guest, id, "accept").andExpect(status().isConflict());
        mvc.perform(delete("/api/v1/organizations/" + orgId + "/members/" + userId(guest)).with(owner)).andExpect(status().isNoContent());
        answer(guest, id, "accept").andExpect(status().isNotFound());
        expectState("WITHDRAWN");
    }
}
