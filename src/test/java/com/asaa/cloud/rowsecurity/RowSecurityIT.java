package com.asaa.cloud.rowsecurity;

import static com.asaa.cloud.ApiTestSupport.body;
import static com.asaa.cloud.ApiTestSupport.person;
import static com.asaa.cloud.ApiTestSupport.resources;
import static com.asaa.cloud.ApiTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import com.asaa.cloud.ApiTestSupport;
import com.asaa.cloud.PostgresSupport;
import com.asaa.cloud.contract.ContractValidation;
import com.asaa.cloud.rowsecurity.RowSecurityDataSource.Scope;
import com.asaa.cloud.rowsecurity.RowSecurityDataSource.ScopedConnection;
import com.jayway.jsonpath.JsonPath;
import com.zaxxer.hikari.HikariDataSource;

/** TEN-03: PostgreSQL itself keeps organizations apart, tried in SQL for every table and through the running application. */
@SpringBootTest(properties = {
    "asaa.cloud.row-security.mode=required",
    "asaa.cloud.provisioning.operations.poll-interval=PT0.1S",
    "asaa.cloud.rate-limit.enabled=false"})
@AutoConfigureMockMvc
@Import(ContractValidation.class)
class RowSecurityIT {

    private static final PostgresSupport.Database DATABASE = PostgresSupport.createDatabase();
    private static final JdbcTemplate OWNER = DATABASE.owner();
    private static final String ROLE = "asaa_cloud_tenant";
    private static final String REFUSED = "42501"; // insufficient_privilege: a missing right, or a policy

    private static UUID mine;
    private static UUID theirs;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        DATABASE.register(registry);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate application;
    @Autowired
    TransactionTemplate transaction;
    @Autowired
    RowSecurity rowSecurity;

    @BeforeAll
    static void seed(@Autowired RowSecurity started) {
        mine = Organizations.seed(OWNER);
        theirs = Organizations.seed(OWNER);
    }

    static Stream<String> tables() {
        return RowSecurity.GRANTS.keySet().stream().sorted();
    }

    private interface Work<T> {
        T in(Connection connection) throws SQLException;
    }

    /** Plain SQL as the restricted role, past the application altogether. Always rolled back. */
    private static <T> T restricted(UUID organization, Work<T> work) throws SQLException {
        try (Connection connection = DATABASE.connect()) {
            connection.setAutoCommit(false);
            try (var sql = connection.createStatement()) {
                sql.execute("SET LOCAL ROLE " + ROLE);
            }
            if (organization != null) {
                try (PreparedStatement set = connection.prepareStatement("SELECT set_config('asaa.organization_id', ?, true)")) {
                    set.setString(1, organization.toString());
                    set.execute();
                }
            }
            try {
                return work.in(connection);
            } finally {
                connection.rollback();
            }
        }
    }

