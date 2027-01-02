package com.asaa.cloud.provisioning.oci;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.asaa.cloud.provisioning.OperationKind;
import com.asaa.cloud.provisioning.ProviderAdapter;
import com.asaa.cloud.provisioning.ResourceCatalog;
import com.asaa.cloud.provisioning.ResourceTypeSpec;
import com.asaa.cloud.provisioning.ResourceTypeSpec.Field;

import tools.jackson.databind.JsonNode;

/**
 * Oracle Cloud Infrastructure adapter (PRV-04): real machines, networks, subnets and incoming firewall rules, only in
 * one dedicated compartment, only Always Free shapes and only for the organizations the operator lists.
 * <p>
 * Every object it creates carries the ASAA resource id as a tag. It looks resources up by that tag before creating
 * (so a repeated call never makes a second one) and never changes or deletes anything without it: the same Oracle
 * account may hold machines that have nothing to do with ASAA Cloud.
 * <p>
 * Mapping: a virtual network is a VCN with an internet gateway, a default route to it, no open incoming port, and one
 * network security group; a firewall rule is one rule in that group; every machine of the network joins the group.
 */
@Component
public class OciProvider implements ProviderAdapter {

    public static final String ID = "oci";

    static final String TAG_OWNER = "asaa-managed-by";
    static final String TAG_OWNER_VALUE = "asaa-cloud";
    static final String TAG_RESOURCE = "asaa-resource-id";

    private static final Logger log = LoggerFactory.getLogger(OciProvider.class);
    private static final String IMAGE = "ubuntu-24.04";
    private static final String ANYWHERE = "0.0.0.0/0";
    private static final Set<String> GONE = Set.of("TERMINATED", "DELETED");
    /** Below the worker's 30 s per call, so this adapter stops by itself between two steps. */
    private static final Duration CALL_BUDGET = Duration.ofSeconds(22);
    private static final Duration HEALTH_OK_TTL = Duration.ofMinutes(5);
    private static final Duration HEALTH_FAILED_TTL = Duration.ofMinutes(1);
    private static final Map<String, String> PROTOCOLS = Map.of("icmp", "1", "tcp", "6", "udp", "17", "all", "all");

    private final OciSettings settings;
    private final OciClient client;
    /** Changed by tests only. */
    Duration callBudget = CALL_BUDGET;
    private Instant healthUntil = Instant.EPOCH;
    private Health health;

    @Autowired
    OciProvider(OciSettings settings) {
        this(settings, settings.usable() ? new OciClient(settings) : null);
        if (settings.enabled && !settings.usable()) {
            log.warn("{}", settings.setupHint());
        }
    }

    OciProvider(OciSettings settings, OciClient client) {
        this.settings = settings;
        this.client = client;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Oracle Cloud";
    }

    @Override
    public boolean simulated() {
        return false;
    }

    @Override
    public boolean available() {
        return settings.usable();
    }

    @Override
    public boolean serves(UUID organizationId) {
        return organizationId != null && settings.organizations.contains(organizationId);
    }

    /** Reserved public IPs are left out: they are not part of Oracle's published Always Free list. */
    @Override
    public Set<String> supportedTypes() {
        return Set.of(ResourceCatalog.COMPUTE_VM, ResourceCatalog.NETWORK_VPC, ResourceCatalog.NETWORK_SUBNET,
            ResourceCatalog.NETWORK_FIREWALL_RULE);
    }

    @Override
    public boolean mayLeaveRemains() {
        return true;
    }

    // ---------- what is offered ----------

    private int maxOcpusPerMachine() {
        return Math.min(settings.maxOcpus, settings.shape.ocpusPerInstance);
    }

    private int maxMemoryPerMachine() {
        return Math.min(settings.maxMemoryGb, settings.shape.memoryPerInstance);
    }

