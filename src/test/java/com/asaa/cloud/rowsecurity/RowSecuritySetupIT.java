package com.asaa.cloud.rowsecurity;

import static com.asaa.cloud.ApiTestSupport.person;
import static com.asaa.cloud.ApiTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;

import com.asaa.cloud.ApiTestSupport;
import com.asaa.cloud.PostgresSupport;

import jakarta.persistence.EntityManager;

/**
 * TEN-03 on databases that differ: one that refuses the restricted role (the application of this test runs on it), one
 * whose owner has the rights Neon gives, and one upgraded from V11 with data.
 */
@SpringBootTest(properties = {"asaa.cloud.provisioning.operations.poll-interval=PT0.1S", "asaa.cloud.rate-limit.enabled=false"})
@AutoConfigureMockMvc
class RowSecuritySetupIT {

    private static final PostgresSupport.Database REFUSING = databaseOwnedBy("NOCREATEROLE");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        REFUSING.register(registry);
        registry.add("asaa.cloud.row-security.role", () -> "it_never_" + UUID.randomUUID().toString().substring(0, 8));
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate application;
    @Autowired
    RowSecurity rowSecurity;
    @Autowired
    EntityManager entities;
    @Autowired
    PlatformTransactionManager transactions;

    /** A database whose tables belong to an ordinary user, not to a superuser. */
    private static PostgresSupport.Database databaseOwnedBy(String attributes) {
        PostgresSupport.Database created = PostgresSupport.createDatabase();
        String user = "it_owner_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        JdbcTemplate superuser = created.owner();
        superuser.execute("CREATE ROLE " + user + " LOGIN PASSWORD 'it' " + attributes);
        superuser.execute("ALTER SCHEMA public OWNER TO " + user);
        return new PostgresSupport.Database(created.url(), user, "it");
    }

    private RowSecurity rowSecurity(PostgresSupport.Database database, String mode, String role) {
        return new RowSecurity(new RowSecurityDataSource(database.owner().getDataSource()), entities, transactions, mode, role);
    }

