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

    /**
     * Create the resource. Called by the operation worker, outside any transaction, possibly more than once for the
     * same resource (after a timeout or a crash), so it must be idempotent per {@code resourceId}.
     * An exception counts as a temporary failure.
     */
    Outcome provision(Request request);

    /** Remove the resource identified by the id {@link #provision} returned. */
    Outcome deprovision(String providerResourceId, String type);

    /**
     * Start, stop or restart a compute resource ({@code action} is a power action). Like the other calls it may be
     * repeated, so it must be idempotent. Adapters without power control refuse permanently.
     */
    default Outcome power(String providerResourceId, String type, OperationKind action) {
        return Outcome.failed("Provider '" + id() + "' does not support power actions");
    }

    /**
     * Called inside the delete request's transaction, before a DELETE operation is queued. Returns a reason when the
     * resource must not be deleted now (for example a bucket that still holds objects), or null to allow it.
     */
    default String deletionBlocker(java.util.UUID resourceId, String type) {
        return null;
    }

    record Request(UUID resourceId, UUID organizationId, UUID projectId, String type, String name, Map<String, Object> spec) {
    }

    /**
     * Result of one provider call. A failure is either {@code retryable} (temporary: the worker tries again with
     * backoff) or permanent (the operation fails at once).
     */
    record Outcome(boolean succeeded, String providerResourceId, String failureReason, boolean retryable) {
        public static Outcome ok(String providerResourceId) {
            return new Outcome(true, providerResourceId, null, false);
        }

        /** Permanent failure: retrying cannot help (invalid request, unsupported, refused). */
        public static Outcome failed(String reason) {
            return new Outcome(false, null, reason, false);
        }

        /** Temporary failure: capacity, network, provider busy. */
        public static Outcome retryLater(String reason) {
            return new Outcome(false, null, reason, true);
        }
    }
}