    @Override
    public ResourceTypeSpec offer(ResourceTypeSpec base) {
        return switch (base.type()) {
            case ResourceCatalog.COMPUTE_VM -> new ResourceTypeSpec(base.type(), base.displayName(),
                "A Linux virtual machine on Oracle Cloud (Always Free, " + settings.shape.shape + ").", List.of(
                Field.choice("image", "Operating system image", List.of(IMAGE), IMAGE),
                Field.integer("vcpus", "Virtual CPUs", 1, maxOcpusPerMachine(), 1),
                Field.integer("memoryGb", "Memory in GiB", 1, maxMemoryPerMachine(), Math.min(6, maxMemoryPerMachine())),
                Field.integer("diskGb", "Boot disk in GB", OciSettings.MIN_BOOT_DISK_GB, settings.maxBootDiskGb, OciSettings.MIN_BOOT_DISK_GB),
                ResourceCatalog.VM_SUBNET, ResourceCatalog.VM_SSH_KEY,
                Field.bool("publicAddress", ResourceCatalog.VM_PUBLIC_ADDRESS.description(), true)));
            case ResourceCatalog.NETWORK_FIREWALL_RULE -> new ResourceTypeSpec(base.type(), base.displayName(),
                "Allows incoming traffic to the machines of a virtual network. Everything else that comes in is blocked; "
                    + "outgoing traffic is allowed.",
                base.fields().stream().map(f -> switch (f.name()) {
                    case "direction" -> Field.choice(f.name(), f.description(), List.of("ingress"), "ingress");
                    case "action" -> Field.choice(f.name(), f.description(), List.of("allow"), "allow");
                    default -> f;
                }).toList());
            default -> base;
        };
    }

    @Override
    public String refusal(String type, Map<String, Object> spec) {
        switch (type) {
            case ResourceCatalog.COMPUTE_VM -> {
                if (spec.get("image") != null && !IMAGE.equals(spec.get("image"))) {
                    return "Oracle Cloud does not provide " + spec.get("image") + " as a ready image; choose " + IMAGE;
                }
                if (above(spec.get("vcpus"), maxOcpusPerMachine()) || above(spec.get("memoryGb"), maxMemoryPerMachine())) {
                    return "Only free Oracle machines are allowed here: at most " + maxOcpusPerMachine() + " vCPU and "
                        + maxMemoryPerMachine() + " GiB memory";
                }
                if (above(spec.get("diskGb"), settings.maxBootDiskGb)
                        || spec.get("diskGb") instanceof Number n && n.longValue() < OciSettings.MIN_BOOT_DISK_GB) {
                    return "The boot disk of an Oracle machine must be " + range(OciSettings.MIN_BOOT_DISK_GB, settings.maxBootDiskGb) + " GB";
                }
            }
            case ResourceCatalog.NETWORK_FIREWALL_RULE -> {
                if ("deny".equals(spec.get("action"))) {
                    return "Oracle Cloud has only allow rules: incoming traffic is blocked unless a rule allows it. "
                        + "Remove the allow rule instead of adding a deny rule";
                }
                if ("egress".equals(spec.get("direction"))) {
                    return "Outgoing traffic is already allowed on Oracle networks; only incoming (ingress) rules can be added";
                }
                boolean ports = !"icmp".equals(spec.get("protocol")) && !"all".equals(spec.get("protocol"));
                if (ports && !allPorts(spec) && intOf(spec.get("portFrom"), 0) == 0) {
                    return "The first port must be at least 1 (or leave both ports at 0 and 65535 for all ports)";
                }
            }
            case ResourceCatalog.NETWORK_VPC, ResourceCatalog.NETWORK_SUBNET -> {
                if (spec.get("cidr") instanceof String cidr && cidr.matches(".*/[0-9]{1,2}")) {
                    int prefix = Integer.parseInt(cidr.substring(cidr.indexOf('/') + 1));
                    if (prefix < 16 || prefix > 30) {
                        return "Oracle networks and subnets must be between /16 and /30";
                    }
                }
            }
            default -> {
                return null;
            }
        }
        return null;
    }

    private static String range(int from, int to) {
        return from == to ? String.valueOf(from) : from + " to " + to;
    }

    private static boolean above(Object value, int max) {
        return value instanceof Number n && n.longValue() > max;
    }

    private static int intOf(Object value, int fallback) {
        return value instanceof Number n ? n.intValue() : fallback;
    }

    private static boolean allPorts(Map<String, Object> spec) {
        return intOf(spec.get("portFrom"), 0) == 0 && intOf(spec.get("portTo"), 65535) == 65535;
    }

    @Override
    public String limitReached(String type, Map<String, Object> spec, Supplier<List<Map<String, Object>>> existing) {
        if (!ResourceCatalog.COMPUTE_VM.equals(type)) {
            return null;
        }
        List<Map<String, Object>> machines = existing.get();
        return overLimit(machines.size(), sum(machines, "vcpus"), sum(machines, "memoryGb"), spec);
    }

