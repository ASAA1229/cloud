package com.asaa.cloud.provisioning;

import java.util.Set;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Local development adapter (PRV-02) for compute and networking. It creates NO infrastructure: provisioning only records the request and
 * hands back a {@code sim-} identifier. Every resource it owns is shown with {@code simulated: true}.
 * Disable it with {@code asaa.cloud.provisioning.local-simulator.enabled=false} once a real adapter exists.
 */
@Component
@ConditionalOnProperty(name = "asaa.cloud.provisioning.local-simulator.enabled", havingValue = "true", matchIfMissing = true)
class LocalSimulatedProvider implements ProviderAdapter {

    static final String ID = "local-simulator";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Local simulator (no real infrastructure)";
    }

    @Override
    public boolean simulated() {
        return true;
    }

    @Override
    public Set<String> supportedTypes() {
        // Object storage has a real backend (the object store provider); the simulator only covers compute and networking.
        return Set.of(ResourceCatalog.COMPUTE_VM, ResourceCatalog.NETWORK_VPC, ResourceCatalog.NETWORK_SUBNET,
            ResourceCatalog.NETWORK_FIREWALL_RULE, ResourceCatalog.NETWORK_PUBLIC_IP);
    }

    @Override
    public Outcome provision(Request request) {
        return Outcome.ok("sim-" + request.resourceId());
    }

    @Override
    public Outcome deprovision(String providerResourceId, String type) {
        return Outcome.ok(providerResourceId);
    }

    /** Records the requested power state only: no machine exists to start or stop. */
    @Override
    public Outcome power(String providerResourceId, String type, OperationKind action) {
        return Outcome.ok(providerResourceId);
    }
}
