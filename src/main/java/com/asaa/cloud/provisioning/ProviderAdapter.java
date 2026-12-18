package com.asaa.cloud.provisioning;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Contract every infrastructure provider implements (PRV-01). The provisioning service never talks to
 * infrastructure directly: it asks the catalogue which adapter supports a type, then calls that adapter.
 * Adapters must report honestly whether they are simulated; the API shows that flag on every resource.
 */
public interface ProviderAdapter {

    /** Stable identifier stored on each resource, e.g. {@code local-simulator}. */
    String id();

    String displayName();

    /** True when the adapter creates no real infrastructure. */
    boolean simulated();

    /** Resource types (catalogue keys) this adapter can provision: its discovered capabilities. */
    Set<String> supportedTypes();

    /** Create the resource. Must not throw for an expected provider-side failure: return {@link Outcome#failed}. */
    Outcome provision(Request request);

    /** Remove the resource identified by the id {@link #provision} returned. */
    Outcome deprovision(String providerResourceId, String type);

    record Request(UUID resourceId, UUID organizationId, UUID projectId, String type, String name, Map<String, Object> spec) {
    }

    record Outcome(boolean succeeded, String providerResourceId, String failureReason) {
        public static Outcome ok(String providerResourceId) {
            return new Outcome(true, providerResourceId, null);
        }

        public static Outcome failed(String reason) {
            return new Outcome(false, null, reason);
        }
    }
}
