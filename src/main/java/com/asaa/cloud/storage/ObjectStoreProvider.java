package com.asaa.cloud.storage;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.asaa.cloud.provisioning.OperationKind;
import com.asaa.cloud.provisioning.ProviderAdapter;
import com.asaa.cloud.provisioning.ResourceCatalog;
import com.asaa.cloud.rowsecurity.RowSecurity;

/**
 * Provider of {@code storage.bucket} resources (PRV-01 adapter): buckets are created through the provisioning API like
 * every other resource (quotas, policy, approvals, idempotency, audit, metering), and this adapter records them in
 * storage_bucket so objects can be stored in them. It is a real provider ({@code simulated: false}) as long as the
 * active {@link StorageBackend} is implemented and configured; otherwise it offers no type at all.
 */
@Component
@ConditionalOnProperty(name = "asaa.cloud.storage.object-store.enabled", havingValue = "true", matchIfMissing = true)
class ObjectStoreProvider implements ProviderAdapter {

    static final String ID = "object-store";

    private final JdbcClient jdbc;
    private final StorageBackend backend;
    private final RowSecurity rowSecurity;
    private final TransactionTemplate transaction;

    ObjectStoreProvider(JdbcClient jdbc, StorageBackend backend, RowSecurity rowSecurity, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.backend = backend;
        this.rowSecurity = rowSecurity;
        this.transaction = transaction;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "ASAA object store (" + backend.displayName() + ")";
    }

    @Override
    public boolean simulated() {
        return false;
    }

    @Override
    public Set<String> supportedTypes() {
        StorageBackend.Readiness readiness = backend.readiness();
        return readiness.implemented() && readiness.configured() ? Set.of(ResourceCatalog.STORAGE_BUCKET) : Set.of();
    }

    /** Idempotent per resource id: a repeated call finds the bucket row already there. */
    @Override
    public Outcome provision(Request request) {
        if (!ResourceCatalog.STORAGE_BUCKET.equals(request.type())) {
            return Outcome.failed("The object store only provides " + ResourceCatalog.STORAGE_BUCKET);
        }
        Map<String, Object> spec = request.spec();
        transaction.executeWithoutResult(status -> {
            rowSecurity.enter(request.organizationId());
            insert(request, spec);
        });
        return Outcome.ok(request.resourceId().toString());
    }

    private void insert(Request request, Map<String, Object> spec) {
        jdbc.sql("""
                INSERT INTO storage_bucket (resource_id, organization_id, project_id, name, read_role, write_role, created_at)
                VALUES (:id, :org, :project, :name, :read, :write, :now)
                ON CONFLICT (resource_id) DO NOTHING
                """)
            .param("id", request.resourceId())
            .param("org", request.organizationId())
            .param("project", request.projectId())
            .param("name", request.name())
            .param("read", String.valueOf(spec.getOrDefault("readRole", "VIEWER")))
            .param("write", String.valueOf(spec.getOrDefault("writeRole", "MEMBER")))
            .param("now", java.sql.Timestamp.from(Instant.now()))
            .update();
    }

    /** Removes the bucket row; deletion is only queued for empty buckets ({@link #deletionBlocker}). */
    @Override
    public Outcome deprovision(Request request, String providerResourceId) {
        UUID bucketId = UUID.fromString(providerResourceId);
        transaction.executeWithoutResult(status -> {
            rowSecurity.enter(request.organizationId());
            jdbc.sql("DELETE FROM storage_bucket WHERE resource_id = :id").param("id", bucketId).update();
        });
        return Outcome.ok(providerResourceId);
    }

    @Override
    public Outcome deprovision(String providerResourceId, String type) {
        throw new UnsupportedOperationException("A bucket is removed within its organization: pass the request");
    }

    @Override
    public Outcome power(String providerResourceId, String type, OperationKind action) {
        return Outcome.failed("Buckets have no power state");
    }

    /**
     * Never deletes data a person did not delete: a bucket that still holds objects cannot be deleted. The resource
     * row is locked first, so an upload that runs at the same time either finishes before this count or sees the
     * bucket DELETING and is refused.
     */
    @Override
    public String deletionBlocker(UUID resourceId, String type) {
        jdbc.sql("SELECT id FROM cloud_resource WHERE id = :id FOR UPDATE").param("id", resourceId).query(UUID.class).optional();
        long objects = jdbc.sql("SELECT count(*) FROM storage_object WHERE bucket_id = :id")
            .param("id", resourceId).query(Long.class).single();
        return objects == 0 ? null
            : "The bucket still holds " + objects + " object" + (objects == 1 ? "" : "s") + "; delete them first";
    }
}
