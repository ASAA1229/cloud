package com.asaa.cloud.provisioning;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Rules for networking resources that one field's validation cannot express: CIDR blocks must be canonical, a subnet
 * must lie inside its network, a port range must be ordered, and subnets, firewall rules and public IPs must belong to
 * an ACTIVE virtual network of the same project (which then cannot be deleted while they exist).
 */
final class NetworkRules {

    /** Types that reference a virtual network through their {@code network} setting. */
    static final Set<String> ATTACHED = Set.of(ResourceCatalog.NETWORK_SUBNET, ResourceCatalog.NETWORK_FIREWALL_RULE,
        ResourceCatalog.NETWORK_PUBLIC_IP);

    private NetworkRules() {
    }

    /** Throws InvalidSpecException when the (already normalized) spec breaks a rule. */
    static void validate(String type, Map<String, Object> spec) {
        for (String field : List.of("cidr", "source")) {
            if (spec.get(field) instanceof String cidr && !canonical(cidr)) {
                throw new ResourceTypeSpec.InvalidSpecException("'" + field + "' " + cidr
                    + " has host bits set; use the network address (e.g. " + networkAddress(cidr) + ")");
            }
        }
        if (ResourceCatalog.NETWORK_FIREWALL_RULE.equals(type)
                && ((Number) spec.get("portFrom")).intValue() > ((Number) spec.get("portTo")).intValue()) {
            throw new ResourceTypeSpec.InvalidSpecException("'portFrom' must not be greater than 'portTo'");
        }
    }

    /** Checks the attached resource against its parent network's spec. */
    static void validateAgainstNetwork(String type, Map<String, Object> spec, Map<String, Object> networkSpec) {
        if (ResourceCatalog.NETWORK_SUBNET.equals(type)
                && !contains((String) networkSpec.get("cidr"), (String) spec.get("cidr"))) {
            throw new ResourceTypeSpec.InvalidSpecException("Subnet " + spec.get("cidr") + " is not inside network "
                + spec.get("network") + " (" + networkSpec.get("cidr") + ")");
        }
    }

    static boolean canonical(String cidr) {
        long[] parsed = parse(cidr);
        return (parsed[0] & mask((int) parsed[1])) == parsed[0];
    }

    static boolean contains(String outer, String inner) {
        long[] o = parse(outer);
        long[] i = parse(inner);
        return i[1] >= o[1] && (i[0] & mask((int) o[1])) == (o[0] & mask((int) o[1]));
    }

    private static String networkAddress(String cidr) {
        long[] parsed = parse(cidr);
        long address = parsed[0] & mask((int) parsed[1]);
        return ((address >> 24) & 255) + "." + ((address >> 16) & 255) + "." + ((address >> 8) & 255) + "." + (address & 255)
            + "/" + parsed[1];
    }

    private static long mask(int prefix) {
        return prefix == 0 ? 0 : (0xFFFFFFFFL << (32 - prefix)) & 0xFFFFFFFFL;
    }

    /** [address, prefix]; the input already matched the CIDR pattern. */
    private static long[] parse(String cidr) {
        String[] parts = cidr.split("/");
        String[] octets = parts[0].split("\\.");
        long address = 0;
        for (String octet : octets) {
            address = (address << 8) | Integer.parseInt(octet);
        }
        return new long[] {address, Integer.parseInt(parts[1])};
    }
}