    private static long count(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getLong(1);
        }
    }

    /** Rows changed; 0 also when the statement is refused. */
    private static int changed(UUID organization, String sql) throws SQLException {
        return restricted(organization, connection -> {
            try (var statement = connection.createStatement()) {
                return statement.executeUpdate(sql);
            } catch (SQLException e) {
                assertThat(e.getSQLState()).as(e.getMessage()).isEqualTo(REFUSED);
                return 0;
            }
        });
    }

    private static List<String> tablesWithoutPolicy() {
        return OWNER.queryForList("""
            SELECT c.relname FROM pg_class c WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r', 'p')
               AND NOT (c.relrowsecurity AND EXISTS (SELECT 1 FROM pg_policy p WHERE p.polrelid = c.oid))""", String.class);
    }

    /** Fails when a migration adds a table and nobody decided about it: a policy, or a reason in LEFT_OUT. */
    @Test
    void everyTableHasAPolicyOrAReason() {
        assertThat(tablesWithoutPolicy()).containsExactlyInAnyOrderElementsOf(RowSecurity.LEFT_OUT.keySet());
        assertThat(new TreeSet<>(OWNER.queryForList("SELECT relname FROM pg_class WHERE relrowsecurity AND relnamespace = 'public'::regnamespace",
            String.class))).isEqualTo(new TreeSet<>(RowSecurity.GRANTS.keySet()));
        // A table left out must really hold no organization's rows.
        assertThat(OWNER.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema = 'public' "
            + "AND column_name = 'organization_id'", String.class)).doesNotContainAnyElementsOf(RowSecurity.LEFT_OUT.keySet());

        OWNER.execute("CREATE TABLE forgotten (organization_id UUID)");
        try {
            assertThat(tablesWithoutPolicy()).contains("forgotten");
            assertThatThrownBy(() -> restricted(mine, c -> count(c, "SELECT count(*) FROM forgotten")))
                .hasMessageContaining("permission denied");
        } finally {
            OWNER.execute("DROP TABLE forgotten");
        }
    }

    @ParameterizedTest
    @MethodSource("tables")
    void readsOnlyItsOwnRows(String table) throws SQLException {
        String owner = Organizations.owner(table);
        assertThat(OWNER.queryForObject("SELECT count(*) FROM " + table + " WHERE " + owner + " = ?", Long.class, theirs))
            .as("test data for " + table).isPositive();
        assertThat(RowSecurityIT.<Long>restricted(mine, c -> count(c, "SELECT count(*) FROM " + table))).isPositive()
            .isEqualTo(OWNER.queryForObject("SELECT count(*) FROM " + table + " WHERE " + owner + " = ?", Long.class, mine));
        assertThat(RowSecurityIT.<Long>restricted(mine, c -> count(c, "SELECT count(*) FROM " + table + " WHERE " + owner + " = '" + theirs + "'"))).isZero();
    }

    @ParameterizedTest
    @MethodSource("tables")
    void withoutAnOrganizationThereAreNoRows(String table) throws SQLException {
        assertThat(RowSecurityIT.<Long>restricted(null, c -> count(c, "SELECT count(*) FROM " + table))).isZero();
        assertInsertRefused(null, table, mine);
    }

    @ParameterizedTest
    @MethodSource("tables")
    void cannotWriteAnotherOrganizationsRows(String table) throws SQLException {
        String owner = Organizations.owner(table);
        String column = switch (table) {
            case "organization" -> "id";
            case "audit_chain" -> "chain_id";
            case "storage_object_content" -> "object_id";
            default -> "organization_id";
        };
        String before = contents(table);
        assertThat(changed(mine, "UPDATE " + table + " SET " + column + " = " + column + " WHERE " + owner + " = '" + theirs + "'")).isZero();
        assertThat(changed(mine, "DELETE FROM " + table + " WHERE " + owner + " = '" + theirs + "'")).isZero();
        assertInsertRefused(mine, table, theirs);
        if (column.equals("organization_id")) { // handing its own row to somebody else
            assertThat(changed(mine, "UPDATE " + table + " SET organization_id = '" + theirs + "'")).isZero();
        }
        assertThat(contents(table)).isEqualTo(before);
    }

    private static String contents(String table) {
        return OWNER.queryForObject("SELECT md5(string_agg(t::text, '|' ORDER BY t::text)) FROM " + table + " t", String.class);
    }

    private static void assertInsertRefused(UUID as, String table, UUID owner) throws SQLException {
        String row = OWNER.queryForObject("SELECT to_jsonb(t)::text FROM " + table + " t WHERE " + Organizations.owner(table)
            + " = ? LIMIT 1", String.class, owner);
        restricted(as, connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO " + table + " SELECT * FROM jsonb_populate_record(NULL::" + table + ", ?::jsonb)")) {
                insert.setString(1, row);
                assertThatThrownBy(insert::executeUpdate).isInstanceOfSatisfying(SQLException.class,
                    e -> assertThat(e.getSQLState()).as(e.getMessage()).isEqualTo(REFUSED));
            }
            return null;
        });
    }

    @Test
    void aPersonSeesOwnMembershipsAndInvitationsOnly() {
        UUID me = Organizations.ownerOf(OWNER, mine);
        OWNER.update("UPDATE organization_invitation SET email = ? WHERE organization_id = ?", me + "@example.test", theirs);
        transaction.executeWithoutResult(status -> {
            rowSecurity.enterPerson(me);
            assertThat(application.queryForList("SELECT organization_id FROM organization_membership", UUID.class)).containsExactly(mine);
            assertThat(application.queryForList("SELECT organization_id FROM organization_invitation", UUID.class)).containsExactly(theirs);
            assertThat(application.queryForList("SELECT id FROM organization", UUID.class)).containsExactlyInAnyOrder(mine, theirs);
            assertThat(application.queryForObject("SELECT count(*) FROM project", Long.class)).isZero();
            assertThat(application.update("UPDATE organization SET name = 'taken over'")).isZero();
            assertThat(application.update("UPDATE organization_membership SET role = 'OWNER'")).isZero();
        });
    }

    /** The mistakes this layer is for, made with the application's own beans. */
    @Test
    void aForgottenCheckOrFilterFindsNothingForeign() {
        // No access check: no organization.
        assertThat(transaction.<Long>execute(s -> application.queryForObject("SELECT count(*) FROM project", Long.class))).isZero();
        // A query without its organization.
        transaction.executeWithoutResult(status -> {
            rowSecurity.enter(mine);
            assertThat(application.queryForList("SELECT organization_id FROM project", UUID.class)).containsExactly(mine);
            assertThat(application.update("UPDATE project SET name = 'x'")).isEqualTo(1);
            assertThat(rowSecurity.platform(PlatformPath.OPERATION_METRICS,
                () -> application.queryForObject("SELECT count(*) FROM project", Long.class))).isGreaterThan(1);
            assertThat(application.queryForList("SELECT organization_id FROM project", UUID.class)).containsExactly(mine);
            rowSecurity.leave();
            assertThat(application.queryForObject("SELECT count(*) FROM project", Long.class)).isZero();
        });
        // No transaction, so nothing could be set: refused rather than run as the owner.
        assertThatThrownBy(() -> application.queryForObject("SELECT count(*) FROM project", Long.class))
            .hasStackTraceContaining("outside a transaction");
        assertThatThrownBy(() -> rowSecurity.enter(mine)).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @EnumSource(PlatformPath.class)
    void aFailureOnAPlatformPathDoesNotLeaveItOpen(PlatformPath path) {
        transaction.executeWithoutResult(status -> {
            rowSecurity.enter(mine);
            assertThatThrownBy(() -> rowSecurity.platform(path, () -> {
                throw new IllegalArgumentException("x");
            })).isInstanceOf(IllegalArgumentException.class);
            assertThat(application.queryForList("SELECT organization_id FROM project", UUID.class)).containsExactly(mine);
        });
    }

    /** One physical connection, used in turn by both organizations, often enough for a server-side prepared statement. */
    @Test
    void nothingStaysOnAPooledConnection() throws SQLException {
        try (HikariDataSource pool = new HikariDataSource()) {
            pool.setJdbcUrl(DATABASE.url());
            pool.setUsername(DATABASE.user());
            pool.setPassword(DATABASE.password());
            pool.setMaximumPoolSize(1);
            RowSecurityDataSource source = new RowSecurityDataSource(pool);
            source.enforce(ROLE);
            String session = null;
            for (int i = 0; i < 30; i++) {
                UUID organization = i % 3 == 0 ? mine : i % 3 == 1 ? theirs : null;
                try (Connection connection = source.getConnection()) {
                    connection.setAutoCommit(false);
                    ((ScopedConnection) connection).scope(organization == null ? Scope.NOTHING : Scope.organization(organization));
                    assertThat(visible(connection)).isEqualTo(organization == null ? List.of() : List.of(organization));
                    if (i % 2 == 0) {
                        connection.commit();
                    } else {
                        connection.rollback();
                    }
                    assertThat(visible(connection)).as("same checkout, next transaction").isEmpty();
                    connection.rollback();
                }
                try (Connection raw = pool.getConnection(); var sql = raw.createStatement(); ResultSet left = sql.executeQuery(
                        "SELECT current_user = session_user, coalesce(current_setting('asaa.organization_id', true), ''), pg_backend_pid()")) {
                    left.next();
                    assertThat(left.getBoolean(1)).isTrue();
                    assertThat(left.getString(2)).isEmpty();
                    assertThat(session == null || session.equals(left.getString(3))).as("same connection").isTrue();
                    session = left.getString(3);
                }
            }
        }
    }

    private static List<UUID> visible(Connection connection) throws SQLException {
        List<UUID> found = new ArrayList<>();
        try (PreparedStatement query = connection.prepareStatement("SELECT organization_id FROM project"); ResultSet rows = query.executeQuery()) {
            while (rows.next()) {
                found.add(rows.getObject(1, UUID.class));
            }
        }
        return found;
    }

    @Test
    void rollingBackToASavepointKeepsTheOrganization() throws SQLException {
        try (HikariDataSource pool = new HikariDataSource()) {
            pool.setJdbcUrl(DATABASE.url());
            pool.setUsername(DATABASE.user());
            pool.setPassword(DATABASE.password());
            RowSecurityDataSource source = new RowSecurityDataSource(pool);
            source.enforce(ROLE);
            try (Connection connection = source.getConnection()) {
                connection.setAutoCommit(false);
                Savepoint start = connection.setSavepoint();
                ((ScopedConnection) connection).scope(Scope.organization(mine));
                assertThat(visible(connection)).containsExactly(mine);
                connection.rollback(start); // PostgreSQL forgets the role and the organization here
                assertThat(visible(connection)).containsExactly(mine);
                connection.rollback();
            }
        }
    }

    /** Two organizations at the same time over the same pool, with the worker creating what they ask for. */
    @Test
    void concurrentRequestsOfTwoOrganizationsStayApart() throws Exception {
        ApiTestSupport api = new ApiTestSupport(mvc);
        List<Callable<Void>> clients = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            var owner = person(unique("owner"));
            var outsider = person(unique("outsider"));
            String org = api.createOrg(owner);
            String project = api.createProject(owner, org);
            String bucket = api.createActive(owner, org, project, "{\"type\":\"storage.bucket\",\"name\":\"" + unique("b") + "\",\"spec\":{}}");
            assertThat(OWNER.queryForList("SELECT organization_id FROM usage_event WHERE resource_id = ?::uuid", String.class, bucket))
                .as("metered by the worker in the right organization").containsExactly(org);
            assertThat(OWNER.queryForList("SELECT organization_id FROM storage_bucket WHERE resource_id = ?::uuid", String.class, bucket))
                .containsExactly(org);
            for (int client = 0; client < 4; client++) {
                clients.add(() -> {
                    for (int n = 0; n < 15; n++) {
                        String listed = body(mvc.perform(get(resources(org, project)).with(owner)).andExpect(status().isOk()));
                        assertThat(JsonPath.<List<String>>read(listed, "$[*].id")).containsExactly(bucket);
                        mvc.perform(get("/api/v1/organizations").with(owner)).andExpect(status().isOk())
                            .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(org));
                        mvc.perform(get(resources(org, project)).with(outsider)).andExpect(status().isNotFound());
                    }
                    return null;
                });
            }
        }
        try (var threads = Executors.newFixedThreadPool(clients.size())) {
            for (Future<Void> client : threads.invokeAll(clients)) {
                client.get();
            }
        }
    }

    @Test
    void theStatusSaysThatItIsActive() throws Exception {
        assertThat(rowSecurity.state().active()).isTrue();
        mvc.perform(get("/api/v1/platform/overview")).andExpect(status().isOk())
            .andExpect(jsonPath("$.services[?(@.id=='identity')].checks[?(@.name=='Row-level security between organizations')].passed").value(true));
    }
}
