package com.asaa.cloud.audit;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** One append-only audit record. The database refuses changes and adds each event to a hash chain (V10 migration). */
@Entity
@Table(name = "audit_event")
public class AuditEvent {

    public enum Outcome { SUCCESS, DENIED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;
    @Column(name = "actor_user_id")
    private UUID actorUserId;
    @Column(name = "organization_id")
    private UUID organizationId;
    @Column(nullable = false)
    private String action;
    @Column(name = "target_type")
    private String targetType;
    @Column(name = "target_id")
    private String targetId;
    @Column(nullable = false)
    private String outcome;
    @Column(name = "request_id")
    private String requestId;
    private String detail;

    protected AuditEvent() {
    }

    AuditEvent(UUID actorUserId, UUID organizationId, String action, String targetType, String targetId,
               Outcome outcome, String requestId, String detail) {
        this.occurredAt = Instant.now();
        this.actorUserId = actorUserId;
        this.organizationId = organizationId;
        this.action = action;
        this.targetType = targetType;
        this.targetId = targetId;
        this.outcome = outcome.name();
        this.requestId = requestId;
        this.detail = detail;
    }

    public Long getId() {
        return id;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public UUID getActorUserId() {
        return actorUserId;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public String getAction() {
        return action;
    }

    public String getTargetType() {
        return targetType;
    }

    public String getTargetId() {
        return targetId;
    }

    public String getOutcome() {
        return outcome;
    }

    public String getRequestId() {
        return requestId;
    }

    public String getDetail() {
        return detail;
    }
}
