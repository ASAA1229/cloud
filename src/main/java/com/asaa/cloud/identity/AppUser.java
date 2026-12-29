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

    /**
     * Issuer of the app_user rows that represent service accounts (IAM-10). No OIDC provider can mint tokens for it:
     * the JWT decoder only accepts the configured issuer, and these identities authenticate with API keys only.
     */
    public static final String SERVICE_ACCOUNT_ISSUER = "urn:asaa-cloud:service-account";

    @Id
    private UUID id;
    @Column(nullable = false)
    private String issuer;
    @Column(nullable = false)
    private String subject;
    private String email;
    @Column(name = "verified_email")
    private String verifiedEmail;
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

    /** Lower case; null unless the identity provider said the address is verified. */
    public String getVerifiedEmail() {
        return verifiedEmail;
    }

    public boolean hasVerifiedEmail() {
        return verifiedEmail != null && verifiedEmail.equalsIgnoreCase(email);
    }

    public String getDisplayName() {
        return displayName;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    /** True for a service account's identity (IAM-10), false for a person signed in through the OIDC provider. */
    public boolean isServiceAccount() {
        return SERVICE_ACCOUNT_ISSUER.equals(issuer);
    }
}