    private static double sum(List<Map<String, Object>> machines, String field) {
        return machines.stream().mapToInt(m -> intOf(m.get(field), 0)).sum();
    }

    private String overLimit(int count, double ocpus, double memoryGb, Map<String, Object> spec) {
        if (count + 1 > settings.maxInstances || ocpus + intOf(spec.get("vcpus"), 1) > settings.maxOcpus
                || memoryGb + intOf(spec.get("memoryGb"), 1) > settings.maxMemoryGb) {
            return "The free Oracle Cloud allowance is used up (" + settings.maxInstances + (settings.maxInstances == 1
                ? " machine, " : " machines, ") + settings.maxOcpus + " vCPU and " + settings.maxMemoryGb
                + " GiB in total, across all organizations). Delete a machine, or a failed one, first";
        }
        return null;
    }

    // ---------- health ----------

    /** One cheap signed read of our own compartment, remembered for minutes because the platform status is public. */
    @Override
    public synchronized Health health() {
        if (Instant.now().isBefore(healthUntil)) {
            return health;
        }
        try {
            client.session(Duration.ofSeconds(4)).first("/vcns", Map.of("compartmentId", settings.compartmentId, "limit", "1"));
            health = new Health(true, "Oracle Cloud accepts the server's key for its compartment; only listed organizations create there");
        } catch (OciException e) {
            health = new Health(false, e.getMessage());
        }
        healthUntil = Instant.now().plus(health.ok() ? HEALTH_OK_TTL : HEALTH_FAILED_TTL);
        return health;
    }

    // ---------- operations ----------

    private interface Work {
        Outcome run(OciClient.Session oracle);
    }

    private Outcome attempt(boolean waitForConflicts, Work work) {
        if (!available()) {
            return Outcome.retryLater("Oracle Cloud is not configured");
        }
        try {
            return work.run(client.session(callBudget));
        } catch (OciException.OutOfTime e) {
            return Outcome.outOfTime(e.getMessage());
        } catch (OciException e) {
            if (waitForConflicts && (e.status == 409 || e.status == 412) && !"InvalidatedRetryToken".equals(e.code)) {
                return Outcome.inProgress("Waiting for Oracle Cloud to release related resources");
            }
            return e.retryable ? Outcome.retryLater(e.getMessage(), e.obstacle, e.retryAfter) : Outcome.failed(e.getMessage());
        }
    }

    @Override
    public Outcome provision(Request request) {
        if (!serves(request.organizationId())) {
            return Outcome.failed("This organization may not create resources on Oracle Cloud");
        }
        String refusal = refusal(request.type(), request.spec());
        if (refusal != null) {
            return Outcome.failed(refusal);
        }
        return attempt(false, oracle -> switch (request.type()) {
            case ResourceCatalog.NETWORK_VPC -> createNetwork(oracle, request);
            case ResourceCatalog.NETWORK_SUBNET -> createSubnet(oracle, request);
            case ResourceCatalog.NETWORK_FIREWALL_RULE -> createRule(oracle, request);
            case ResourceCatalog.COMPUTE_VM -> createMachine(oracle, request);
            default -> Outcome.failed("Oracle Cloud does not provide " + request.type());
        });
    }

    /** Reads only. Whatever goes wrong, a refusal by Oracle included, means "not known", never "does not exist". */
    @Override
    public Outcome findCreated(Request request) {
        if (!available()) {
            return Outcome.retryLater("Oracle Cloud is not configured");
        }
        UUID id = request.resourceId();
        try {
            OciClient.Session oracle = client.session(callBudget);
            return switch (request.type()) {
                case ResourceCatalog.COMPUTE_VM -> {
                    JsonNode machine = own(oracle.list("/instances", compartment()), id);
                    yield machine == null ? Outcome.failed(null) : started(oracle, request, machine);
                }
                case ResourceCatalog.NETWORK_SUBNET -> {
                    JsonNode subnet = live(oracle, "/subnets", compartment(), id);
                    yield subnet == null ? Outcome.failed(null) : finished(subnet, "subnet");
                }
                // A network has several parts that only creating it again would complete.
                case ResourceCatalog.NETWORK_VPC -> live(oracle, "/vcns", compartment(), id) == null ? Outcome.failed(null)
                    : Outcome.inProgress("The network may be incomplete");
                case ResourceCatalog.NETWORK_FIREWALL_RULE -> findRule(oracle, request);
                default -> Outcome.failed(null);
            };
        } catch (OciException e) {
            return Outcome.retryLater(e.getMessage());
        }
    }

