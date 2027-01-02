package com.asaa.cloud;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Database for integration tests. Default: a disposable Testcontainers PostgreSQL 16 (needs Docker), shared by
 * all test classes in the JVM. If ASAA_TEST_DATABASE_URL is set, that database is used instead (with
 * ASAA_TEST_DATABASE_USER / ASAA_TEST_DATABASE_PASSWORD), for machines without a working Docker engine.
 * Tests create uniquely named data, so a reused external database is fine.
 *
 * Spring keeps every distinct test context, and its connection pool of 10, alive for the whole run; eleven contexts
 * exhausted PostgreSQL's default of 100 connections ("sorry, too many clients already"), so the container allows 300.
 * The pools are not made smaller: one request can need two connections at once (audit writes use REQUIRES_NEW), so
 * ProvisioningIT's concurrent creates deadlock on a pool smaller than their concurrency.
 */
public final class PostgresSupport {

    private static PostgreSQLContainer container;

    private PostgresSupport() {
    }

    public record Database(String url, String user, String password) {

        /** For arranging and checking data over all organizations, which the application's own connections refuse. */
        public JdbcTemplate owner() {
            return new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        }

        public void register(DynamicPropertyRegistry registry) {
            registry.add("spring.datasource.url", this::url);
            registry.add("spring.datasource.username", this::user);
            registry.add("spring.datasource.password", this::password);
        }

        public Connection connect() throws SQLException {
            return DriverManager.getConnection(url, user, password);
        }
    }

    public static void register(DynamicPropertyRegistry registry) {
        shared().register(registry);
    }

    /** {@link Database#owner} of the shared database. */
    public static JdbcTemplate owner() {
        return shared().owner();
    }

    private static synchronized Database shared() {
        String external = System.getenv("ASAA_TEST_DATABASE_URL");
        if (external != null && !external.isBlank()) {
            return new Database(external, env("ASAA_TEST_DATABASE_USER", "asaa"), env("ASAA_TEST_DATABASE_PASSWORD", ""));
        }
        if (container == null) {
            container = new PostgreSQLContainer("postgres:16-alpine")
                .withCommand("postgres", "-c", "fsync=off", "-c", "max_connections=300");
            container.start();
        }
        return new Database(container.getJdbcUrl(), container.getUsername(), container.getPassword());
    }

    /**
     * A new, empty database on the same server, for tests that must not share one: they migrate step by step, tamper
     * with data or measure platform-wide totals. The user must be allowed to create databases.
     */
    public static Database createDatabase() {
        Database shared = shared();
        String name = "it_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = shared.connect(); var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot create a test database", e);
        }
        return new Database(shared.url().replaceFirst("(//[^/]+/)[^?]*", "$1" + name), shared.user(), shared.password());
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null ? fallback : value;
    }
}
