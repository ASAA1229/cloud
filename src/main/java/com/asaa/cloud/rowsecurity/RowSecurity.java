package com.asaa.cloud.rowsecurity;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.asaa.cloud.rowsecurity.RowSecurityDataSource.Scope;
import com.asaa.cloud.rowsecurity.RowSecurityDataSource.ScopedConnection;

import jakarta.persistence.EntityManager;

/**
 * PostgreSQL row-level security (TEN-03), the second layer behind {@code TenantAccess}: a query that forgets its
 * organization, or a request that skips the access check, gets no rows instead of somebody else's.
 *
 * <p>The application signs in as the user that owns the tables, whom PostgreSQL exempts (on Neon that user may also
 * have BYPASSRLS, which not even FORCE ROW LEVEL SECURITY overrides). So every transaction gives those rights up and
 * runs as a restricted role (asaa_cloud_tenant), one that cannot sign in, owns nothing and is bound by the policies of
 * the V12 migration. It is set up here at startup. If the database refuses, the application works as it did before, and
 * {@link #state} says that the protection is not active.
 *
 * <p>This guards against mistakes in the application, not against somebody who can run SQL of their own or knows the
 * database password: they can switch back to the owner.
 */
@Service
public class RowSecurity implements SmartInitializingSingleton {

    /**
     * Tables behind a policy, and the least the application needs on them. Limits are set by an operator, chain ends by
     * a trigger, and audit events and usage are only ever added.
     */
    static final Map<String, String> GRANTS = Map.ofEntries(
        Map.entry("organization", "SELECT, INSERT, UPDATE"),
        Map.entry("organization_membership", "SELECT, INSERT, UPDATE, DELETE"),
        Map.entry("organization_invitation", "SELECT, INSERT, UPDATE"),
        Map.entry("organization_quota", "SELECT"),
        Map.entry("project", "SELECT, INSERT, UPDATE"),
        Map.entry("cloud_resource", "SELECT, INSERT, UPDATE"),
        Map.entry("idempotency_record", "SELECT, INSERT"),
        Map.entry("resource_operation", "SELECT, INSERT, UPDATE"),
        Map.entry("provisioning_policy", "SELECT, INSERT, UPDATE"),
        Map.entry("approval_request", "SELECT, INSERT, UPDATE"),
        Map.entry("service_account", "SELECT, INSERT, UPDATE"),
        Map.entry("api_key", "SELECT, INSERT, UPDATE"),
        Map.entry("usage_event", "SELECT, INSERT"),
        Map.entry("storage_bucket", "SELECT, INSERT, DELETE"),
        Map.entry("storage_object", "SELECT, INSERT, UPDATE, DELETE"),
        Map.entry("storage_object_content", "SELECT, INSERT, UPDATE, DELETE"),
        Map.entry("audit_event", "SELECT, INSERT"),
        Map.entry("audit_chain", "SELECT"));

    /** Tables deliberately without a policy, with the reason. */
    static final Map<String, String> LEFT_OUT = Map.of(
        "app_user", "one row per person, not per organization: the same person can belong to several, and is looked up at "
            + "sign-in before any organization is known",
        "flyway_schema_history", "names of the migrations that ran; the restricted role has no access to it at all");

    private static final List<String> SEQUENCES = List.of("audit_event_id_seq", "usage_event_id_seq");
    private static final Logger log = LoggerFactory.getLogger(RowSecurity.class);

    public enum Mode {
        /** Use it when the database allows it. */
        AUTO,
        /** Refuse to start without it. */
        REQUIRED,
        /** Do not use it: the way back without a new deployment. */
        OFF
    }

    /** {@code detail} is public: it names no table, role or host. */
    public record State(boolean active, String detail) {
    }

    private final DataSource dataSource;
    private final EntityManager entities;
    private final TransactionTemplate transaction;
    private final Mode mode;
    private final String role;
    private volatile State state = new State(false, "Not active: not checked yet");

    RowSecurity(DataSource dataSource, EntityManager entities, PlatformTransactionManager transactions,
                @Value("${asaa.cloud.row-security.mode:auto}") String mode,
                @Value("${asaa.cloud.row-security.role:asaa_cloud_tenant}") String role) {
        if (!role.matches("[a-z_][a-z0-9_]{0,62}")) {
            throw new IllegalStateException("asaa.cloud.row-security.role must be a plain lower-case name");
        }
        this.dataSource = dataSource;
        this.entities = entities;
        this.transaction = new TransactionTemplate(transactions);
        this.role = role;
        this.mode = Mode.valueOf(mode.strip().toUpperCase(Locale.ROOT));
    }

    public State state() {
        return state;
    }

    /** For the rest of this transaction: this organization's rows only. Call it once the caller's right to them is known. */
    public void enter(UUID organizationId) {
        scope(Scope.organization(organizationId));
    }

    /** For the rest of this transaction: this person's own memberships and invitations, and the organizations of both. */
    public void enterPerson(UUID userId) {
        scope(Scope.person(userId));
    }

    /** For the rest of this transaction: nothing that belongs to an organization. */
    public void leave() {
        scope(Scope.NOTHING);
    }