    /** Refused: without the ASAA resource id nothing at Oracle can be recognised as ours. */
    @Override
    public Outcome deprovision(String providerResourceId, String type) {
        return Outcome.failed("Oracle Cloud resources can only be removed together with their ASAA resource id");
    }

    @Override
    public Outcome deprovision(Request request, String providerResourceId) {
        return attempt(true, oracle -> switch (request.type()) {
            case ResourceCatalog.NETWORK_VPC -> deleteNetwork(oracle, request, providerResourceId);
            case ResourceCatalog.NETWORK_SUBNET -> delete(oracle, "/subnets", request.resourceId(), providerResourceId, Map.of());
            case ResourceCatalog.NETWORK_FIREWALL_RULE -> deleteRule(oracle, request, providerResourceId);
            case ResourceCatalog.COMPUTE_VM -> delete(oracle, "/instances", request.resourceId(), providerResourceId,
                Map.of("preserveBootVolume", "false"));
            default -> Outcome.failed("Oracle Cloud does not provide " + request.type());
        });
    }

    private Map<String, String> tags(UUID organizationId, UUID projectId, UUID resourceId) {
        return Map.of(TAG_OWNER, TAG_OWNER_VALUE, TAG_RESOURCE, resourceId.toString(),
            "asaa-organization-id", organizationId.toString(), "asaa-project-id", projectId.toString());
    }

    /** Our compartment, our tag, and exactly this ASAA resource. Checked before anything is used, changed or deleted. */
    private boolean ours(JsonNode node, UUID resourceId) {
        JsonNode tags = node.path("freeformTags");
        return settings.compartmentId.equals(text(node, "compartmentId"))
            && TAG_OWNER_VALUE.equals(text(tags, TAG_OWNER))
            && resourceId.toString().equals(text(tags, TAG_RESOURCE));
    }

    private static String text(JsonNode node, String field) {
        return node.path(field).asString("");
    }

    private static String state(JsonNode node) {
        return text(node, "lifecycleState");
    }

    private Map<String, String> compartment(String... more) {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("compartmentId", settings.compartmentId);
        for (int i = 0; i < more.length; i += 2) {
            query.put(more[i], more[i + 1]);
        }
        return query;
    }

    private List<JsonNode> tagged(OciClient.Session oracle, String collection, Map<String, String> query, UUID resourceId) {
        return oracle.list(collection, query).stream().filter(n -> ours(n, resourceId)).toList();
    }

    private JsonNode live(OciClient.Session oracle, String collection, Map<String, String> query, UUID resourceId) {
        return tagged(oracle, collection, query, resourceId).stream().filter(n -> !GONE.contains(state(n))).findFirst().orElse(null);
    }

    /** The existing object with our tag, or a new one. The retry token makes Oracle return the first one if a reply was lost. */
    private JsonNode findOrCreate(OciClient.Session oracle, String collection, Map<String, String> query, Request request,
                                  UUID tagId, String suffix, Map<String, Object> details) {
        JsonNode found = live(oracle, collection, query, tagId);
        if (found != null) {
            return found;
        }
        Map<String, Object> body = new HashMap<>(details);
        body.put("compartmentId", settings.compartmentId);
        body.put("displayName", "asaa-" + request.name());
        body.put("freeformTags", tags(request.organizationId(), request.projectId(), tagId));
        return oracle.post(collection, Map.of(), body, "asaa-" + tagId + "-" + suffix);
    }

    private Outcome finished(JsonNode node, String what) {
        return switch (state(node)) {
            case "AVAILABLE" -> Outcome.ok(text(node, "id"));
            case "TERMINATING", "TERMINATED" -> Outcome.failed("Oracle Cloud removed the " + what + " while it was being created");
            default -> Outcome.inProgress("Waiting for Oracle Cloud to finish the " + what);
        };
    }

    // ---------- networks ----------

