package com.asaa.cloud.provisioning;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A cloud resource owned by one project of one organization. State changes go through {@link #moveTo}. */
@Entity
@Table(name = "cloud_resource")
public class CloudResource {

    @Id
    private UUID id;
    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;
    @Column(name = "project_id", nullable = false)
    private UUID projectId;
    @Column(nullable = false)
    private String type;
    @Column(nullable = false)
    private String name;
    @Column(name = "provider_id", nullable = false)
    private String providerId;
    @Column(nullable = false)
    private boolean simulated;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ResourceState state;
    @Column(nullable = false)
    private String spec;
    @Column(name = "provider_resource_id")
    private String providerResourceId;
    @Column(name = "failure_reason")
    private String failureReason;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "created_by", nullable = false)
    private UUID createdBy;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Enumerated(EnumType.STRING)
    @Column(name = "power_state")
    private PowerState powerState;
    private String address;

    protected CloudResource() {
    }

    CloudResource(UUID organizationId, UUID projectId, String type, String name, ProviderAdapter provider,
                  String spec, UUID createdBy, boolean awaitingApproval) {
        this.id = UUID.randomUUID();
        this.organizationId = organizationId;
        this.projectId = projectId;
        this.type = type;
        this.name = name;
        this.providerId = provider.id();
        this.simulated = provider.simulated();
        this.state = awaitingApproval ? ResourceState.AWAITING_APPROVAL : ResourceState.REQUESTED;
        this.spec = spec;
        this.createdBy = createdBy;
        this.createdAt = Instant.now();
        this.updatedAt = this.createdAt;
    }

    void moveTo(ResourceState target) {
        state.requireTransitionTo(target);
        state = target;
        updatedAt = Instant.now();
    }

    void markActive(String providerResourceId, String address) {
        moveTo(ResourceState.ACTIVE);
        this.providerResourceId = providerResourceId;
        this.failureReason = null;
        this.address = address;
        if (ResourceCatalog.COMPUTE_VM.equals(type)) {
            this.powerState = PowerState.RUNNING;
        }
    }

    void setPowerState(PowerState powerState) {
        this.powerState = powerState;
        this.updatedAt = Instant.now();
    }

    void markFailed(String reason) {
        moveTo(ResourceState.FAILED);
        this.failureReason = reason;
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public UUID getProjectId() { return projectId; }
    public String getType() { return type; }
    public String getName() { return name; }
    public String getProviderId() { return providerId; }
    public boolean isSimulated() { return simulated; }
    public ResourceState getState() { return state; }
    public String getSpec() { return spec; }
    public String getProviderResourceId() { return providerResourceId; }
    public String getFailureReason() { return failureReason; }
    public Instant getCreatedAt() { return createdAt; }
    public UUID getCreatedBy() { return createdBy; }
    public Instant getUpdatedAt() { return updatedAt; }
    public PowerState getPowerState() { return powerState; }
    public String getAddress() { return address; }
}