    /**
     * Runs {@code work} without row-level security, in the current transaction or one of its own; afterwards the
     * transaction sees what it saw before. Keep {@code work} to the one query the path is for.
     */
    public <T> T platform(PlatformPath path, Supplier<T> work) {
        java.util.Objects.requireNonNull(path);
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            return transaction.execute(status -> platform(path, work));
        }
        ScopedConnection connection = connection();
        if (connection == null) {
            return work.get();
        }
        Scope before = connection.scope();
        scope(Scope.PLATFORM);
        try {
            T result = work.get();
            entities.flush();
            return result;
        } finally {
            connection.scope(before);
        }
    }

    private void scope(Scope scope) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("An organization is set per transaction, and there is none");
        }
        ScopedConnection connection = connection();
        if (connection != null && !connection.scope().equals(scope)) {
            entities.flush(); // changes made so far belong to what was visible so far
            connection.scope(scope);
        }
    }

    /** The transaction's connection, or null when row-level security is not in use. */
    private ScopedConnection connection() {
        Connection connection = DataSourceUtils.getConnection(dataSource);
        DataSourceUtils.releaseConnection(connection, dataSource); // stays open: it belongs to the transaction
        return connection instanceof ScopedConnection scoped ? scoped : null;
    }

    /** After the migrations and Hibernate's schema check, before the web server and the schedulers start. */
    @Override
    public void afterSingletonsInstantiated() {
        state = mode == Mode.OFF ? new State(false, "Not active: switched off by ASAA_CLOUD_ROW_SECURITY. The application's "
            + "own checks still separate organizations") : setUp();
        if (state.active()) {
            ((RowSecurityDataSource) dataSource).enforce(role);
            log.info("Row-level security is active");
        } else if (mode == Mode.REQUIRED) {
            throw new IllegalStateException("Row-level security is required (ASAA_CLOUD_ROW_SECURITY) but not possible; see the log");
        } else {
            log.warn("Row-level security is NOT active; the application's own checks still separate organizations. {}", state.detail());
        }
    }

    private State setUp() {
        SQLException failure = null;
        for (int attempt = 0; attempt < 2; attempt++) { // another instance may be doing the same right now
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    prepare(connection);
                    connection.commit();
                    List<String> problems = problems(connection);
                    if (problems.isEmpty()) {
                        return new State(true, "PostgreSQL itself separates the rows of organizations, in addition to the "
                            + "application's own checks");
                    }
                    log.warn("Row-level security cannot be used: {}", String.join("; ", problems));
                    return new State(false, "Not active: not every table is ready for it. The application's own checks still "
                        + "separate organizations");
                } finally {
                    connection.rollback();
                }
            } catch (SQLException e) {
                failure = e;
            }
        }
        log.warn("The restricted database role {} could not be set up: {}", role, failure.getMessage());
        return new State(false, "Not active: the database did not let the application set up its restricted role. The "
            + "application's own checks still separate organizations");
    }

    /** Creates what is missing and changes nothing else, so it also repairs a database restored without its grants. */
    private void prepare(Connection connection) throws SQLException {
        try (Statement sql = connection.createStatement()) {
            sql.execute("SET LOCAL lock_timeout = '10s'");
            if (!yes(connection, "SELECT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = ?)", role)) {
                sql.execute("CREATE ROLE " + role + " NOLOGIN");
            }
            // From PostgreSQL 16 on, being a member and being allowed to switch to the role are two things.
            String right = connection.getMetaData().getDatabaseMajorVersion() >= 16 ? "SET" : "MEMBER";
            if (!yes(connection, "SELECT pg_has_role(current_user, ?::name, '" + right + "')", role)) {
                sql.execute("GRANT " + role + " TO CURRENT_USER");
            }
            if (!yes(connection, "SELECT has_schema_privilege(?::name, current_schema(), 'USAGE')", role)) {
                sql.execute("DO $$ BEGIN EXECUTE format('GRANT USAGE ON SCHEMA %I TO " + role + "', current_schema()); END $$");
            }
            for (Map.Entry<String, String> grant : grants().entrySet()) {
                if (!hasAll(connection, grant.getKey(), grant.getValue())) {
                    sql.execute("GRANT " + grant.getValue() + " ON " + grant.getKey() + " TO " + role);
                }
            }
            for (String sequence : SEQUENCES) {
                if (!yes(connection, "SELECT has_sequence_privilege(?::name, '" + sequence + "', 'USAGE')", role)) {
                    sql.execute("GRANT USAGE ON SEQUENCE " + sequence + " TO " + role);
                }
            }
        }
    }

    private static Map<String, String> grants() {
        Map<String, String> all = new java.util.TreeMap<>(GRANTS);
        all.put("app_user", "SELECT, INSERT, UPDATE");
        return all;
    }

    /** Tries it out instead of trusting the setup: switches to the role and asks PostgreSQL table by table. */
    private List<String> problems(Connection connection) throws SQLException {
        List<String> problems = new ArrayList<>();
        try (Statement sql = connection.createStatement()) {
            sql.execute("SET LOCAL ROLE " + role);
        }
        // A table this version does not know is out of the role's reach: it was never granted.
        for (String table : GRANTS.keySet()) {
            if (!yes(connection, "SELECT row_security_active(?::regclass)", table)) {
                problems.add("no row-level security on " + table);
            }
        }
        for (Map.Entry<String, String> grant : grants().entrySet()) {
            if (!hasAll(connection, grant.getKey(), grant.getValue())) {
                problems.add("missing rights on " + grant.getKey());
            }
        }
        return problems;
    }

    /** has_table_privilege with a list answers whether ANY of them is held, so ask one by one. */
    private boolean hasAll(Connection connection, String table, String privileges) throws SQLException {
        for (String privilege : privileges.split(", ")) {
            if (!yes(connection, "SELECT has_table_privilege(?::name, '" + table + "', '" + privilege + "')", role)) {
                return false;
            }
        }
        return true;
    }

    private static boolean yes(Connection connection, String question, String parameter) throws SQLException {
        try (PreparedStatement ask = connection.prepareStatement(question)) {
            ask.setString(1, parameter);
            try (ResultSet answer = ask.executeQuery()) {
                return answer.next() && answer.getBoolean(1);
            }
        }
    }
}
