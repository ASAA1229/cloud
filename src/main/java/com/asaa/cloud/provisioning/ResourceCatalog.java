package com.asaa.cloud.provisioning;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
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

    /** One OpenSSH public key line. */
    static final String SSH_PUBLIC_KEY = "^(ssh-ed25519|ssh-rsa|ecdsa-sha2-nistp(256|384|521)) [A-Za-z0-9+/]{60,}={0,3}( [A-Za-z0-9@._+-]{1,100})?$";

    public static final ResourceTypeSpec.Field VM_SUBNET = ResourceTypeSpec.Field.text("subnet",
        "Name of the subnet in this project that the machine joins", RESOURCE_NAME, null);
    public static final ResourceTypeSpec.Field VM_SSH_KEY = ResourceTypeSpec.Field.text("sshPublicKey",
        "SSH public key for signing in to the machine (one line, e.g. ssh-ed25519 AAAA...); never a private key",
        SSH_PUBLIC_KEY, null, 1000);
    public static final ResourceTypeSpec.Field VM_PUBLIC_ADDRESS = ResourceTypeSpec.Field.bool("publicAddress",
        "Give the machine a public IPv4 address; firewall rules still decide what may reach it", null);

    private static final List<ResourceTypeSpec> TYPES = List.of(
        new ResourceTypeSpec(COMPUTE_VM, "Virtual machine", "A Linux virtual machine.", List.of(
            ResourceTypeSpec.Field.choice("image", "Operating system image",
                List.of("ubuntu-24.04", "debian-13", "rocky-10"), null),
            ResourceTypeSpec.Field.integer("vcpus", "Virtual CPUs", 1, 16, 1),
            ResourceTypeSpec.Field.integer("memoryGb", "Memory in GiB", 1, 64, 2),
            ResourceTypeSpec.Field.integer("diskGb", "Boot disk in GiB", 10, 1024, 20),
            VM_SUBNET.asOptional(), VM_SSH_KEY.asOptional(), VM_PUBLIC_ADDRESS.asOptional())),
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
        this.providers = providers.stream().filter(ProviderAdapter::available)
            .sorted(Comparator.comparing(ProviderAdapter::id)).toList();
    }

    /** Every usable adapter, by id. */
    public List<ProviderAdapter> providers() {
        return providers;
    }

    public Optional<ProviderAdapter> provider(String id) {
        return providers.stream().filter(p -> p.id().equals(id)).findFirst();
    }

    /** The adapters that serve this organization, in the order they are chosen (null: an organization nobody singles out). */
    public List<ProviderAdapter> providers(UUID organizationId) {
        return providers.stream().filter(p -> p.serves(organizationId))
            .sorted(Comparator.comparing(ProviderAdapter::simulated)).toList();
    }

    /**
     * Types this organization can create right now, with the settings its provider accepts. A type that attaches to a
     * network is left out when another provider makes the networks: it could never be attached.
     */
    public List<ResourceTypeSpec> availableTypes(UUID organizationId) {
        String networks = providerFor(NETWORK_VPC, organizationId).map(ProviderAdapter::id).orElse(null);
        return TYPES.stream().filter(t -> !NetworkRules.ATTACHED.contains(t.type())
                || providerFor(t.type(), organizationId).map(p -> p.id().equals(networks)).orElse(false))
            .flatMap(t -> providerFor(t.type(), organizationId).map(p -> p.offer(t)).stream()).toList();
    }

    public Optional<ResourceTypeSpec> type(String type) {
        return Optional.ofNullable(types.get(type));
    }

    /** The adapter that creates this type for the organization: a real one wins over a simulated one, then by id. */
    public Optional<ProviderAdapter> providerFor(String type, UUID organizationId) {
        return providers(organizationId).stream().filter(p -> p.supportedTypes().contains(type)).findFirst();
    }

    /** The best adapter connected for this type, whichever organizations it serves (for the platform status). */
    public Optional<ProviderAdapter> connectedProvider(String type) {
        return providers.stream().filter(p -> p.supportedTypes().contains(type))
            .min(Comparator.comparing(ProviderAdapter::simulated));
    }
}
