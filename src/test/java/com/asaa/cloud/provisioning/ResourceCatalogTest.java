package com.asaa.cloud.provisioning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class ResourceCatalogTest {

    private final ResourceCatalog catalog = new ResourceCatalog(List.of(new LocalSimulatedProvider()));
    private final ResourceTypeSpec vm = catalog.type("compute.vm").orElseThrow();

    @Test
    void defaultsAreAppliedAndOutputIsSorted() {
        Map<String, Object> spec = vm.normalize(Map.of("image", "debian-13"));
        assertEquals(List.of("diskGb", "image", "memoryGb", "vcpus"), List.copyOf(spec.keySet()));
        assertEquals(Map.of("image", "debian-13", "vcpus", 1, "memoryGb", 2, "diskGb", 20), spec);
    }

    @Test
    void inputOrderDoesNotChangeTheNormalizedSpec() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("vcpus", 4);
        a.put("image", "rocky-10");
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("image", "rocky-10");
        b.put("vcpus", 4L);
        assertEquals(vm.normalize(a).toString(), vm.normalize(b).toString());
    }

    @Test
    void invalidSettingsAreRejectedWithAReason() {
        var e = ResourceTypeSpec.InvalidSpecException.class;
        assertThrows(e, () -> vm.normalize(Map.of()), "image is required");
        assertThrows(e, () -> vm.normalize(Map.of("image", "windows-xp")));
        assertThrows(e, () -> vm.normalize(Map.of("image", "debian-13", "vcpus", 64)));
        assertThrows(e, () -> vm.normalize(Map.of("image", "debian-13", "vcpus", 1.5)));
        assertThrows(e, () -> vm.normalize(Map.of("image", "debian-13", "vcpus", "2")));
        assertThrows(e, () -> vm.normalize(Map.of("image", "debian-13", "gpu", true)));
        var bucket = catalog.type("storage.bucket").orElseThrow();
        assertThrows(e, () -> bucket.normalize(Map.of("versioning", "yes")));
    }

    @Test
    void placementSettingsOfAMachineAreOptionalAndChecked() {
        String key = "ssh-ed25519 " + "A".repeat(68) + " me@example";
        Map<String, Object> spec = vm.normalize(Map.of("image", "debian-13", "subnet", "sub-1", "sshPublicKey", key));
        assertEquals(key, spec.get("sshPublicKey"));
        assertEquals("sub-1", spec.get("subnet"));
        var e = ResourceTypeSpec.InvalidSpecException.class;
        assertThrows(e, () -> vm.normalize(Map.of("image", "debian-13", "sshPublicKey", "-----BEGIN OPENSSH PRIVATE KEY-----")));
        assertThrows(e, () -> vm.normalize(Map.of("image", "debian-13", "sshPublicKey", key + "\nssh-ed25519 " + "A".repeat(68))));
    }

    /** "a-real" sorts before and "z-real" after "local-simulator": the order must come from being real, not the id. */
    @Test
    void aRealProviderWinsOverTheSimulatorOnlyWhereItIsAvailableAndServes() {
        java.util.UUID customer = java.util.UUID.randomUUID();
        ResourceCatalog both = new ResourceCatalog(List.of(new LocalSimulatedProvider(), real("z-real", true, customer)));
        assertEquals("z-real", both.providerFor("compute.vm", customer).orElseThrow().id());
        assertEquals("local-simulator", both.providerFor("compute.vm", java.util.UUID.randomUUID()).orElseThrow().id());
        assertEquals("local-simulator", both.providerFor("network.vpc", customer).orElseThrow().id());
        assertEquals("z-real", both.connectedProvider("compute.vm").orElseThrow().id());
        ResourceCatalog notReady = new ResourceCatalog(List.of(new LocalSimulatedProvider(), real("a-real", false, customer)));
        assertEquals("local-simulator", notReady.providerFor("compute.vm", customer).orElseThrow().id());
        assertTrue(notReady.provider("a-real").isEmpty());
    }

    private static ProviderAdapter real(String id, boolean available, java.util.UUID customer) {
        return new ProviderAdapter() {
            @Override public String id() { return id; }
            @Override public String displayName() { return id; }
            @Override public boolean simulated() { return false; }
            @Override public boolean available() { return available; }
            @Override public boolean serves(java.util.UUID organizationId) { return customer.equals(organizationId); }
            @Override public java.util.Set<String> supportedTypes() { return java.util.Set.of("compute.vm"); }
            @Override public Outcome provision(Request request) { return Outcome.failed("not used"); }
            @Override public Outcome deprovision(String providerResourceId, String type) { return Outcome.failed("not used"); }
        };
    }

    @Test
    void capabilityDiscoveryOffersOnlySupportedTypes() {
        // The simulator covers compute and networking; buckets come from the (real) object store provider.
        assertEquals(List.of("compute.vm", "network.vpc", "network.subnet", "network.firewall-rule", "network.public-ip"),
            catalog.availableTypes(null).stream().map(ResourceTypeSpec::type).toList());
        assertTrue(catalog.providerFor("storage.bucket", null).isEmpty());
        assertTrue(catalog.providerFor("compute.vm", null).orElseThrow().simulated());
        ResourceCatalog empty = new ResourceCatalog(List.of());
        assertTrue(empty.availableTypes(null).isEmpty());
        assertTrue(empty.providerFor("compute.vm", null).isEmpty());
    }
}
