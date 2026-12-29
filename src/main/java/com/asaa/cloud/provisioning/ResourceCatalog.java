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

    public static final String COMPUTE_VM = "compute.vm";
    public static final String STORAGE_BUCKET = "storage.bucket";
    public static final String NETWORK_VPC = "network.vpc";
    public static final String NETWORK_SUBNET = "network.subnet";
    public static final String NETWORK_FIREWALL_RULE = "network.firewall-rule";
    public static final String NETWORK_PUBLIC_IP = "network.public-ip";

    /** IPv4 CIDR block, e.g. 10.0.0.0/16. */
    static final String CIDR = "^((25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])\\.){3}(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])/(3[0-2]|[12]?[0-9])$";
    /** Name of another resource in the same project (resource name rules). */
    static final String RESOURCE_NAME = "^[a-z0-9][a-z0-9-]{1,38}[a-z0-9]$";

    private static final List<ResourceTypeSpec> TYPES = List.of(
        new ResourceTypeSpec(COMPUTE_VM, "Virtual machine", "A Linux virtual machine.", List.of(
            ResourceTypeSpec.Field.choice("image", "Operating system image",
                List.of("ubuntu-24.04", "debian-13", "rocky-10"), null),
            ResourceTypeSpec.Field.integer("vcpus", "Virtual CPUs", 1, 16, 1),
            ResourceTypeSpec.Field.integer("memoryGb", "Memory in GiB", 1, 64, 2),
            ResourceTypeSpec.Field.integer("diskGb", "Boot disk in GiB", 10, 1024, 20))),
        new ResourceTypeSpec(STORAGE_BUCKET, "Storage bucket",
            "An object storage bucket. Who may read and write its objects is fixed when it is created.", List.of(
            ResourceTypeSpec.Field.choice("readRole", "Lowest organization role that may list and download objects",
                List.of("VIEWER", "MEMBER", "ADMIN", "OWNER"), "VIEWER"),
            ResourceTypeSpec.Field.choice("writeRole", "Lowest organization role that may upload and delete objects",
                List.of("MEMBER", "ADMIN", "OWNER"), "MEMBER"))),
        new ResourceTypeSpec(NETWORK_VPC, "Virtual network", "An isolated private network for the project.", List.of(
            ResourceTypeSpec.Field.text("cidr", "Address range (IPv4 CIDR, e.g. 10.0.0.0/16)", CIDR, "10.0.0.0/16"))),
        new ResourceTypeSpec(NETWORK_SUBNET, "Subnet", "An address range inside a virtual network.", List.of(
            ResourceTypeSpec.Field.text("network", "Name of the virtual network in this project", RESOURCE_NAME, null),
            ResourceTypeSpec.Field.text("cidr", "Address range inside the network (IPv4 CIDR)", CIDR, null))),
        new ResourceTypeSpec(NETWORK_FIREWALL_RULE, "Firewall rule", "Allows or denies traffic on a virtual network.", List.of(
            ResourceTypeSpec.Field.text("network", "Name of the virtual network in this project", RESOURCE_NAME, null),
            ResourceTypeSpec.Field.choice("direction", "Traffic direction", List.of("ingress", "egress"), "ingress"),
            ResourceTypeSpec.Field.choice("protocol", "Protocol", List.of("tcp", "udp", "icmp", "all"), "tcp"),
            ResourceTypeSpec.Field.integer("portFrom", "First port", 0, 65535, 0),
            ResourceTypeSpec.Field.integer("portTo", "Last port", 0, 65535, 65535),
            ResourceTypeSpec.Field.text("source", "Peer address range (IPv4 CIDR); 0.0.0.0/0 means anywhere", CIDR, null),
            ResourceTypeSpec.Field.choice("action", "Action", List.of("allow", "deny"), "allow"))),
        new ResourceTypeSpec(NETWORK_PUBLIC_IP, "Public IP address", "A public IPv4 address reserved for a virtual network.", List.of(
            ResourceTypeSpec.Field.text("network", "Name of the virtual network in this project", RESOURCE_NAME, null))));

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