    private Outcome createNetwork(OciClient.Session oracle, Request request) {
        UUID id = request.resourceId();
        JsonNode vcn = findOrCreate(oracle, "/vcns", compartment(), request, id, "vcn",
            Map.of("cidrBlocks", List.of(request.spec().get("cidr"))));
        Outcome ready = finished(vcn, "network");
        if (!ready.succeeded()) {
            return ready;
        }
        String vcnId = text(vcn, "id");
        closeDefaultPorts(oracle, vcn);
        JsonNode gateway = findOrCreate(oracle, "/internetGateways", compartment("vcnId", vcnId), request, id, "igw",
            Map.of("vcnId", vcnId, "isEnabled", true));
        setDefaultRoute(oracle, vcn, List.of(Map.of("destination", ANYWHERE, "destinationType", "CIDR_BLOCK",
            "networkEntityId", text(gateway, "id"))));
        JsonNode group = findOrCreate(oracle, "/networkSecurityGroups", compartment("vcnId", vcnId), request, id, "nsg",
            Map.of("vcnId", vcnId));
        Outcome groupReady = finished(group, "network");
        return groupReady.succeeded() ? Outcome.ok(vcnId) : groupReady;
    }

    /**
     * Oracle's default security list lets SSH in from everywhere. Only ASAA firewall rules may open a port, so its
     * incoming rules go, except the ICMP "fragmentation needed" ones that connections rely on.
     */
    private void closeDefaultPorts(OciClient.Session oracle, JsonNode vcn) {
        OciClient.Reply list = oracle.get("/securityLists", text(vcn, "defaultSecurityListId"));
        requireInside(list.body(), vcn);
        List<JsonNode> rules = list.body().path("ingressSecurityRules").valueStream().toList();
        List<JsonNode> keep = rules.stream()
            .filter(r -> "1".equals(text(r, "protocol")) && r.path("icmpOptions").path("type").asInt(-1) == 3).toList();
        if (keep.size() != rules.size()) {
            oracle.put("/securityLists", text(list.body(), "id"), Map.of("ingressSecurityRules", keep), list.etag());
        }
    }

    private void setDefaultRoute(OciClient.Session oracle, JsonNode vcn, List<Map<String, String>> rules) {
        OciClient.Reply table = oracle.get("/routeTables", text(vcn, "defaultRouteTableId"));
        requireInside(table.body(), vcn);
        JsonNode current = table.body().path("routeRules");
        boolean same = current.size() == rules.size()
            && (rules.isEmpty() || rules.getFirst().get("networkEntityId").equals(text(current.path(0), "networkEntityId")));
        if (!same) {
            oracle.put("/routeTables", text(table.body(), "id"), Map.of("routeRules", rules), table.etag());
        }
    }

    /** The default lists have no ASAA tag; they are ours because they belong to the network that has it. */
    private void requireInside(JsonNode part, JsonNode vcn) {
        if (!text(vcn, "id").equals(text(part, "vcnId")) || !settings.compartmentId.equals(text(part, "compartmentId"))) {
            throw notOurs();
        }
    }

    private static OciException notOurs() {
        return new OciException(0, "NotOurs", "The Oracle Cloud resource does not belong to this ASAA resource; it was left untouched", false);
    }

    private Outcome deleteNetwork(OciClient.Session oracle, Request request, String storedId) {
        JsonNode vcn = live(oracle, "/vcns", compartment(), request.resourceId());
        if (vcn != null && !"TERMINATING".equals(state(vcn))) {
            String vcnId = text(vcn, "id");
            for (String part : List.of("/networkSecurityGroups", "/internetGateways")) {
                if (part.equals("/internetGateways")) {
                    setDefaultRoute(oracle, vcn, List.of()); // a gateway in use by a route cannot be deleted
                }
                for (JsonNode node : tagged(oracle, part, compartment("vcnId", vcnId), request.resourceId())) {
                    remove(oracle, part, node, request.resourceId(), Map.of());
                }
            }
        }
        return delete(oracle, "/vcns", request.resourceId(), storedId, Map.of());
    }

    private Outcome createSubnet(OciClient.Session oracle, Request request) {
        JsonNode vcn = parent(oracle, "/vcns", request, "network");
        JsonNode subnet = findOrCreate(oracle, "/subnets", compartment("vcnId", text(vcn, "id")), request, request.resourceId(), "subnet",
            Map.of("vcnId", text(vcn, "id"), "cidrBlock", request.spec().get("cidr"), "prohibitPublicIpOnVnic", false));
        return finished(subnet, "subnet");
    }

    /** The network or subnet the request depends on, verified to be the one ASAA created for it. */
    private JsonNode parent(OciClient.Session oracle, String collection, Request request, String role) {
        Reference reference = request.references().get(role);
        if (reference == null || reference.providerResourceId() == null) {
            throw new OciException(0, "NoParent", "The " + role + " of this resource does not exist at Oracle Cloud", false);
        }
        JsonNode node = oracle.get(collection, reference.providerResourceId()).body();
        if (!ours(node, reference.resourceId())) {
            throw notOurs();
        }
        return node;
    }

