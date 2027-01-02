package com.asaa.cloud.provisioning;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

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

    /** False while the adapter is switched on but not fully configured; the catalogue then leaves it out. */
    default boolean available() {
        return true;
    }

    /** Whether this organization may create resources here; {@code organizationId} is null when it is not known. */
    default boolean serves(UUID organizationId) {
        return true;
    }

    /** The settings this provider really accepts: narrower choices, or settings it needs and others do not. */
    default ResourceTypeSpec offer(ResourceTypeSpec base) {
        return base;
    }

    /** Why the provider cannot do what the (not yet validated) settings ask for, in plain words, or null. */
    default String refusal(String type, Map<String, Object> requested) {
        return null;
    }

    /**
     * Why one more resource would pass a limit of the whole platform (not of one organization), or null.
     * {@code existing} returns the settings of every live resource of this type at this provider, under a lock that
     * keeps concurrent requests from passing the limit together.
     */
    default String limitReached(String type, Map<String, Object> spec, Supplier<List<Map<String, Object>>> existing) {
        return null;
    }

    /**
     * True when a create that did not succeed may still have left something at the provider, which
     * {@link #deprovision(Request, String)} finds by the ASAA resource id. Deleting then asks the provider, too.
     */
    default boolean mayLeaveRemains() {
        return false;
    }

    /** Whether the provider answers and accepts our credentials. Must be cheap: adapters cache the result. */
    default Health health() {
        return new Health(true, "Provider: " + displayName());
    }

    record Health(boolean ok, String detail) {
    }

    /**
     * Create the resource. Called by the operation worker, outside any transaction, possibly more than once for the
     * same resource (after a timeout or a crash), so it must be idempotent per {@code resourceId}.
     * An exception counts as a temporary failure.
     */
    Outcome provision(Request request);

    /**
     * What an earlier {@link #provision} left at the provider, asked once before a create is given up. It only reads:
     * it must never create or change anything. Success: the resource exists and is ready. In progress: it exists but is
     * not ready. {@link Outcome#failed}: it does not exist (the reason is null) or has ended (the reason says why).
     * {@link Outcome#retryLater}: this could not be found out.
     */
    default Outcome findCreated(Request request) {
        return Outcome.retryLater("Provider '" + id() + "' cannot look for a resource");
    }

    /** Remove the resource identified by the id {@link #provision} returned. */
    Outcome deprovision(String providerResourceId, String type);

    /** Like {@link #deprovision(String, String)}, with the full resource; the provider id is null after a failed create. */
    default Outcome deprovision(Request request, String providerResourceId) {
        return deprovision(providerResourceId, request.type());
    }

    /**
     * Start, stop or restart a compute resource ({@code action} is a power action). Like the other calls it may be
     * repeated, so it must be idempotent. Adapters without power control refuse permanently.
     */
    default Outcome power(String providerResourceId, String type, OperationKind action) {
        return Outcome.failed("Provider '" + id() + "' does not support power actions");
    }

    /** Like {@link #power(String, String, OperationKind)}, with the full resource and the id of this operation. */
    default Outcome power(Request request, String providerResourceId, OperationKind action, UUID operationId) {
        return power(providerResourceId, request.type(), action);
    }

    /**
     * Called inside the delete request's transaction, before a DELETE operation is queued. Returns a reason when the
     * resource must not be deleted now (for example a bucket that still holds objects), or null to allow it.
     */
    default String deletionBlocker(java.util.UUID resourceId, String type) {
        return null;
    }

    record Request(UUID resourceId, UUID organizationId, UUID projectId, String type, String name, Map<String, Object> spec,
                   Map<String, Reference> references) {
        public Request(UUID resourceId, UUID organizationId, UUID projectId, String type, String name, Map<String, Object> spec) {
            this(resourceId, organizationId, projectId, type, name, spec, Map.of());
        }
    }

    /** Another resource the request depends on, keyed by its role: {@code network} or {@code subnet}. */
    record Reference(UUID resourceId, String providerResourceId) {
    }

    /** A temporary failure the worker treats in its own way. */
    enum Obstacle {
        /** The provider has nothing free of this kind right now: a create waits and tries again for hours. */
        NO_CAPACITY,
        /** The provider asks for fewer requests; says nothing about the resource itself. */
        RATE_LIMITED,
        /** The adapter used up its time for this call; says nothing about whether the provider accepted the work. */
        OUT_OF_TIME
    }

    /**
     * Result of one provider call. A failure is either {@code retryable} (temporary: the worker tries again with
     * backoff) or permanent (the operation fails at once). {@code inProgress} is not a failure: the provider accepted
     * the work and is still busy, so the worker asks again until the operation's deadline without using up attempts.
     * {@code retryAfter} is the shortest pause the provider asked for, or null.
     */
    record Outcome(boolean succeeded, String providerResourceId, String failureReason, boolean retryable,
                   boolean inProgress, String address, Obstacle obstacle, Duration retryAfter) {
        public static Outcome ok(String providerResourceId) {
            return ok(providerResourceId, null);
        }

        /** Success, with the address at which the resource can be reached. */
        public static Outcome ok(String providerResourceId, String address) {
            return new Outcome(true, providerResourceId, null, false, false, address, null, null);
        }

        /** Accepted by the provider and not finished yet; {@code what} says what is being waited for. */
        public static Outcome inProgress(String what) {
            return new Outcome(false, null, what, true, true, null, null, null);
        }

        /** Nothing went wrong, but the time for this call ended before the provider was seen to accept the work. */
        public static Outcome outOfTime(String what) {
            return new Outcome(false, null, what, true, true, null, Obstacle.OUT_OF_TIME, null);
        }

        /** True when the provider has the resource and is still working on it. */
        public boolean accepted() {
            return inProgress && obstacle != Obstacle.OUT_OF_TIME;
        }

        /** Permanent failure: retrying cannot help (invalid request, unsupported, refused). */
        public static Outcome failed(String reason) {
            return new Outcome(false, null, reason, false, false, null, null, null);
        }

        /** Temporary failure: network, provider busy. */
        public static Outcome retryLater(String reason) {
            return retryLater(reason, null, null);
        }

        /** Temporary failure with what the provider said about it; both may be null. */
        public static Outcome retryLater(String reason, Obstacle obstacle, Duration retryAfter) {
            return new Outcome(false, null, reason, true, false, null, obstacle, retryAfter);
        }
    }
}
