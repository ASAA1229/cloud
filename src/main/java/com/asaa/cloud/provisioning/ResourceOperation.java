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

/** One asynchronous provisioning operation on a resource (RES-03). At most one is active per resource. */
@Entity
@Table(name = "resource_operation")
public class ResourceOperation {

    @Id
    private UUID id;
    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;
    @Column(name = "project_id", nullable = false)
    private UUID projectId;
    @Column(name = "resource_id", nullable = false)
    private UUID resourceId;
    @Column(name = "provider_id", nullable = false)
    private String providerId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private OperationKind kind;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private OperationState state;
    @Column(nullable = false)
    private int attempts;
    @Column(name = "max_attempts", nullable = false)
    private int maxAttempts;
    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;
    @Column(name = "lease_until")
    private Instant leaseUntil;
    @Column(name = "deadline_at", nullable = false)
    private Instant deadlineAt;
    @Column(name = "cancel_requested", nullable = false)
    private boolean cancelRequested;
    @Column(name = "last_error")
    private String lastError;
    @Column(name = "waiting_for_capacity", nullable = false)
    private boolean waitingForCapacity;
    @Column(name = "capacity_wait_until")
    private Instant capacityWaitUntil;
    @Column(name = "first_error")
    private String firstError;
    @Column(name = "created_by")
    private UUID createdBy;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Column(name = "started_at")
    private Instant startedAt;
    @Column(name = "finished_at")
    private Instant finishedAt;

    protected ResourceOperation() {
    }

    ResourceOperation(CloudResource resource, OperationKind kind, int maxAttempts, Duration deadline, UUID createdBy) {
        Instant now = Instant.now();
        this.id = UUID.randomUUID();
        this.organizationId = resource.getOrganizationId();
        this.projectId = resource.getProjectId();
        this.resourceId = resource.getId();
        this.providerId = resource.getProviderId();
        this.kind = kind;
        this.state = OperationState.PENDING;
        this.maxAttempts = maxAttempts;
        this.nextAttemptAt = now;
        this.deadlineAt = now.plus(deadline);
        this.createdBy = createdBy;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /** Claimed by a worker: one more attempt, protected by a lease until the call can no longer be running. */
    void start(Instant now, Instant leaseUntil) {
        state = OperationState.RUNNING;
        attempts++;
        this.leaseUntil = leaseUntil;
        if (startedAt == null) {
            startedAt = now;
        }
        updatedAt = now;
    }

    void retryAt(Instant when, String error) {
        state = OperationState.PENDING;
        nextAttemptAt = when;
        leaseUntil = null;
        lastError = error;
        updatedAt = Instant.now();
    }

    /** Remembers the first real failure; "too many requests" is not one. */
    void noteFailure(String error) {
        if (firstError == null) {
            firstError = error;
        }
    }

    /**
     * The provider is still working: ask again later. The attempt is given back, so waiting never uses them up.
     * Work {@code accepted} after a wait for capacity gets the usual time to finish; a call that only ran out of time
     * says nothing about that, so the wait and its end stay as they are.
     */
    void waitUntil(Instant when, String what, Duration deadline, boolean accepted) {
        retryAt(when, !accepted && waitingForCapacity && firstError != null ? firstError : what);
        attempts--;
        if (!accepted) {
            return;
        }
        firstError = null;
        if (waitingForCapacity) {
            waitingForCapacity = false;
            deadlineAt = Instant.now().plus(deadline);
        }
    }

    /** The provider has nothing free: try again at {@code when}, with all quick attempts available again. */
    void waitForCapacity(Instant when, Instant until, String cause) {
        retryAt(when, cause);
        attempts = 0;
        firstError = cause;
        waitingForCapacity = true;
        capacityWaitUntil = until;
        deadlineAt = until;
    }

    void notBefore(Instant when) {
        nextAttemptAt = when;
    }

    void finish(OperationState outcome, String error) {
        state = outcome;
        leaseUntil = null;
        waitingForCapacity = false;
        lastError = error;
        finishedAt = Instant.now();
        updatedAt = finishedAt;
    }

    void requestCancel() {
        cancelRequested = true;
        updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public UUID getProjectId() { return projectId; }
    public UUID getResourceId() { return resourceId; }
    public String getProviderId() { return providerId; }
    public OperationKind getKind() { return kind; }
    public OperationState getState() { return state; }
    public int getAttempts() { return attempts; }
    public int getMaxAttempts() { return maxAttempts; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public Instant getDeadlineAt() { return deadlineAt; }
    public boolean isCancelRequested() { return cancelRequested; }
    public boolean isWaitingForCapacity() { return waitingForCapacity; }
    public Instant getCapacityWaitUntil() { return capacityWaitUntil; }
    public String getFirstError() { return firstError; }
    public Instant getLeaseUntil() { return leaseUntil; }
    public String getLastError() { return lastError; }
    public UUID getCreatedBy() { return createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getFinishedAt() { return finishedAt; }
}
