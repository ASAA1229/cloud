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
    void capabilityDiscoveryOffersOnlySupportedTypes() {
        // The simulator covers compute and networking; buckets come from the (real) object store provider.
        assertEquals(List.of("compute.vm", "network.vpc", "network.subnet", "network.firewall-rule", "network.public-ip"),
            catalog.availableTypes().stream().map(ResourceTypeSpec::type).toList());
        assertTrue(catalog.providerFor("storage.bucket").isEmpty());
        assertTrue(catalog.providerFor("compute.vm").orElseThrow().simulated());
        ResourceCatalog empty = new ResourceCatalog(List.of());
        assertTrue(empty.availableTypes().isEmpty());
        assertTrue(empty.providerFor("compute.vm").isEmpty());
    }
}
