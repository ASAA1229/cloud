package com.asaa.cloud.storage;

import java.util.UUID;

/**
 * Where object bytes are kept. Metadata (buckets, keys, sizes, checksums) always lives in PostgreSQL; a backend only
 * stores and returns the bytes of an object. Exactly one backend is active, chosen by {@code asaa.cloud.storage.backend}.
 * Backends must report honestly whether they are implemented, configured and healthy: the platform status uses it.
 */
public interface StorageBackend {

    /** Stable identifier, e.g. {@code postgresql}. */
    String id();

    String displayName();

    /** True when stored bytes survive a restart of this application. */
    boolean persistent();

    Readiness readiness();

    /** Stores (or replaces) the bytes of an object, inside the caller's transaction where the backend supports it. */
    void write(UUID objectId, byte[] content);

    byte[] read(UUID objectId);

    void delete(UUID objectId);

    /**
     * @param implemented the data plane exists in this build
     * @param configured  every required setting is present
     * @param healthy     the backend answered its health check
     */
    record Readiness(boolean implemented, boolean configured, boolean healthy, String detail) {
    }
}
