package com.asaa.cloud.provisioning.oci;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Settings of the Oracle Cloud provider (PRV-04). Off unless switched on, and usable only when every required value is
 * present and valid. A wrong value never stops the application: {@link #problems()} names the variable to fix and
 * never its value. Nothing here is ever logged, and the class has no toString or getters that reach the API.
 */
@Component
public class OciSettings {

    /** Ceilings of the Always Free offer for each free shape; the owner can only go lower. */
    enum FreeShape {
        ARM("VM.Standard.A1.Flex", 2, 12, 2),
        MICRO("VM.Standard.E2.1.Micro", 1, 1, 2);

        final String shape;
        final int ocpusPerInstance;
        final int memoryPerInstance;
        final int instances;

        FreeShape(String shape, int ocpusPerInstance, int memoryPerInstance, int instances) {
            this.shape = shape;
            this.ocpusPerInstance = ocpusPerInstance;
            this.memoryPerInstance = memoryPerInstance;
            this.instances = instances;
        }

        /** Free total over all instances: the Arm allowance is shared, each micro instance has its own. */
        int ocpusInTotal() {
            return this == ARM ? ocpusPerInstance : ocpusPerInstance * instances;
        }

        int memoryInTotal() {
            return this == ARM ? memoryPerInstance : memoryPerInstance * instances;
        }
    }

    /** Oracle's smallest boot volume, and the largest one this adapter lets the owner allow (200 GB are free in total). */
    static final int MIN_BOOT_DISK_GB = 50;
    private static final int MAX_BOOT_DISK_GB = 100;

    private static final Pattern REGION = Pattern.compile("[a-z]{2,4}-[a-z]{3,20}-[0-9]{1,2}");
    private static final Pattern TENANCY = Pattern.compile("ocid1\\.tenancy\\.oc1\\.[A-Za-z0-9._-]{5,200}");
    private static final Pattern USER = Pattern.compile("ocid1\\.user\\.oc1\\.[A-Za-z0-9._-]{5,200}");
    private static final Pattern COMPARTMENT = Pattern.compile("ocid1\\.compartment\\.oc1\\.[A-Za-z0-9._-]{5,200}");
    private static final Pattern FINGERPRINT = Pattern.compile("[0-9a-f]{2}(:[0-9a-f]{2}){15}");
    private static final Pattern AVAILABILITY_DOMAIN = Pattern.compile("[A-Za-z0-9:_-]{3,100}");

    final boolean enabled;
    final String region;
    final String tenancyId;
    final String userId;
    final String fingerprint;
    final String compartmentId;
    final String availabilityDomain;
    final Set<UUID> organizations;
    final FreeShape shape;
    final int maxInstances;
    final int maxOcpus;
    final int maxMemoryGb;
    final int maxBootDiskGb;
    final PrivateKey privateKey;
    private final List<String> problems = new ArrayList<>();

    public OciSettings(@Value("${asaa.cloud.provisioning.oci.enabled:}") String enabled,
                       @Value("${asaa.cloud.provisioning.oci.region:}") String region,
                       @Value("${asaa.cloud.provisioning.oci.tenancy-id:}") String tenancyId,
                       @Value("${asaa.cloud.provisioning.oci.user-id:}") String userId,
                       @Value("${asaa.cloud.provisioning.oci.key-fingerprint:}") String fingerprint,
                       @Value("${asaa.cloud.provisioning.oci.private-key:}") String privateKey,
                       @Value("${asaa.cloud.provisioning.oci.private-key-file:}") String privateKeyFile,
                       @Value("${asaa.cloud.provisioning.oci.compartment-id:}") String compartmentId,
                       @Value("${asaa.cloud.provisioning.oci.allowed-organizations:}") String organizations,
                       @Value("${asaa.cloud.provisioning.oci.availability-domain:}") String availabilityDomain,
                       @Value("${asaa.cloud.provisioning.oci.shape:}") String shape,
                       @Value("${asaa.cloud.provisioning.oci.max-instances:}") String maxInstances,
                       @Value("${asaa.cloud.provisioning.oci.max-ocpus:}") String maxOcpus,
                       @Value("${asaa.cloud.provisioning.oci.max-memory-gb:}") String maxMemoryGb,
                       @Value("${asaa.cloud.provisioning.oci.max-boot-disk-gb:}") String maxBootDiskGb) {
        this.enabled = "true".equalsIgnoreCase(clean(enabled));
        this.region = matching("ASAA_OCI_REGION", region, REGION);
        this.tenancyId = matching("ASAA_OCI_TENANCY_ID", tenancyId, TENANCY);
        this.userId = matching("ASAA_OCI_USER_ID", userId, USER);
        this.fingerprint = matching("ASAA_OCI_KEY_FINGERPRINT", clean(fingerprint).toLowerCase(java.util.Locale.ROOT), FINGERPRINT);
        this.compartmentId = compartment(clean(compartmentId));
        this.privateKey = key(clean(privateKey), clean(privateKeyFile));
        this.organizations = organizations(clean(organizations));
        this.availabilityDomain = clean(availabilityDomain).isEmpty() ? ""
            : matching("ASAA_OCI_AVAILABILITY_DOMAIN", availabilityDomain, AVAILABILITY_DOMAIN);
        this.shape = shape(clean(shape));
        this.maxInstances = number("ASAA_OCI_MAX_INSTANCES", maxInstances, 1, 1, this.shape.instances);
        this.maxOcpus = number("ASAA_OCI_MAX_OCPUS", maxOcpus, Math.min(2, this.shape.ocpusInTotal()), 1, this.shape.ocpusInTotal());
        this.maxMemoryGb = number("ASAA_OCI_MAX_MEMORY_GB", maxMemoryGb, Math.min(12, this.shape.memoryInTotal()), 1, this.shape.memoryInTotal());
        this.maxBootDiskGb = number("ASAA_OCI_MAX_BOOT_DISK_GB", maxBootDiskGb, MIN_BOOT_DISK_GB, MIN_BOOT_DISK_GB, MAX_BOOT_DISK_GB);
    }

    /** What is missing or wrong, naming variables but never values; empty when the provider can be used. */
    public List<String> problems() {
        return List.copyOf(problems);
    }

    public boolean usable() {
        return enabled && problems.isEmpty();
    }

    /** One sentence for administrators: what it takes to connect Oracle Cloud. */
    public String setupHint() {
        if (!enabled) {
            return "To create real ones, connect Oracle Cloud on the server (ASAA_OCI_ENABLED; steps in docs/ORACLE-PROVIDER.md)";
        }
        return problems.isEmpty() ? "Oracle Cloud is connected"
            : "Oracle Cloud is switched on but not ready: " + String.join("; ", problems);
    }

    private static String clean(String value) {
        return value == null ? "" : value.strip();
    }

    private String matching(String variable, String value, Pattern pattern) {
        String v = clean(value);
        if (v.isEmpty()) {
            problems.add("set " + variable);
        } else if (!pattern.matcher(v).matches()) {
            problems.add(variable + " does not have the expected form");
        }
        return v;
    }

    /** A tenancy OCID here would mean the root compartment, where other workloads live: always refused. */
    private String compartment(String value) {
        if (value.startsWith("ocid1.tenancy.") || (!value.isEmpty() && value.equals(tenancyId))) {
            problems.add("ASAA_OCI_COMPARTMENT_ID is the tenancy root; use a compartment made only for ASAA Cloud");
            return value;
        }
        return matching("ASAA_OCI_COMPARTMENT_ID", value, COMPARTMENT);
    }

    private PrivateKey key(String content, String file) {
        if (content.isEmpty() && file.isEmpty()) {
            problems.add("set ASAA_OCI_PRIVATE_KEY (or ASAA_OCI_PRIVATE_KEY_FILE)");
            return null;
        }
        String variable = content.isEmpty() ? "ASAA_OCI_PRIVATE_KEY_FILE" : "ASAA_OCI_PRIVATE_KEY";
        if (!enabled) {
            return null; // switched off: do not even open the key
        }
        try {
            if (content.isEmpty()) {
                Path path = Path.of(file);
                if (Files.size(path) > 20_000) {
                    throw new IOException("too large");
                }
                content = Files.readString(path);
            }
            return PemKeys.rsaPrivateKey(content);
        } catch (IOException | RuntimeException e) {
            // The exception is dropped on purpose: it could quote the path or part of the key.
            problems.add(variable + " cannot be read as an RSA private key (PEM, 2048 bits or more, without a passphrase)");
            return null;
        }
    }

    /** Creating real machines is limited to named organizations: anybody who can sign in can create an organization. */
    private Set<UUID> organizations(String value) {
        Set<UUID> ids = new HashSet<>();
        try {
            Arrays.stream(value.split(",")).map(String::strip).filter(s -> !s.isEmpty()).map(UUID::fromString).forEach(ids::add);
        } catch (IllegalArgumentException e) {
            problems.add("ASAA_OCI_ALLOWED_ORGANIZATIONS must list organization ids separated by commas");
            return Set.of();
        }
        if (ids.isEmpty()) {
            problems.add("set ASAA_OCI_ALLOWED_ORGANIZATIONS");
        }
        return Set.copyOf(ids);
    }

    private FreeShape shape(String value) {
        if (value.isEmpty()) {
            return FreeShape.ARM;
        }
        for (FreeShape candidate : FreeShape.values()) {
            if (candidate.shape.equals(value)) {
                return candidate;
            }
        }
        problems.add("ASAA_OCI_SHAPE must be an Always Free shape: " + FreeShape.ARM.shape + " or " + FreeShape.MICRO.shape);
        return FreeShape.ARM;
    }

    private int number(String variable, String value, int fallback, int min, int max) {
        String v = clean(value);
        if (v.isEmpty()) {
            return fallback;
        }
        if (v.matches("[0-9]{1,4}") && Integer.parseInt(v) >= min && Integer.parseInt(v) <= max) {
            return Integer.parseInt(v);
        }
        problems.add(variable + " must be a whole number from " + min + " to " + max + " (the Always Free limit)");
        return fallback;
    }
}
