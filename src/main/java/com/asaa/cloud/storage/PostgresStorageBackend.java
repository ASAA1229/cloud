package com.asaa.cloud.storage;

import java.time.Instant;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.asaa.cloud.web.ApiExceptions;

/**
 * Default backend: object bytes in the application's own PostgreSQL database (table storage_object_content), so they
 * are persistent wherever the database is (for the hosted preview: Neon). Writes join the caller's transaction, so
 * metadata and bytes are committed together or not at all. Suited to small objects; limits are in {@link StorageSettings}.
 */
@Component
@ConditionalOnProperty(name = "asaa.cloud.storage.backend", havingValue = "postgresql", matchIfMissing = true)
class PostgresStorageBackend implements StorageBackend {

    static final String ID = "postgresql";
    private static final long HEALTH_TTL_SECONDS = 15;

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private volatile Instant checkedAt = Instant.EPOCH;
    private volatile Readiness last;

    PostgresStorageBackend(JdbcClient jdbc, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.transaction = transaction;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "PostgreSQL (the application database)";
    }

    @Override
    public boolean persistent() {
        return true;
    }

    /** Cached briefly: the public platform overview must not become a database load generator. */
    @Override
    public Readiness readiness() {
        Instant now = Instant.now();
        Readiness cached = last;
        if (cached != null && now.isBefore(checkedAt.plusSeconds(HEALTH_TTL_SECONDS))) {
            return cached;
        }
        Readiness result;
        try {
            transaction.execute(status -> // no organization, so it finds no rows; that the table answers is enough
                jdbc.sql("SELECT count(*) FROM (SELECT 1 FROM storage_object_content LIMIT 1) probe").query(Long.class).single());
            result = new Readiness(true, true, true, "Object tables reachable in the application database");
        } catch (RuntimeException e) {
            result = new Readiness(true, true, false, "Object tables could not be read");
        }
        last = result;
        checkedAt = now;
        return result;
    }

    @Override
    public void write(UUID objectId, byte[] content) {
        jdbc.sql("""
                INSERT INTO storage_object_content (object_id, content) VALUES (:id, :content)
                ON CONFLICT (object_id) DO UPDATE SET content = EXCLUDED.content
                """)
            .param("id", objectId).param("content", content).update();
    }

    @Override
    public byte[] read(UUID objectId) {
        return jdbc.sql("SELECT content FROM storage_object_content WHERE object_id = :id")
            .param("id", objectId).query(byte[].class).optional()
            .orElseThrow(() -> new ApiExceptions.NotFound("Object content not found"));
    }

    @Override
    public void delete(UUID objectId) {
        jdbc.sql("DELETE FROM storage_object_content WHERE object_id = :id").param("id", objectId).update();
    }
}
