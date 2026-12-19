package com.asaa.cloud.provisioning;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

/**
 * The resource catalogue (RES-01) and provider registry with capability discovery (PRV-01).
 * A type is offered only while at least one enabled adapter supports it.
 */
@Component
public class ResourceCatalog {

    static final String COMPUTE_VM = "compute.vm";
    static final String STORAGE_BUCKET = "storage.bucket";

    private static final List<ResourceTypeSpec> TYPES = List.of(
        new ResourceTypeSpec(COMPUTE_VM, "Virtual machine", "A Linux virtual machine.", List.of(
            ResourceTypeSpec.Field.choice("image", "Operating system image",
                List.of("ubuntu-24.04", "debian-13", "rocky-10"), null),
            ResourceTypeSpec.Field.integer("vcpus", "Virtual CPUs", 1, 16, 1),
            ResourceTypeSpec.Field.integer("memoryGb", "Memory in GiB", 1, 64, 2),
            ResourceTypeSpec.Field.integer("diskGb", "Boot disk in GiB", 10, 1024, 20))),
        new ResourceTypeSpec(STORAGE_BUCKET, "Storage bucket", "An object storage bucket.", List.of(
            ResourceTypeSpec.Field.choice("storageClass", "Storage class", List.of("standard", "archive"), "standard"),
            ResourceTypeSpec.Field.bool("versioning", "Keep previous object versions", false))));

    private final Map<String, ResourceTypeSpec> types = TYPES.stream()
        .collect(Collectors.toUnmodifiableMap(ResourceTypeSpec::type, Function.identity()));
    private final List<ProviderAdapter> providers;

    ResourceCatalog(List<ProviderAdapter> providers) {
        this.providers = providers.stream().sorted(Comparator.comparing(ProviderAdapter::id)).toList();
    }

    public List<ProviderAdapter> providers() {
        return providers;
    }

    public Optional<ProviderAdapter> provider(String id) {
        return providers.stream().filter(p -> p.id().equals(id)).findFirst();
    }

    /** Types that can be provisioned right now. */
    public List<ResourceTypeSpec> availableTypes() {
        return TYPES.stream().filter(t -> providerFor(t.type()).isPresent()).toList();
    }

    public Optional<ResourceTypeSpec> type(String type) {
        return Optional.ofNullable(types.get(type));
    }

    /** First adapter (by id) that supports the type; real adapters will add placement rules here. */
    public Optional<ProviderAdapter> providerFor(String type) {
        return providers.stream().filter(p -> p.supportedTypes().contains(type)).findFirst();
    }
}
