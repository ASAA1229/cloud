package com.asaa.cloud.provisioning;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * Remembers which resource a client's Idempotency-Key created (RES-04), with a hash of the request,
 * so a retry returns the original result and a different request under the same key is refused.
 */
@Entity
@Table(name = "idempotency_record")
public class IdempotencyRecord {

    @Embeddable
    public record Key(@Column(name = "organization_id") UUID organizationId,
                      @Column(name = "idempotency_key") String idempotencyKey) implements Serializable {
    }

    @EmbeddedId
    private Key key;
    @Column(name = "request_hash", nullable = false)
    private String requestHash;
    @Column(name = "resource_id", nullable = false)
    private UUID resourceId;
    @Column(name = "created_by", nullable = false)
    private UUID createdBy;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected IdempotencyRecord() {
    }

    IdempotencyRecord(UUID organizationId, String idempotencyKey, String requestHash, UUID resourceId, UUID createdBy) {
        this.key = new Key(organizationId, idempotencyKey);
        this.requestHash = requestHash;
        this.resourceId = resourceId;
        this.createdBy = createdBy;
        this.createdAt = Instant.now();
    }

    public String getRequestHash() { return requestHash; }
    public UUID getResourceId() { return resourceId; }
}
