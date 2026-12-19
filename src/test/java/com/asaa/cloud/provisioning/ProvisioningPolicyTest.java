package com.asaa.cloud.provisioning;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class ProvisioningPolicyTest {

    private final ResourceCatalog catalog = new ResourceCatalog(List.of(new LocalSimulatedProvider()));
    private static final Map<String, Object> SMALL = Map.of("image", "debian-13", "vcpus", 2, "memoryGb", 4, "diskGb", 20);
    private static final Map<String, Object> BIG = Map.of("image", "ubuntu-24.04", "vcpus", 8, "memoryGb", 32, "diskGb", 20);

    @Test
    void defaultPolicyAllowsEverythingWithoutApproval() {
        assertTrue(ProvisioningPolicy.DEFAULT.violations("compute.vm", BIG).isEmpty());
        assertTrue(ProvisioningPolicy.DEFAULT.violations("storage.bucket", Map.of()).isEmpty());
        assertTrue(ProvisioningPolicy.DEFAULT.approvalReasons("compute.vm", BIG).isEmpty());
        assertEquals(72, ProvisioningPolicy.DEFAULT.ttlHours());
    }

    @Test
    void hardLimitsReportEveryViolation() {
        var policy = new ProvisioningPolicy(List.of("compute.vm"), List.of("debian-13"), 4, 16, null, null);
        assertTrue(policy.violations("compute.vm", SMALL).isEmpty());
        assertEquals(3, policy.violations("compute.vm", BIG).size());
        assertEquals(1, policy.violations("storage.bucket", Map.of()).size());
    }

    @Test
    void approvalRulesExplainWhy() {
        var policy = new ProvisioningPolicy(null, null, null, null,
            new ProvisioningPolicy.ApprovalRule(false, List.of("storage.bucket"), 4, 16), 24);
        assertTrue(policy.approvalReasons("compute.vm", SMALL).isEmpty());
        List<String> reasons = policy.approvalReasons("compute.vm", BIG);
        assertEquals(2, reasons.size());
        assertTrue(reasons.get(0).contains("8 vCPUs is above the approval threshold of 4"));
        assertEquals(List.of("type 'storage.bucket' needs an approval"), policy.approvalReasons("storage.bucket", Map.of()));
        var always = new ProvisioningPolicy(null, null, null, null, new ProvisioningPolicy.ApprovalRule(true, null, null, null), null);
        assertEquals(1, always.approvalReasons("compute.vm", SMALL).size());
    }

    @Test
    void invalidPoliciesAreRejected() {
        var e = ResourceTypeSpec.InvalidSpecException.class;
        assertThrows(e, () -> new ProvisioningPolicy(List.of("compute.quantum"), null, null, null, null, null).validate(catalog));
        assertThrows(e, () -> new ProvisioningPolicy(null, List.of("windows-xp"), null, null, null, null).validate(catalog));
        assertThrows(e, () -> new ProvisioningPolicy(null, null, 99, null, null, null).validate(catalog));
        assertThrows(e, () -> new ProvisioningPolicy(null, null, null, null, null, 0).validate(catalog));
        assertThrows(e, () -> new ProvisioningPolicy(null, null, null, null,
            new ProvisioningPolicy.ApprovalRule(false, List.of("nope"), null, null), null).validate(catalog));
        assertDoesNotThrow(() -> new ProvisioningPolicy(List.of("compute.vm"), List.of("debian-13"), 4, 16,
            new ProvisioningPolicy.ApprovalRule(true, List.of("storage.bucket"), 2, 8), 24).validate(catalog));
    }
}
