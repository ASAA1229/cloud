package com.asaa.cloud;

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

    public static synchronized void register(DynamicPropertyRegistry registry) {
        String external = System.getenv("ASAA_TEST_DATABASE_URL");
        if (external != null && !external.isBlank()) {
            registry.add("spring.datasource.url", () -> external);
            registry.add("spring.datasource.username", () -> env("ASAA_TEST_DATABASE_USER", "asaa"));
            registry.add("spring.datasource.password", () -> env("ASAA_TEST_DATABASE_PASSWORD", ""));
            return;
        }
        if (container == null) {
            container = new PostgreSQLContainer("postgres:16-alpine")
                .withCommand("postgres", "-c", "fsync=off", "-c", "max_connections=300");
            container.start();
        }
        registry.add("spring.datasource.url", container::getJdbcUrl);
        registry.add("spring.datasource.username", container::getUsername);
        registry.add("spring.datasource.password", container::getPassword);
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null ? fallback : value;
    }
}
