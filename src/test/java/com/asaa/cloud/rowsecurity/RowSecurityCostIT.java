package com.asaa.cloud.rowsecurity;

import static com.asaa.cloud.ApiTestSupport.person;
import static com.asaa.cloud.ApiTestSupport.resources;
import static com.asaa.cloud.ApiTestSupport.unique;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.asaa.cloud.ApiTestSupport;
import com.asaa.cloud.PostgresSupport;

/**
 * Measures what row-level security costs the list pages; asserts nothing about time. Not part of a normal run:
 * {@code ASAA_MEASURE_ROW_SECURITY=true mvnw verify -Dit.test=RowSecurityCostIT}. Results: docs/ROW-LEVEL-SECURITY.md.
 */
@EnabledIfEnvironmentVariable(named = "ASAA_MEASURE_ROW_SECURITY", matches = "true")
@SpringBootTest(properties = {
    "asaa.cloud.row-security.mode=required",
    "asaa.cloud.provisioning.operations.worker-enabled=false",
    "asaa.cloud.rate-limit.enabled=false"})
@AutoConfigureMockMvc
class RowSecurityCostIT {

    private static final int OTHER_ORGANIZATIONS = 300;
    private static final int ROUNDS = 400;
    private static final PostgresSupport.Database DATABASE = PostgresSupport.createDatabase();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        DATABASE.register(registry);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource dataSource;

    @Test
    void listPages() throws Exception {
        JdbcTemplate owner = DATABASE.owner();
        ApiTestSupport api = new ApiTestSupport(mvc);
        var someone = person(unique("owner"));
        String org = api.createOrg(someone);
        String project = api.createProject(someone, org);
        UUID user = Organizations.ownerOf(owner, UUID.fromString(org));
        owner.update("INSERT INTO organization SELECT gen_random_uuid(), 'other-' || i, 'x', now(), ? FROM generate_series(1, ?) i", user, OTHER_ORGANIZATIONS);
        owner.update("INSERT INTO project SELECT gen_random_uuid(), o.id, 'p-' || i, 'x', now(), ? FROM organization o, generate_series(1, 4) i", user);
        owner.update("""
            INSERT INTO cloud_resource (id, organization_id, project_id, type, name, provider_id, simulated, state, spec, created_at, created_by, updated_at)
            SELECT gen_random_uuid(), p.organization_id, p.id, 'storage.bucket', 'r-' || i, 'cost-test', false, 'ACTIVE', '{}', now(), ?, now()
            FROM project p, generate_series(1, 25) i""", user);
        owner.update("INSERT INTO storage_bucket SELECT id, organization_id, project_id, name, 'VIEWER', 'MEMBER', now() FROM cloud_resource");
        owner.update("INSERT INTO storage_object SELECT gen_random_uuid(), b.resource_id, b.organization_id, 'k-' || i, 1, 'text/plain', 'x', ?, now(), ?, now() "
            + "FROM storage_bucket b, generate_series(1, 4) i", user, user);
        owner.update("""
            INSERT INTO usage_event (organization_id, project_id, resource_id, resource_type, provider_id, simulated, event, occurred_at)
            SELECT organization_id, project_id, id, type, provider_id, false, 'START', now() - interval '1 hour' FROM cloud_resource""");
        owner.update("""
            INSERT INTO approval_request (id, organization_id, project_id, resource_id, requested_by, reasons, state, expires_at, created_at)
            SELECT gen_random_uuid(), organization_id, project_id, id, ?, 'r', 'REJECTED', now(), now() FROM cloud_resource WHERE name LIKE 'r-1%'""", user);
        owner.update("INSERT INTO audit_event (occurred_at, organization_id, action, outcome) SELECT now(), o.id, 'x', 'SUCCESS' FROM organization o, generate_series(1, 200)");
        owner.execute("VACUUM ANALYZE");

        String base = "/api/v1/organizations/" + org;
        Map<String, String> pages = new LinkedHashMap<>();
        pages.put("organizations", "/api/v1/organizations");
        pages.put("members", base + "/members");
        pages.put("projects", base + "/projects");
        pages.put("resources", resources(org, project));
        pages.put("buckets", base + "/projects/" + project + "/buckets");
        pages.put("approvals", base + "/approvals");
        pages.put("audit events", base + "/audit-events");
        pages.put("usage", base + "/usage");

        RowSecurityDataSource source = (RowSecurityDataSource) dataSource;
        System.out.println("COST rows: " + owner.queryForObject("SELECT (SELECT count(*) FROM cloud_resource) || ' resources, ' || "
            + "(SELECT count(*) FROM storage_object) || ' objects, ' || (SELECT count(*) FROM audit_event) || ' audit events'", String.class));
        for (var page : pages.entrySet()) {
            long[][] times = new long[2][ROUNDS];
            for (int i = -150; i < ROUNDS; i++) { // the first ones only warm up
                for (int on = 0; on < 2; on++) { // alternating, so both meet the same conditions
                    source.enforce(on == 1 ? "asaa_cloud_tenant" : null);
                    long start = System.nanoTime();
                    mvc.perform(get(page.getValue()).with(someone)).andExpect(status().isOk());
                    if (i >= 0) {
                        times[on][i] = System.nanoTime() - start;
                    }
                }
            }
            for (long[] t : times) {
                Arrays.sort(t);
            }
            System.out.printf("COST %s | %.2f | %.2f | %.2f | %.2f%n", page.getKey(), times[0][ROUNDS / 2] / 1e6, times[1][ROUNDS / 2] / 1e6,
                times[0][ROUNDS * 95 / 100] / 1e6, times[1][ROUNDS * 95 / 100] / 1e6);
        }
        source.enforce("asaa_cloud_tenant");
    }
}
