package com.asaa.cloud.identity;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A person known to ASAA Cloud, identified by the (issuer, subject) pair from their OIDC token. */
@Entity
@Table(name = "app_user")
public class AppUser {

    @Id
    private UUID id;
    @Column(nullable = false)
    private String issuer;
    @Column(nullable = false)
    private String subject;
    private String email;
    @Column(name = "display_name")
    private String displayName;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "last_seen_at", nullable = false)
    private Instant lastSeenAt;

    protected AppUser() {
    }

    public UUID getId() {
        return id;
    }

    public String getIssuer() {
        return issuer;
    }

    public String getSubject() {
        return subject;
    }

    public String getEmail() {
        return email;
    }

    public String getDisplayName() {
        return displayName;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
