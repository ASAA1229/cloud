package com.asaa.cloud.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import com.asaa.cloud.PostgresSupport;

/** Upgrades of a database that already holds data to V10, and what Flyway does when V9 arrives after V10. */
class AuditMigrationIT {

    private static final UUID USER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID ORG = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final String NIL = "00000000-0000-0000-0000-000000000000";

    private PostgresSupport.Database database;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        database = PostgresSupport.createDatabase();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(database.url(), database.user(), database.password()));
    }

    private Flyway flyway(String location, String target) {
        return Flyway.configure().dataSource(database.url(), database.user(), database.password())
            .locations(location).target(target).load();
    }

    private void seedAtV8() {
        flyway("classpath:db/migration", "8").migrate();
        jdbc.update("INSERT INTO app_user (id, issuer, subject, created_at, last_seen_at) VALUES (?, 'i', 's', now(), now())", USER);
        for (int i = 0; i < 7; i++) { // more than the limit per person
            jdbc.update("INSERT INTO organization (id, slug, name, created_at, created_by) VALUES (?, ?, 'x', now(), ?)",
                i == 0 ? ORG : UUID.randomUUID(), "org-" + i, USER);
        }
        // Ids and times deliberately in different order; some events without an organization.
        jdbc.update("""
            INSERT INTO audit_event (occurred_at, actor_user_id, organization_id, action, target_id, outcome, detail)
            SELECT now() - i * interval '1 second', ?, CASE WHEN i % 4 = 0 THEN NULL ELSE ?::uuid END, 'old.' || i, 'ü"' || i,
                   CASE WHEN i % 5 = 0 THEN 'DENIED' ELSE 'SUCCESS' END, NULL
            FROM generate_series(1, 40) i""", USER, ORG);
    }

    private String contents() {
        return jdbc.queryForObject("SELECT md5(string_agg(concat_ws('|', id, extract(epoch FROM occurred_at), actor_user_id, "
            + "organization_id, action, target_id, outcome, detail), E'\\n' ORDER BY id)) FROM audit_event", String.class);
    }

    private Map<String, Object> verify(Object chain) {
        return jdbc.queryForMap("SELECT * FROM audit_chain_verify(?::uuid)", chain);
    }

    @Test
    void existingEventsAreKeptAndChainedWhenUpgradingFromV8() {
        seedAtV8();
        String before = contents();
        assertThat(flyway("classpath:db/migration", "latest").migrate().migrationsExecuted).isGreaterThanOrEqualTo(2);

        assertThat(contents()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM organization WHERE created_by = ?", Integer.class, USER)).isEqualTo(7);
        assertThat(verify(ORG)).containsEntry("events", 30L).containsEntry("adopted", 30L).containsEntry("problem", null);
        assertThat(verify(NIL)).containsEntry("events", 10L).containsEntry("adopted", 10L).containsEntry("problem", null);

        // The previous application version, still running during a deployment, does not know the new columns.
        jdbc.update("INSERT INTO audit_event (occurred_at, organization_id, action, outcome) VALUES (now(), ?, 'new', 'SUCCESS')", ORG);
        assertThat(verify(ORG)).containsEntry("events", 31L).containsEntry("adopted", 30L).containsEntry("last_seq", 31L)
            .containsEntry("problem", null);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM audit_event WHERE action LIKE 'old.%'"))
            .hasStackTraceContaining("the audit log is append-only");
    }

    /** Why V9 has to be released before (or with) V10: Flyway refuses a lower version that shows up later. */
    @Test
    void flywayRefusesV9AfterV10(@TempDir Path withoutV9) throws Exception {
        try (var files = Files.list(Path.of("src/main/resources/db/migration"))) {
            for (Path file : files.toList()) {
                if (!file.getFileName().toString().startsWith("V9__")) {
                    Files.copy(file, withoutV9.resolve(file.getFileName().toString()));
                }
            }
        }
        seedAtV8();
        // V10 does not depend on V9 ...
        flyway("filesystem:" + withoutV9, "10").migrate();
        assertThat(verify(ORG)).containsEntry("problem", null);
        // ... but the application could no longer start once V9 is added.
        assertThatThrownBy(() -> flyway("classpath:db/migration", "latest").migrate()).isInstanceOf(FlywayException.class)
            .hasMessageContaining("Detected resolved migration not applied to database: 9");
    }
}