    // ---------- firewall rules ----------

    private JsonNode group(OciClient.Session oracle, Request request, String vcnId) {
        return live(oracle, "/networkSecurityGroups", compartment("vcnId", vcnId), request.references().get("network").resourceId());
    }

    private static String marker(UUID resourceId) {
        return "asaa:" + resourceId;
    }

    private List<JsonNode> rulesOf(OciClient.Session oracle, String groupId, UUID resourceId) {
        return oracle.list("/networkSecurityGroups/" + OciClient.ocid(groupId) + "/securityRules", Map.of()).stream()
            .filter(r -> marker(resourceId).equals(text(r, "description"))).toList();
    }

    /** Adding rules has no retry token, so the rule carries its ASAA id and is looked for first. */
    private Outcome createRule(OciClient.Session oracle, Request request) {
        JsonNode group = group(oracle, request, text(parent(oracle, "/vcns", request, "network"), "id"));
        if (group == null) {
            return Outcome.failed("The network has no ASAA firewall group at Oracle Cloud");
        }
        String groupId = text(group, "id");
        List<JsonNode> rules = rulesOf(oracle, groupId, request.resourceId());
        if (rules.isEmpty()) {
            Map<String, Object> spec = request.spec();
            String protocol = String.valueOf(spec.get("protocol"));
            Map<String, Object> rule = new HashMap<>(Map.of("direction", "INGRESS", "protocol", PROTOCOLS.get(protocol),
                "source", spec.get("source"), "sourceType", "CIDR_BLOCK", "isStateless", false,
                "description", marker(request.resourceId())));
            if ((protocol.equals("tcp") || protocol.equals("udp")) && !allPorts(spec)) {
                rule.put(protocol + "Options", Map.of("destinationPortRange", Map.of("min", spec.get("portFrom"), "max", spec.get("portTo"))));
            }
            oracle.post("/networkSecurityGroups/" + OciClient.ocid(groupId) + "/actions/addSecurityRules", Map.of(),
                Map.of("securityRules", List.of(rule)), null);
            rules = rulesOf(oracle, groupId, request.resourceId());
        }
        return rules.isEmpty() ? Outcome.inProgress("Waiting for Oracle Cloud to show the firewall rule")
            : Outcome.ok(groupId + "/" + text(rules.getFirst(), "id"));
    }

    private Outcome findRule(OciClient.Session oracle, Request request) {
        if (request.references().get("network") == null) {
            return Outcome.retryLater("The network of this rule is not known any more");
        }
        JsonNode vcn = live(oracle, "/vcns", compartment(), request.references().get("network").resourceId());
        JsonNode group = vcn == null ? null : group(oracle, request, text(vcn, "id"));
        List<JsonNode> rules = group == null ? List.of() : rulesOf(oracle, text(group, "id"), request.resourceId());
        return rules.isEmpty() ? Outcome.failed(null) : Outcome.ok(text(group, "id") + "/" + text(rules.getFirst(), "id"));
    }

    private Outcome deleteRule(OciClient.Session oracle, Request request, String storedId) {
        if (request.references().get("network") == null) {
            return Outcome.failed("The network of this rule is not known any more; remove the rule in the Oracle console");
        }
        JsonNode vcn = live(oracle, "/vcns", compartment(), request.references().get("network").resourceId());
        JsonNode group = vcn == null ? null : group(oracle, request, text(vcn, "id"));
        if (group == null) {
            return Outcome.ok(storedId); // the whole network is gone, and its rules with it
        }
        String groupId = text(group, "id");
        List<String> ids = rulesOf(oracle, groupId, request.resourceId()).stream().map(r -> text(r, "id")).toList();
        if (!ids.isEmpty()) {
            oracle.post("/networkSecurityGroups/" + OciClient.ocid(groupId) + "/actions/removeSecurityRules", Map.of(),
                Map.of("securityRuleIds", ids), null);
        }
        return Outcome.ok(storedId);
    }

    // ---------- machines ----------

