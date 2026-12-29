package com.asaa.cloud.tenancy;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A project inside one organization; future cloud resources belong to a project. */
@Entity
@Table(name = "project")
public class Project {

    @Id
    private UUID id;
    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;
    @Column(nullable = false)
    private String slug;
    @Column(nullable = false)
    private String name;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "created_by", nullable = false)
    private UUID createdBy;

    protected Project() {
    }

    Project(UUID organizationId, String slug, String name, UUID createdBy) {
        this.id = UUID.randomUUID();
        this.organizationId = organizationId;
        this.slug = slug;
        this.name = name;
        this.createdAt = Instant.now();
        this.createdBy = createdBy;
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public String getSlug() {
        return slug;
    }

    public String getName() {
        return name;
    }

    void rename(String slug, String name) {
        this.slug = slug;
        this.name = name;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
