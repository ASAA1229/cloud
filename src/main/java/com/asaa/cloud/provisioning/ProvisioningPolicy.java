package com.asaa.cloud.provisioning;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * An organization's provisioning policy (RES-06): hard limits on what may be created, and which requests need an
 * approval first. A null field means "no restriction". Stored as JSON; the default policy allows everything
 * the catalogue offers and requires no approval.
 *
 * @param allowedTypes    resource types that may be created; null = all catalogue types
 * @param allowedImages   VM images that may be used; null = all catalogue images
 * @param maxVcpusPerVm   largest VM allowed (vCPUs); null = catalogue maximum
 * @param maxMemoryGbPerVm largest VM allowed (GiB); null = catalogue maximum
 * @param approval        when an approval is required; null = never
 * @param approvalTtlHours how long a request waits for a decision before it expires (1-720, default 72)
 */
public record ProvisioningPolicy(List<String> allowedTypes, List<String> allowedImages, Integer maxVcpusPerVm,
                                 Integer maxMemoryGbPerVm, ApprovalRule approval, Integer approvalTtlHours) {

    /**
     * @param always         every create needs an approval
     * @param types          creates of these types need an approval
     * @param vcpusAbove     VMs with more vCPUs than this need an approval
     * @param memoryGbAbove  VMs with more memory (GiB) than this need an approval
     */
    public record ApprovalRule(boolean always, List<String> types, Integer vcpusAbove, Integer memoryGbAbove) {
    }

    public static final ProvisioningPolicy DEFAULT = new ProvisioningPolicy(null, null, null, null, null, 72);

    public int ttlHours() {
        return approvalTtlHours == null ? 72 : approvalTtlHours;
    }

    /** Rejects a policy that names unknown types/images or out-of-range numbers. */
    void validate(ResourceCatalog catalog) {
        if (allowedTypes != null) {
            for (String t : allowedTypes) {
                if (catalog.type(t).isEmpty()) {
                    throw new ResourceTypeSpec.InvalidSpecException("allowedTypes: unknown resource type '" + t + "'");
                }
            }
        }
        if (allowedImages != null) {
            List<String> images = catalog.type(ResourceCatalog.COMPUTE_VM).orElseThrow().fields().stream()
                .filter(f -> f.name().equals("image")).findFirst().orElseThrow().choices();
            for (String i : allowedImages) {
                if (!images.contains(i)) {
                    throw new ResourceTypeSpec.InvalidSpecException("allowedImages: unknown image '" + i + "'; known: " + images);
                }
            }
        }
        range("maxVcpusPerVm", maxVcpusPerVm, 1, 16);
        range("maxMemoryGbPerVm", maxMemoryGbPerVm, 1, 64);
        range("approvalTtlHours", approvalTtlHours, 1, 720);
        if (approval != null) {
            range("approval.vcpusAbove", approval.vcpusAbove(), 0, 16);
            range("approval.memoryGbAbove", approval.memoryGbAbove(), 0, 64);
            if (approval.types() != null) {
                for (String t : approval.types()) {
                    if (catalog.type(t).isEmpty()) {
                        throw new ResourceTypeSpec.InvalidSpecException("approval.types: unknown resource type '" + t + "'");
                    }
                }
            }
        }
    }

    private static void range(String name, Integer value, int min, int max) {
        if (value != null && (value < min || value > max)) {
            throw new ResourceTypeSpec.InvalidSpecException(name + " must be between " + min + " and " + max);
        }
    }

    /** Hard rules the request breaks; empty when it is allowed. */
    List<String> violations(String type, Map<String, Object> spec) {
        List<String> found = new ArrayList<>();
        if (allowedTypes != null && !allowedTypes.contains(type)) {
            found.add("resource type '" + type + "' is not allowed (allowed: " + allowedTypes + ")");
        }
        if (ResourceCatalog.COMPUTE_VM.equals(type)) {
            Object image = spec.get("image");
            if (allowedImages != null && !allowedImages.contains(image)) {
                found.add("image '" + image + "' is not allowed (allowed: " + allowedImages + ")");
            }
            int vcpus = intOf(spec.get("vcpus"));
            if (maxVcpusPerVm != null && vcpus > maxVcpusPerVm) {
                found.add(vcpus + " vCPUs is above the maximum of " + maxVcpusPerVm + " per VM");
            }
            int memory = intOf(spec.get("memoryGb"));
            if (maxMemoryGbPerVm != null && memory > maxMemoryGbPerVm) {
                found.add(memory + " GiB memory is above the maximum of " + maxMemoryGbPerVm + " per VM");
            }
        }
        return found;
    }

    /** Why the request needs an approval; empty when it does not. */
    List<String> approvalReasons(String type, Map<String, Object> spec) {
        List<String> reasons = new ArrayList<>();
        if (approval == null) {
            return reasons;
        }
        if (approval.always()) {
            reasons.add("every create needs an approval");
        }
        if (approval.types() != null && approval.types().contains(type)) {
            reasons.add("type '" + type + "' needs an approval");
        }
        if (ResourceCatalog.COMPUTE_VM.equals(type)) {
            int vcpus = intOf(spec.get("vcpus"));
            if (approval.vcpusAbove() != null && vcpus > approval.vcpusAbove()) {
                reasons.add(vcpus + " vCPUs is above the approval threshold of " + approval.vcpusAbove());
            }
            int memory = intOf(spec.get("memoryGb"));
            if (approval.memoryGbAbove() != null && memory > approval.memoryGbAbove()) {
                reasons.add(memory + " GiB memory is above the approval threshold of " + approval.memoryGbAbove());
            }
        }
        return reasons;
    }

    private static int intOf(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }
}