    private Outcome createMachine(OciClient.Session oracle, Request request) {
        List<JsonNode> machines = oracle.list("/instances", compartment());
        JsonNode machine = own(machines, request.resourceId());
        if (machine == null) {
            // Counts every machine in the compartment, also ones ASAA did not create: they share the free allowance.
            List<JsonNode> counted = machines.stream().filter(m -> !GONE.contains(state(m))).toList();
            String limit = overLimit(counted.size(), total(counted, "ocpus"), total(counted, "memoryInGBs"), request.spec());
            if (limit != null) {
                return Outcome.failed(limit);
            }
            machine = launch(oracle, request);
        }
        return started(oracle, request, machine);
    }

    /** This resource's machine: the live one if there is one, otherwise one that has ended, or null. */
    private JsonNode own(List<JsonNode> machines, UUID resourceId) {
        List<JsonNode> own = machines.stream().filter(m -> ours(m, resourceId)).toList();
        return own.stream().filter(m -> !GONE.contains(state(m))).findFirst().orElse(own.isEmpty() ? null : own.getFirst());
    }

    private Outcome started(OciClient.Session oracle, Request request, JsonNode machine) {
        switch (state(machine)) {
            case "RUNNING" -> {
                boolean wantsPublic = Boolean.TRUE.equals(request.spec().get("publicAddress"));
                String address = address(oracle, text(machine, "id"), wantsPublic);
                return address == null ? Outcome.inProgress("Waiting for the machine's address")
                    : Outcome.ok(text(machine, "id"), address);
            }
            case "TERMINATING", "TERMINATED" -> {
                return Outcome.failed("Oracle Cloud ended the machine while it was starting, usually because no free machine "
                    + "was available. Delete this one and try again later");
            }
            default -> {
                return Outcome.inProgress("Waiting for Oracle Cloud to start the machine");
            }
        }
    }

    private static double total(List<JsonNode> machines, String field) {
        return machines.stream().mapToDouble(m -> m.path("shapeConfig").path(field).asDouble(0)).sum();
    }

    private JsonNode launch(OciClient.Session oracle, Request request) {
        Map<String, Object> spec = request.spec();
        JsonNode subnet = parent(oracle, "/subnets", request, "subnet");
        JsonNode group = request.references().get("network") == null ? null : group(oracle, request, text(subnet, "vcnId"));
        if (group == null) {
            throw new OciException(0, "NoGroup", "The machine's network has no ASAA firewall group at Oracle Cloud", false);
        }
        Map<String, Object> body = new HashMap<>();
        body.put("compartmentId", settings.compartmentId);
        body.put("availabilityDomain", availabilityDomain(oracle));
        body.put("displayName", "asaa-" + request.name());
        body.put("freeformTags", tags(request.organizationId(), request.projectId(), request.resourceId()));
        body.put("shape", settings.shape.shape);
        if (settings.shape == OciSettings.FreeShape.ARM) {
            // On Oracle's Arm machines one OCPU is one virtual CPU.
            body.put("shapeConfig", Map.of("ocpus", spec.get("vcpus"), "memoryInGBs", spec.get("memoryGb")));
        }
        body.put("sourceDetails", Map.of("sourceType", "image", "imageId", imageId(oracle),
            "bootVolumeSizeInGBs", spec.get("diskGb"), "bootVolumeVpusPerGB", 10));
        body.put("createVnicDetails", Map.of("subnetId", text(subnet, "id"), "nsgIds", List.of(text(group, "id")),
            "assignPublicIp", Boolean.TRUE.equals(spec.get("publicAddress"))));
        body.put("metadata", Map.of("ssh_authorized_keys", spec.get("sshPublicKey")));
        body.put("instanceOptions", Map.of("areLegacyImdsEndpointsDisabled", true));
        return oracle.post("/instances", Map.of(), body, "asaa-" + request.resourceId() + "-vm");
    }

    private String availabilityDomain(OciClient.Session oracle) {
        if (!settings.availabilityDomain.isEmpty()) {
            return settings.availabilityDomain;
        }
        return oracle.listIdentity("/availabilityDomains", compartment()).stream().map(d -> text(d, "name"))
            .filter(n -> !n.isEmpty()).findFirst()
            .orElseThrow(() -> new OciException(0, "NoDomain", "Oracle Cloud lists no availability domain for this account", false));
    }

