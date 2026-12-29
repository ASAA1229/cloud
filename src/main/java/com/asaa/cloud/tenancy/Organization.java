package com.asaa.cloud.tenancy;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A tenant. Every tenant-owned resource belongs to exactly one organization. */
@Entity
@Table(name = "organization")
public class Organization {

    @Id
    private UUID id;
    @Column(nullable = false)
    private String slug;
    @Column(nullable = false)
    private String name;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "created_by", nullable = false)
    private UUID createdBy;

    protected Organization() {
    }

    Organization(String slug, String name, UUID createdBy) {
        this.id = UUID.randomUUID();
        this.slug = slug;
        this.name = name;
        this.createdAt = Instant.now();
        this.createdBy = createdBy;
    }

    public UUID getId() {
        return id;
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
