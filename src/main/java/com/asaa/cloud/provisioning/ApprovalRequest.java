package com.asaa.cloud.provisioning;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A request to create a resource that the organization's policy says needs an approval (RES-06). */
@Entity
@Table(name = "approval_request")
public class ApprovalRequest {

    @Id
    private UUID id;
    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;
    @Column(name = "project_id", nullable = false)
    private UUID projectId;
    @Column(name = "resource_id", nullable = false)
    private UUID resourceId;
    @Column(name = "requested_by", nullable = false)
    private UUID requestedBy;
    @Column(nullable = false)
    private String reasons;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ApprovalState state;
    @Column(name = "decided_by")
    private UUID decidedBy;
    @Column(name = "decided_at")
    private Instant decidedAt;
    @Column(name = "decision_comment")
    private String decisionComment;
    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected ApprovalRequest() {
    }

    ApprovalRequest(CloudResource resource, UUID requestedBy, String reasons, Duration ttl) {
        this.id = UUID.randomUUID();
        this.organizationId = resource.getOrganizationId();
        this.projectId = resource.getProjectId();
        this.resourceId = resource.getId();
        this.requestedBy = requestedBy;
        this.reasons = reasons;
        this.state = ApprovalState.PENDING;
        this.createdAt = Instant.now();
        this.expiresAt = createdAt.plus(ttl);
    }

    void decide(ApprovalState outcome, UUID by, String comment) {
        this.state = outcome;
        this.decidedBy = by;
        this.decidedAt = Instant.now();
        this.decisionComment = comment;
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public UUID getProjectId() { return projectId; }
    public UUID getResourceId() { return resourceId; }
    public UUID getRequestedBy() { return requestedBy; }
    public String getReasons() { return reasons; }
    public ApprovalState getState() { return state; }
    public UUID getDecidedBy() { return decidedBy; }
    public Instant getDecidedAt() { return decidedAt; }
    public String getDecisionComment() { return decisionComment; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getCreatedAt() { return createdAt; }
}