    /** The newest Ubuntu image published by Oracle for the shape: platform images have no compartment, custom ones do. */
    private String imageId(OciClient.Session oracle) {
        return oracle.list("/images", compartment("operatingSystem", "Canonical Ubuntu", "operatingSystemVersion", "24.04",
                "shape", settings.shape.shape, "lifecycleState", "AVAILABLE", "sortBy", "TIMECREATED", "sortOrder", "DESC")).stream()
            .filter(i -> text(i, "compartmentId").isEmpty() && "24.04".equals(text(i, "operatingSystemVersion")))
            .map(i -> text(i, "id")).findFirst()
            .orElseThrow(() -> new OciException(0, "NoImage", "Oracle Cloud offers no " + IMAGE + " image for the free machine type", false));
    }

    /** The public address, or the private one when no public one was asked for; null while it is not there yet. */
    private String address(OciClient.Session oracle, String machineId, boolean wantsPublic) {
        for (JsonNode attachment : oracle.list("/vnicAttachments", compartment("instanceId", machineId))) {
            if ("ATTACHED".equals(state(attachment)) && machineId.equals(text(attachment, "instanceId"))) {
                String address = text(oracle.get("/vnics", text(attachment, "vnicId")).body(), wantsPublic ? "publicIp" : "privateIp");
                return address.isEmpty() ? null : address;
            }
        }
        return null;
    }

    @Override
    public Outcome power(String providerResourceId, String type, OperationKind action) {
        return Outcome.failed("Oracle Cloud machines can only be controlled together with their ASAA resource id");
    }

    @Override
    public Outcome power(Request request, String providerResourceId, OperationKind action, UUID operationId) {
        return attempt(true, oracle -> {
            JsonNode machine = oracle.get("/instances", providerResourceId).body();
            if (!ours(machine, request.resourceId())) {
                throw notOurs();
            }
            String state = state(machine);
            String goal = action == OperationKind.STOP ? "STOPPED" : "RUNNING";
            if (GONE.contains(state) || "TERMINATING".equals(state)) {
                return Outcome.failed("The machine no longer exists at Oracle Cloud; delete it here");
            }
            if (action != OperationKind.RESTART && goal.equals(state)) {
                return Outcome.ok(providerResourceId);
            }
            if (!Set.of("RUNNING", "STOPPED").contains(state)) {
                return Outcome.inProgress("Waiting for Oracle Cloud to finish the previous change");
            }
            if (action == OperationKind.RESTART && "STOPPED".equals(state)) {
                return Outcome.failed("The machine is stopped at Oracle Cloud; start it instead");
            }
            // The token is the same for every try of this operation, so a restart whose reply was lost is not repeated.
            oracle.post("/instances/" + OciClient.ocid(providerResourceId), Map.of("action", switch (action) {
                case START -> "START";
                case STOP -> "SOFTSTOP";
                default -> "SOFTRESET";
            }), null, "asaa-" + operationId);
            return action == OperationKind.RESTART ? Outcome.ok(providerResourceId)
                : Outcome.inProgress("Waiting for Oracle Cloud to " + (action == OperationKind.STOP ? "stop" : "start") + " the machine");
        });
    }

    // ---------- deleting ----------

    /**
     * Deletes every live object with this resource's tag and reports success once Oracle lists none any more. The list
     * also proves that our access still works, so "not found" is not mistaken for "deleted".
     */
    private Outcome delete(OciClient.Session oracle, String collection, UUID resourceId, String storedId, Map<String, String> query) {
        List<JsonNode> found = tagged(oracle, collection, compartment(), resourceId).stream()
            .filter(n -> !GONE.contains(state(n))).toList();
        if (found.isEmpty()) {
            OciClient.Reply stored = storedId == null ? null : oracle.find(collection, storedId);
            if (stored != null && !GONE.contains(state(stored.body()))) {
                throw notOurs();
            }
            return Outcome.ok(storedId);
        }
        found.forEach(node -> remove(oracle, collection, node, resourceId, query));
        return Outcome.inProgress("Waiting for Oracle Cloud to finish deleting");
    }

    /** Reads the object again and deletes exactly that version, only if it still carries our tag. */
    private void remove(OciClient.Session oracle, String collection, JsonNode node, UUID resourceId, Map<String, String> query) {
        if (GONE.contains(state(node)) || "TERMINATING".equals(state(node))) {
            return;
        }
        OciClient.Reply current = oracle.find(collection, text(node, "id"));
        if (current == null || GONE.contains(state(current.body())) || "TERMINATING".equals(state(current.body()))) {
            return;
        }
        if (!ours(current.body(), resourceId)) {
            throw notOurs();
        }
        oracle.delete(collection, text(node, "id"), query, current.etag());
    }
}
