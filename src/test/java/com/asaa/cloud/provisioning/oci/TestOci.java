package com.asaa.cloud.provisioning.oci;

import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.asaa.cloud.provisioning.ProviderAdapter;

/**
 * The real Oracle Cloud adapter talking to {@link FakeOci}. One fake server for the whole test run: Spring keeps every
 * test context alive, and the worker of any of them may pick up an operation of the provider {@code oci}.
 */
public final class TestOci {

    static final FakeOci SERVER = new FakeOci();
    private static final Set<UUID> ALLOWED = ConcurrentHashMap.newKeySet();

    private TestOci() {
    }

    public static void allow(String organizationId) {
        ALLOWED.add(UUID.fromString(organizationId));
    }

    /** Machines running at the fake Oracle. */
    public static int machines() {
        return SERVER.live("instances").size();
    }

    /** Whether the fake Oracle answers every launch with "Out of host capacity". */
    public static void noCapacity(boolean full) {
        SERVER.refuseLaunches = full ? FakeOci.Refusal.NO_CAPACITY : null;
    }

    static OciSettings settings(String organizations, String maxInstances) {
        return new OciSettings("true", "ap-test-1", FakeOci.TENANCY, FakeOci.USER, FakeOci.FINGERPRINT, FakeOci.pem(), "",
            FakeOci.COMPARTMENT, organizations, "", "", maxInstances, "", "", "");
    }

    /** At most two machines with two vCPUs in total, for the organizations given to {@link #allow}. */
    public static ProviderAdapter provider() {
        return provider(OciProvider.ID, SERVER);
    }

    /** With an id and a server of its own, only the workers of the test context that has this provider use it. */
    static ProviderAdapter provider(String id, FakeOci server) {
        OciSettings settings = settings(UUID.randomUUID().toString(), "2");
        return new OciProvider(settings, new OciClient(settings, server.uri(), server.uri(), Duration.ofSeconds(5))) {
            @Override
            public String id() {
                return id;
            }

            @Override
            public boolean serves(UUID organizationId) {
                return organizationId != null && ALLOWED.contains(organizationId);
            }
        };
    }
}