    @Test
    void withoutTheRoleTheApplicationWorksAndSaysSo() throws Exception {
        assertThat(rowSecurity.state().active()).isFalse();
        mvc.perform(get("/api/v1/platform/overview")).andExpect(status().isOk())
            .andExpect(jsonPath("$.services[?(@.id=='identity')].checks[?(@.name=='Row-level security between organizations')].passed").value(false))
            .andExpect(jsonPath("$.services[?(@.id=='identity')].checks[?(@.name=='Row-level security between organizations')].detail")
                .value(org.hamcrest.Matchers.hasItem(org.hamcrest.Matchers.startsWith("Not active"))));
        ApiTestSupport api = new ApiTestSupport(mvc);
        var owner = person(unique("owner"));
        String org = api.createOrg(owner);
        String project = api.createProject(owner, org);
        api.createActive(owner, org, project, "{\"type\":\"storage.bucket\",\"name\":\"b-1\",\"spec\":{}}");
        mvc.perform(get("/api/v1/organizations/" + org + "/audit-events").with(owner)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/organizations/" + org).with(person(unique("outsider")))).andExpect(status().isNotFound());
        assertThat(application.queryForObject("SELECT count(*) FROM organization", Long.class)).isPositive();
    }

    @Test
    void requiredRefusesToStartAndOffSaysSo() {
        RowSecurity required = rowSecurity(REFUSING, "required", "it_never_required");
        assertThatThrownBy(required::afterSingletonsInstantiated).isInstanceOf(IllegalStateException.class).hasMessageContaining("required");
        RowSecurity off = rowSecurity(REFUSING, "off", "it_never_off");
        off.afterSingletonsInstantiated();
        assertThat(off.state().active()).isFalse();
        assertThat(off.state().detail()).contains("switched off");
        assertThatThrownBy(() -> rowSecurity(REFUSING, "auto", "x; DROP TABLE project")).isInstanceOf(IllegalStateException.class);
    }

    /** The rights of the first user of a Neon project: no superuser, may create roles, and bypasses row-level security. */
    @Test
    void anOwnerThatBypassesRowSecurityIsRestrictedToo() throws Exception {
        PostgresSupport.Database database = databaseOwnedBy("CREATEROLE BYPASSRLS");
        migrate(database, "latest");
        UUID mine = Organizations.seed(database.owner());
        Organizations.seed(database.owner());
        String role = "it_tenant_" + UUID.randomUUID().toString().substring(0, 8);
        for (int start = 0; start < 2; start++) { // a second start finds everything in place
            RowSecurity security = rowSecurity(database, "required", role);
            security.afterSingletonsInstantiated();
            assertThat(security.state().active()).isTrue();
        }
        RowSecurityDataSource source = new RowSecurityDataSource(database.owner().getDataSource());
        source.enforce(role);
        try (Connection connection = source.getConnection()) {
            connection.setAutoCommit(false);
            ((RowSecurityDataSource.ScopedConnection) connection).scope(RowSecurityDataSource.Scope.organization(mine));
            for (String table : RowSecurity.GRANTS.keySet()) {
                try (var sql = connection.prepareStatement("SELECT count(*), count(*) FILTER (WHERE "
                        + Organizations.owner(table) + " IS DISTINCT FROM ?) FROM " + table)) {
                    sql.setObject(1, mine);
                    try (var rows = sql.executeQuery()) {
                        rows.next();
                        assertThat(rows.getLong(1)).as(table).isPositive();
                        assertThat(rows.getLong(2)).as(table).isZero();
                    }
                }
            }
            connection.rollback();
        }
        // The role cannot sign in and can do no more than the application needs.
        assertThat(database.owner().queryForMap("SELECT rolcanlogin, rolsuper, rolbypassrls, rolcreaterole FROM pg_roles WHERE rolname = ?", role))
            .containsOnly(Map.entry("rolcanlogin", false), Map.entry("rolsuper", false), Map.entry("rolbypassrls", false), Map.entry("rolcreaterole", false));
        assertThat(database.owner().queryForObject("SELECT has_table_privilege(?::name, 'audit_event', 'UPDATE') OR "
            + "has_table_privilege(?::name, 'audit_event', 'DELETE') OR has_table_privilege(?::name, 'audit_chain', 'INSERT') OR "
            + "has_table_privilege(?::name, 'flyway_schema_history', 'SELECT')", Boolean.class, role, role, role, role)).isFalse();
    }

    private static Flyway flyway(PostgresSupport.Database database, String location, String target) {
        return Flyway.configure().dataSource(database.url(), database.user(), database.password()).locations(location).target(target).load();
    }

    private static void migrate(PostgresSupport.Database database, String target) {
        flyway(database, "classpath:db/migration", target).migrate();
    }

    private static Map<String, String> contents(JdbcTemplate owner) {
        Map<String, String> all = new TreeMap<>();
        for (String table : RowSecurity.GRANTS.keySet()) {
            all.put(table, owner.queryForObject("SELECT count(*) || ' ' || md5(string_agg(t::text, '|' ORDER BY t::text)) FROM " + table + " t", String.class));
        }
        return all;
    }

    /** Nothing changes for the version before this one, so going back to it needs no change in the database. */
    @Test
    void upgradingKeepsDataAndThePreviousVersionWorking(@TempDir Path previousRelease) throws Exception {
        PostgresSupport.Database database = databaseOwnedBy("NOCREATEROLE");
        migrate(database, "11");
        JdbcTemplate owner = database.owner();
        Organizations.seed(owner);
        UUID org = Organizations.seed(owner);
        Map<String, String> before = contents(owner);

        migrate(database, "latest");
        assertThat(contents(owner)).isEqualTo(before);

        // What the previous version does: no role, no organization, plain statements as the owner over all organizations.
        Organizations.seed(owner);
        assertThat(owner.queryForObject("SELECT count(*) FROM organization", Long.class)).isEqualTo(3);
        assertThat(owner.update("UPDATE project SET name = 'renamed' WHERE organization_id = ?", org)).isEqualTo(1);
        assertThat(owner.queryForMap("SELECT * FROM audit_chain_verify(?)", org)).containsEntry("problem", null);
        // And it starts: Flyway accepts a database that is ahead of the migrations it knows.
        try (var files = Files.list(Path.of("src/main/resources/db/migration"))) {
            for (Path file : files.filter(f -> !f.getFileName().toString().startsWith("V12__")).toList()) {
                Files.copy(file, previousRelease.resolve(file.getFileName().toString()));
            }
        }
        assertThat(flyway(database, "filesystem:" + previousRelease, "latest").migrate().migrationsExecuted).isZero();
    }
}
