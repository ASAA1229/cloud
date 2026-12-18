package com.asaa.cloud.provisioning;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** The stored policy document of one organization; no row means {@link ProvisioningPolicy#DEFAULT}. */
@Entity
@Table(name = "provisioning_policy")
public class PolicyRecord {

    @Id
    @Column(name = "organization_id")
    private UUID organizationId;
    @Column(nullable = false)
    private String document;
    @Column(name = "updated_by", nullable = false)
    private UUID updatedBy;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected PolicyRecord() {
    }

    PolicyRecord(UUID organizationId, String document, UUID updatedBy) {
        this.organizationId = organizationId;
        update(document, updatedBy);
    }

    void update(String document, UUID updatedBy) {
        this.document = document;
        this.updatedBy = updatedBy;
        this.updatedAt = Instant.now();
    }

    public UUID getOrganizationId() { return organizationId; }
    public String getDocument() { return document; }
    public UUID getUpdatedBy() { return updatedBy; }
    public Instant getUpdatedAt() { return updatedAt; }
}
