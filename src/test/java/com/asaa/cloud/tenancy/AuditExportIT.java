package com.asaa.cloud.tenancy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.asaa.cloud.PostgresSupport;
import com.asaa.cloud.contract.ContractValidation;
import com.jayway.jsonpath.JsonPath;

/** Audit export (SEC-15): pages are complete and ordered, formats are well formed, access is ADMIN+ and audited. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(ContractValidation.class)
class AuditExportIT {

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

    private String createOrg(RequestPostProcessor owner) throws Exception {
        return JsonPath.read(mvc.perform(post("/api/v1/organizations").with(owner).contentType(MediaType.APPLICATION_JSON)
            .content("{\"slug\":\"" + unique("org") + "\",\"name\":\"x\"}")).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString(), "$.id");
    }

    private void createProject(RequestPostProcessor who, String orgId) throws Exception {
        mvc.perform(post("/api/v1/organizations/" + orgId + "/projects").with(who).contentType(MediaType.APPLICATION_JSON)
            .content("{\"slug\":\"" + unique("prj") + "\",\"name\":\"x\"}")).andExpect(status().isCreated());
    }

    private static String export(String org) {
        return "/api/v1/organizations/" + org + "/audit-events/export";
    }

    @Test
    void pagesCoverEveryEventOnceInOrder() throws Exception {
        RequestPostProcessor owner = user(unique("owner"));
        String org = createOrg(owner);
        for (int i = 0; i < 4; i++) {
            createProject(owner, org);
        }
        List<Long> expected = jdbc.queryForList("SELECT id FROM audit_event WHERE organization_id = ? ORDER BY id",
            Long.class, UUID.fromString(org));
        assertTrue(expected.size() >= 5, "organization.create + 4 x project.create");

        // Page through with limit=2; the window is fixed now so the export's own audit rows are outside it.
        String to = java.time.Instant.now().plusMillis(1).toString();
        List<Long> seen = new ArrayList<>();
        long after = 0;
        int pages = 0;
        while (true) {
            MockHttpServletResponse r = mvc.perform(get(export(org)).with(owner).param("limit", "2")
                    .param("afterId", Long.toString(after)).param("to", to))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/csv;charset=UTF-8"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse();
            String[] lines = r.getContentAsString().split("\r\n");
            assertEquals("id,occurredAt,actorUserId,action,targetType,targetId,outcome,requestId,detail", lines[0]);
            for (int i = 1; i < lines.length; i++) {
                seen.add(Long.parseLong(lines[i].substring(0, lines[i].indexOf(','))));
            }
            pages++;
            String next = r.getHeader(AuditExportController.NEXT_HEADER);
            if (next == null) {
                break;
            }
            after = Long.parseLong(next);
        }
        assertEquals(expected, seen);
        assertEquals((expected.size() + 1) / 2, pages);
        assertTrue(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE organization_id = ? AND action = 'audit.export' "
            + "AND outcome = 'SUCCESS'", Integer.class, UUID.fromString(org)) >= pages);
    }

    @Test
    void ndjsonLinesAreJsonObjects() throws Exception {
        RequestPostProcessor owner = user(unique("owner"));
        String org = createOrg(owner);
        createProject(owner, org);
        MockHttpServletResponse r = mvc.perform(get(export(org)).with(owner).param("format", "ndjson"))
            .andExpect(status().isOk()).andExpect(header().string("Content-Type", "application/x-ndjson"))
            .andReturn().getResponse();
        assertNull(r.getHeader(AuditExportController.NEXT_HEADER));
        String[] lines = r.getContentAsString().split("\n");
        assertTrue(lines.length >= 2);
        for (String line : lines) {
            assertEquals(org, JsonPath.read(line, "$.organizationId"));
            assertNotNull(JsonPath.read(line, "$.action"));
            assertTrue(JsonPath.<Object>read(line, "$.id") instanceof Number);
        }
        assertEquals("organization.create", JsonPath.read(lines[0], "$.action"));
    }

    @Test
    void exportNeedsAdminAndValidParameters() throws Exception {
        RequestPostProcessor owner = user(unique("owner"));
        String memberSubject = unique("member");
        RequestPostProcessor member = user(memberSubject);
        String org = createOrg(owner);
        mvc.perform(get("/api/v1/me").with(member)).andExpect(status().isOk());
        UUID memberId = jdbc.queryForObject("SELECT id FROM app_user WHERE subject = ?", UUID.class, memberSubject);
        mvc.perform(put("/api/v1/organizations/" + org + "/members/" + memberId).with(owner)
            .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"MEMBER\"}")).andExpect(status().is2xxSuccessful());

        mvc.perform(get(export(org))).andExpect(status().isUnauthorized());
        mvc.perform(get(export(org)).with(member)).andExpect(status().isForbidden());
        mvc.perform(get(export(org)).with(user(unique("outsider")))).andExpect(status().isNotFound());
        mvc.perform(get(export(org)).with(owner).param("format", "xml")).andExpect(status().isBadRequest());
        mvc.perform(get(export(org)).with(owner).param("limit", "0")).andExpect(status().isBadRequest());
        mvc.perform(get(export(org)).with(owner).param("limit", "10001")).andExpect(status().isBadRequest());
        mvc.perform(get(export(org)).with(owner).param("from", "2024-02-01T00:00:00Z").param("to", "2024-01-01T00:00:00Z"))
            .andExpect(status().isBadRequest());
        mvc.perform(get(export(org)).with(owner).param("from", "2020-01-01T00:00:00Z").param("to", "2024-01-01T00:00:00Z"))
            .andExpect(status().isBadRequest());
        assertTrue(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE organization_id = ? AND action = 'audit.export' "
            + "AND outcome = 'DENIED'", Integer.class, UUID.fromString(org)) >= 2);
    }
}
