package com.asaa.cloud.provisioning;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class NetworkRulesTest {

    private final ResourceCatalog catalog = new ResourceCatalog(List.of(new LocalSimulatedProvider()));

    @Test
    void cidrBlocksMustBeCanonicalAndNested() {
        assertTrue(NetworkRules.canonical("10.0.0.0/16"));
        assertFalse(NetworkRules.canonical("10.0.1.0/16"));
        assertTrue(NetworkRules.canonical("0.0.0.0/0"));
        assertTrue(NetworkRules.contains("10.0.0.0/16", "10.0.4.0/24"));
        assertFalse(NetworkRules.contains("10.0.0.0/16", "10.1.0.0/24"));
        assertFalse(NetworkRules.contains("10.0.0.0/16", "10.0.0.0/8"));
    }

    @Test
    void catalogueValidatesNetworkSettings() {
        var e = ResourceTypeSpec.InvalidSpecException.class;
        var vpc = catalog.type(ResourceCatalog.NETWORK_VPC).orElseThrow();
        assertDoesNotThrow(() -> vpc.normalize(Map.of()));
        assertThrows(e, () -> vpc.normalize(Map.of("cidr", "10.0.0.0/33")));
        assertThrows(e, () -> vpc.normalize(Map.of("cidr", "300.0.0.0/8")));
        assertThrows(e, () -> NetworkRules.validate(ResourceCatalog.NETWORK_VPC, vpc.normalize(Map.of("cidr", "10.0.0.1/16"))));
        var rule = catalog.type(ResourceCatalog.NETWORK_FIREWALL_RULE).orElseThrow();
        // The peer range has no default: an open-to-the-world rule must be asked for explicitly.
        assertThrows(e, () -> rule.normalize(Map.of("network", "main")));
        var spec = rule.normalize(Map.of("network", "main", "source", "0.0.0.0/0", "portFrom", 443, "portTo", 22));
        assertThrows(e, () -> NetworkRules.validate(ResourceCatalog.NETWORK_FIREWALL_RULE, spec));
        var subnet = catalog.type(ResourceCatalog.NETWORK_SUBNET).orElseThrow();
        var subnetSpec = subnet.normalize(Map.of("network", "main", "cidr", "10.1.0.0/24"));
        assertThrows(e, () -> NetworkRules.validateAgainstNetwork(ResourceCatalog.NETWORK_SUBNET, subnetSpec,
            Map.of("cidr", "10.0.0.0/16")));
    }
}
