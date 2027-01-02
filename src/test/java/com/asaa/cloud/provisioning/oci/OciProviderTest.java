package com.asaa.cloud.provisioning.oci;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.asaa.cloud.provisioning.OperationKind;
import com.asaa.cloud.provisioning.ProviderAdapter.Obstacle;
import com.asaa.cloud.provisioning.ProviderAdapter.Outcome;
import com.asaa.cloud.provisioning.ProviderAdapter.Reference;
import com.asaa.cloud.provisioning.ProviderAdapter.Request;

/** The adapter alone against {@link FakeOci}: what it sends, and what it does when Oracle fails or holds foreign resources. */
class OciProviderTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    static final String KEY = "ssh-ed25519 " + "A".repeat(68) + " test@example";

    private final FakeOci oracle = new FakeOci();
    private final OciProvider provider = provider(oracle.uri(), Duration.ofSeconds(5));

    private static OciProvider provider(URI uri, Duration timeout) {
        OciSettings settings = TestOci.settings(ORG.toString(), "1");
        return new OciProvider(settings, new OciClient(settings, uri, uri, timeout));
    }

    @AfterEach
    void everyRequestWasSignedCorrectly() {
        assertThat(oracle.signatureProblems).isEmpty();
        oracle.stop();
    }

    private static Request request(String type, Map<String, Object> spec, Map<String, Reference> references) {
        return new Request(UUID.randomUUID(), ORG, PROJECT, type, "thing", spec, references);
    }

    private Outcome until(java.util.function.Supplier<Outcome> call) {
        for (int i = 0; i < 20; i++) {
            Outcome outcome = call.get();
            if (!outcome.inProgress()) {
                return outcome;
            }
        }
        throw new AssertionError("never finished");
    }

    private Request network() {
        Request request = request("network.vpc", Map.of("cidr", "10.0.0.0/16"), Map.of());
        assertThat(until(() -> provider.provision(request)).succeeded()).isTrue();
        return request;
    }

    private Reference reference(Request request, String kind) {
        String id = oracle.live(kind).stream().filter(o -> String.valueOf(o.get("freeformTags")).contains(request.resourceId().toString()))
            .map(o -> String.valueOf(o.get("id"))).findFirst().orElseThrow();
        return new Reference(request.resourceId(), id);
    }

    private Map<String, Reference> subnet() {
        Request network = network();
        Reference vcn = reference(network, "vcns");
        Request subnet = request("network.subnet", Map.of("network", "n", "cidr", "10.0.1.0/24"), Map.of("network", vcn));
        assertThat(provider.provision(subnet).succeeded()).isTrue();
        return Map.of("network", vcn, "subnet", reference(subnet, "subnets"));
    }

    private Request machine(Map<String, Reference> references) {
        return request("compute.vm", Map.of("image", "ubuntu-24.04", "vcpus", 1, "memoryGb", 6, "diskGb", 50, "subnet", "s",
            "sshPublicKey", KEY, "publicAddress", true), references);
    }

    @Test
    void aNetworkHasARouteAGroupAndNoOpenPort() {
        Request request = network();
        assertThat(oracle.live("vcns")).hasSize(1);
        assertThat(oracle.live("internetGateways")).hasSize(1);
        assertThat(oracle.live("networkSecurityGroups")).hasSize(1);
        assertThat(oracle.live("routeTables").getFirst().get("routeRules").toString()).contains("0.0.0.0/0").contains("internetgateways");
        // SSH from everywhere, which Oracle opens by default, is closed; only ICMP "fragmentation needed" stays.
        assertThat((List<?>) oracle.live("securityLists").getFirst().get("ingressSecurityRules")).singleElement().asString().contains("icmpOptions");

        // Repeating the call changes nothing.
        long posts = oracle.requests.stream().filter(r -> !r.startsWith("GET")).count();
        assertThat(provider.provision(request).succeeded()).isTrue();
        assertThat(oracle.requests.stream().filter(r -> !r.startsWith("GET")).count()).isEqualTo(posts);
    }

    @Test
    void aNetworkInterruptedHalfwayIsContinuedNotDuplicated() {
        Request request = request("network.vpc", Map.of("cidr", "10.0.0.0/16"), Map.of());
        oracle.failAfterDoing("POST", "/vcns");
        oracle.failNext("POST", "/networkSecurityGroups", 500, "InternalServerError", "boom");
        assertThat(provider.provision(request).retryable()).isTrue();
        assertThat(provider.provision(request).retryable()).isTrue();
        assertThat(provider.provision(request).succeeded()).isTrue();
        assertThat(oracle.live("vcns")).hasSize(1);
        assertThat(oracle.live("internetGateways")).hasSize(1);
        assertThat(oracle.live("networkSecurityGroups")).hasSize(1);
    }

    @Test
    void aFailedNetworkIsCleanedUpWithoutAStoredId() {
        Request request = request("network.vpc", Map.of("cidr", "10.0.0.0/16"), Map.of());
        oracle.failNext("POST", "/networkSecurityGroups", 400, "LimitExceeded", "x");
        Outcome failed = provider.provision(request);
        assertThat(failed.succeeded() || failed.retryable()).isFalse();
        assertThat(failed.failureReason()).contains("limit");
        assertThat(oracle.live("vcns")).hasSize(1);
        assertThat(until(() -> provider.deprovision(request, null)).succeeded()).isTrue();
        assertThat(oracle.live("vcns")).isEmpty();
        assertThat(oracle.live("internetGateways")).isEmpty();
    }

    @Test
    void aMachineIsLaunchedOnceWithTheRequestedSettings() {
        Request vm = machine(subnet());
        assertThat(provider.provision(vm).inProgress()).isTrue();
        Outcome done = until(() -> provider.provision(vm));
        assertThat(done.succeeded()).isTrue();
        assertThat(done.address()).isEqualTo("203.0.113.7");
        assertThat(oracle.launches).singleElement().satisfies(body -> {
            assertThat(body.get("shape")).isEqualTo("VM.Standard.A1.Flex");
            assertThat(body.get("shapeConfig")).isEqualTo(Map.of("ocpus", 1, "memoryInGBs", 6));
            assertThat(body.get("availabilityDomain")).isEqualTo("Test:AD-1");
            assertThat(body.get("compartmentId")).isEqualTo(FakeOci.COMPARTMENT);
            assertThat(body.get("sourceDetails").toString()).contains("ocid1.image.oc1.test.ubuntu").contains("bootVolumeSizeInGBs=50");
            assertThat(body.get("metadata")).isEqualTo(Map.of("ssh_authorized_keys", KEY));
            assertThat(body.get("createVnicDetails").toString()).contains("nsgIds").contains("assignPublicIp=true");
            assertThat(body.get("instanceOptions")).isEqualTo(Map.of("areLegacyImdsEndpointsDisabled", true));
            assertThat(body.get("freeformTags").toString()).contains(vm.resourceId().toString());
        });
    }

    @Test
    void aLostLaunchReplyDoesNotStartASecondMachine() {
        Request vm = machine(subnet());
        oracle.failAfterDoing("POST", "/instances");
        assertThat(provider.provision(vm).retryable()).isTrue();
        // Even when the list does not show the machine yet, the retry token returns the first one.
        Map<String, Object> first = oracle.live("instances").getFirst();
        Object tags = first.remove("freeformTags");
        first.put("compartmentId", "ocid1.compartment.oc1..notyetlisted");
        assertThat(provider.provision(vm).inProgress()).isTrue();
        first.put("freeformTags", tags);
        first.put("compartmentId", FakeOci.COMPARTMENT);
        assertThat(until(() -> provider.provision(vm)).succeeded()).isTrue();
        assertThat(oracle.launches).hasSize(1);
    }

    @Test
    void lookingForWhatExistsNeverCreatesAnything() {
        Map<String, Reference> references = subnet();
        Request machine = machine(references);
        Request rule = request("network.firewall-rule", Map.of("network", "n", "direction", "ingress", "protocol", "tcp",
            "portFrom", 22, "portTo", 22, "source", "10.0.0.0/16", "action", "allow"), Map.of("network", references.get("network")));
        Request missing = request("network.subnet", Map.of("network", "n", "cidr", "10.0.2.0/24"), Map.of("network", references.get("network")));
        long changes = oracle.requests.stream().filter(r -> !r.startsWith("GET")).count();
        for (Request request : List.of(machine, rule, missing, request("network.vpc", Map.of("cidr", "10.1.0.0/16"), Map.of()))) {
            assertThat(provider.findCreated(request)).as(request.type()).isEqualTo(Outcome.failed(null));
        }
        // Any error, also one that trying again cannot help, means "not known".
        oracle.failNext("GET", "/instances", 401, "NotAuthenticated", "x");
        assertThat(provider.findCreated(machine).retryable()).isTrue();
        assertThat(oracle.requests.stream().filter(r -> !r.startsWith("GET")).count()).isEqualTo(changes);

        String ruleId = until(() -> provider.provision(rule)).providerResourceId();
        assertThat(provider.findCreated(rule).providerResourceId()).isEqualTo(ruleId);
        String machineId = until(() -> provider.provision(machine)).providerResourceId();
        assertThat(provider.findCreated(machine).providerResourceId()).isEqualTo(machineId);
        // Parts of the network may be missing, so it is not reported as ready.
        Request network = new Request(references.get("network").resourceId(), ORG, PROJECT, "network.vpc", "thing", Map.of(), Map.of());
        assertThat(provider.findCreated(network).accepted()).isTrue();
    }

    @Test
    void capacityLimitAndKeyErrorsHavePlainMessages() {
        Map<String, Reference> subnet = subnet();
        oracle.failNext("POST", "/instances", 500, "InternalError", "Out of host capacity.");
        Outcome capacity = provider.provision(machine(subnet));
        assertThat(capacity.retryable()).isTrue();
        assertThat(capacity.inProgress()).isFalse();
        assertThat(capacity.failureReason()).contains("no free machine");
        assertThat(capacity.obstacle()).isEqualTo(Obstacle.NO_CAPACITY);
        oracle.failNext("POST", "/instances", 400, "LimitExceeded", "ocid1.tenancy.secret");
        Outcome limit = provider.provision(machine(subnet));
        assertThat(limit.retryable()).isFalse();
        assertThat(limit.failureReason()).contains("nothing was created or charged").doesNotContain("ocid1");
        oracle.failNext("GET", "/instances", 401, "NotAuthenticated", "x");
        Outcome key = provider.provision(machine(subnet));
        assertThat(key.retryable()).isFalse();
        assertThat(key.failureReason()).contains("API key");
        oracle.failNext("GET", "/instances", 429, "TooManyRequests", "x");
        assertThat(provider.provision(machine(subnet)).retryable()).isTrue();
        oracle.refuseLaunches = new FakeOci.Refusal(429, "TooManyRequests", "User-rate limit exceeded.", "90");
        Outcome slow = provider.provision(machine(subnet));
        assertThat(slow.obstacle()).isEqualTo(Obstacle.RATE_LIMITED);
        assertThat(slow.retryAfter()).isEqualTo(Duration.ofSeconds(90));
        assertThat(oracle.launches).isEmpty();
    }

    @Test
    void theNextTryAfterNoCapacityUsesTheSameRetryToken() {
        Request vm = machine(subnet());
        oracle.refuseLaunches = FakeOci.Refusal.NO_CAPACITY;
        assertThat(provider.provision(vm).obstacle()).isEqualTo(Obstacle.NO_CAPACITY);
        assertThat(provider.provision(vm).obstacle()).isEqualTo(Obstacle.NO_CAPACITY);
        oracle.refuseLaunches = null;
        assertThat(until(() -> provider.provision(vm)).succeeded()).isTrue();
        assertThat(oracle.launches).hasSize(1);
        assertThat(oracle.tokens).containsKey("asaa-" + vm.resourceId() + "-vm");
    }

    @Test
    void oraclesExplanationIsLoggedWithoutIdentifiersKeysOrNames() {
        assertThat(OciClient.sanitized("Out of host capacity.")).isEqualTo("Out of host capacity.");
        assertThat(OciClient.sanitized("Limit for ocid1.tenancy.oc1..aaaa1234 exceeded by 'my secret name' (asaa-payroll-1) from 10.1.2.3/32"))
            .isEqualTo("Limit for <id> exceeded by <value> (<name>) from <address>");
        assertThat(OciClient.sanitized("bad key " + KEY + "\nof olga@example.test, 00:11:22:33:44:55:66:77:88:99:aa:bb:cc:dd:ee:ff"))
            .contains("bad key <key>").doesNotContain("AAAA").doesNotContain("olga").doesNotContain("00:11").doesNotContain("\n");
        assertThat(OciClient.sanitized(FakeOci.pem())).isEqualTo("<key>");
        assertThat(OciClient.sanitized("word ".repeat(1000)).length()).isLessThan(210);
        assertThat(OciClient.sanitized("")).isEqualTo("no explanation");
    }

    @Test
    void retryAfterIsReadAsSecondsOrDateAndLimited() {
        java.time.Instant now = java.time.Instant.parse("2026-12-31T10:00:00Z");
        assertThat(OciClient.retryAfter("120", now)).isEqualTo(Duration.ofMinutes(2));
        assertThat(OciClient.retryAfter("Thu, 31 Dec 2026 10:05:00 GMT", now)).isEqualTo(Duration.ofMinutes(5));
        assertThat(OciClient.retryAfter("999999999", now)).isEqualTo(Duration.ofDays(1));
        assertThat(OciClient.retryAfter("Thu, 31 Dec 2026 09:00:00 GMT", now)).isNull();
        assertThat(OciClient.retryAfter("soon", now)).isNull();
        assertThat(OciClient.retryAfter(null, now)).isNull();
    }

    @Test
    void aMachineOracleEndedWhileStartingFailsForGood() {
        Request vm = machine(subnet());
        provider.provision(vm);
        oracle.live("instances").getFirst().putAll(Map.of("lifecycleState", "TERMINATED", "#reads", "none"));
        Outcome outcome = provider.provision(vm);
        assertThat(outcome.succeeded() || outcome.retryable()).isFalse();
        assertThat(oracle.launches).hasSize(1);
    }

    @Test
    void theFreeAllowanceCountsEveryMachineInTheCompartment() {
        Map<String, Reference> subnet = subnet();
        oracle.add("instances", Map.of("lifecycleState", "RUNNING", "shapeConfig", Map.of("ocpus", 1, "memoryInGBs", 1)));
        Outcome outcome = provider.provision(machine(subnet));
        assertThat(outcome.retryable()).isFalse();
        assertThat(outcome.failureReason()).contains("allowance is used up");
        assertThat(oracle.launches).isEmpty();
    }

    @Test
    void requestsBeyondTheFreeOfferNeverReachOracle() {
        Map<String, Object> big = new java.util.HashMap<>(machine(Map.of()).spec());
        big.put("vcpus", 4);
        assertThat(provider.provision(request("compute.vm", big, Map.of())).failureReason()).contains("Only free Oracle machines");
        assertThat(provider.refusal("compute.vm", Map.of("image", "debian-13"))).contains("debian-13").contains("ubuntu-24.04");
        assertThat(provider.refusal("compute.vm", Map.of("diskGb", 20))).contains("50");
        assertThat(provider.refusal("network.firewall-rule", Map.of("action", "deny"))).contains("only allow rules");
        assertThat(provider.refusal("network.firewall-rule", Map.of("direction", "egress"))).contains("already allowed");
        assertThat(provider.refusal("network.firewall-rule", Map.of("protocol", "tcp", "portFrom", 0, "portTo", 80))).contains("at least 1");
        assertThat(provider.refusal("network.vpc", Map.of("cidr", "10.0.0.0/8"))).contains("/16 and /30");
        assertThat(provider.provision(new Request(UUID.randomUUID(), UUID.randomUUID(), PROJECT, "network.vpc", "x",
            Map.of("cidr", "10.0.0.0/16"))).failureReason()).contains("may not create");
        assertThat(oracle.requests).isEmpty();
    }

    @Test
    void resourcesWithoutOurTagAreNeverTouched() {
        Map<String, Object> foreign = oracle.add("instances", Map.of("lifecycleState", "RUNNING", "displayName", "production"));
        String id = String.valueOf(foreign.get("id"));
        Request vm = machine(Map.of());
        assertThat(provider.deprovision(vm, id).failureReason()).contains("left untouched");
        assertThat(provider.power(vm, id, OperationKind.STOP, UUID.randomUUID()).failureReason()).contains("left untouched");
        // Our owner tag, but another ASAA resource.
        foreign.put("freeformTags", Map.of("asaa-managed-by", "asaa-cloud", "asaa-resource-id", UUID.randomUUID().toString()));
        assertThat(provider.deprovision(vm, id).failureReason()).contains("left untouched");
        // The right tag in another compartment.
        foreign.put("freeformTags", Map.of("asaa-managed-by", "asaa-cloud", "asaa-resource-id", vm.resourceId().toString()));
        foreign.put("compartmentId", "ocid1.compartment.oc1..production");
        assertThat(provider.deprovision(vm, id).failureReason()).contains("left untouched");
        assertThat(foreign.get("lifecycleState")).isEqualTo("RUNNING");
        assertThat(oracle.requests).allMatch(r -> r.startsWith("GET"));
        // Without the ASAA resource id nothing can be checked, so nothing is done.
        assertThat(provider.deprovision(id, "compute.vm").succeeded()).isFalse();
        assertThat(provider.power(id, "compute.vm", OperationKind.STOP).succeeded()).isFalse();
    }

    @Test
    void losingAccessIsNotMistakenForDeleted() {
        Request vm = machine(Map.of());
        oracle.failNext("GET", "/instances", 404, "NotAuthorizedOrNotFound", "x");
        Outcome outcome = provider.deprovision(vm, "ocid1.instance.oc1.test.gone");
        assertThat(outcome.succeeded()).isFalse();
        assertThat(outcome.failureReason()).contains("access policy");
        assertThat(provider.deprovision(vm, "ocid1.instance.oc1.test.gone").succeeded()).isTrue();
        assertThat(provider.deprovision(vm, "../../vcns").failureReason()).contains("not valid");
    }

    @Test
    void deletingAMachineRemovesItsDiskAndWaitsUntilItIsGone() {
        Request vm = machine(subnet());
        String id = until(() -> provider.provision(vm)).providerResourceId();
        assertThat(provider.deprovision(vm, id).inProgress()).isTrue();
        assertThat(until(() -> provider.deprovision(vm, id)).succeeded()).isTrue();
        assertThat(oracle.live("instances")).isEmpty();
        assertThat(oracle.count("DELETE", "/instances/" + id + "?preserveBootVolume=false")).isEqualTo(1);
    }

    @Test
    void powerActionsWaitForOracleAndARestartHappensOnce() {
        Request vm = machine(subnet());
        String id = until(() -> provider.provision(vm)).providerResourceId();
        UUID stop = UUID.randomUUID();
        assertThat(provider.power(vm, id, OperationKind.STOP, stop).inProgress()).isTrue();
        assertThat(until(() -> provider.power(vm, id, OperationKind.STOP, stop)).succeeded()).isTrue();
        assertThat(oracle.objects.get(id).get("lifecycleState")).isEqualTo("STOPPED");
        UUID start = UUID.randomUUID();
        assertThat(until(() -> provider.power(vm, id, OperationKind.START, start)).succeeded()).isTrue();
        UUID restart = UUID.randomUUID();
        oracle.failAfterDoing("POST", "/instances/.*");
        assertThat(provider.power(vm, id, OperationKind.RESTART, restart).retryable()).isTrue();
        assertThat(until(() -> provider.power(vm, id, OperationKind.RESTART, restart)).succeeded()).isTrue();
        assertThat(oracle.objects.get(id).get("#resets")).isEqualTo(1);
    }

    @Test
    void aFirewallRuleIsAddedOnceAndRemovedAlone() {
        Map<String, Reference> network = Map.of("network", reference(network(), "vcns"));
        Map<String, Object> spec = Map.of("network", "n", "direction", "ingress", "protocol", "tcp", "portFrom", 22, "portTo", 22,
            "source", "203.0.113.0/24", "action", "allow");
        Request ssh = request("network.firewall-rule", spec, network);
        Request other = request("network.firewall-rule", spec, network);
        oracle.failAfterDoing("POST", ".*/addSecurityRules");
        assertThat(provider.provision(ssh).retryable()).isTrue();
        String id = provider.provision(ssh).providerResourceId();
        assertThat(provider.provision(other).succeeded()).isTrue();
        List<?> rules = (List<?>) oracle.live("networkSecurityGroups").getFirst().get("#rules");
        assertThat(rules).hasSize(2);
        assertThat(rules.getFirst().toString()).contains("INGRESS").contains("protocol=6").contains("203.0.113.0/24").contains("min=22");
        assertThat(provider.deprovision(ssh, id).succeeded()).isTrue();
        assertThat(rules).singleElement().asString().contains(other.resourceId().toString());
    }

    @Test
    void everyPageOfAListIsRead() {
        oracle.twoPages = true;
        Request request = network();
        assertThat(oracle.count("GET", "/vcns?compartmentId=ocid1.compartment.oc1..testcompartment&page=second%2Bpage%2F%3D%3D")).isPositive();
        provider.provision(request);
        assertThat(oracle.live("vcns")).hasSize(1);
    }

    @Test
    void healthReportsARejectedKeyAndIsCached() {
        oracle.failNext("GET", "/vcns", 401, "NotAuthenticated", "x");
        assertThat(provider.health().ok()).isFalse();
        assertThat(provider.health().detail()).contains("API key");
        assertThat(oracle.count("GET", "/vcns")).isEqualTo(1);
        assertThat(provider(oracle.uri(), Duration.ofSeconds(5)).health().ok()).isTrue();
    }

    @Test
    void aSilentServerAndAnUnreachableOneAreTemporaryFailures() throws IOException {
        try (ServerSocket silent = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            OciProvider slow = provider(URI.create("http://localhost:" + silent.getLocalPort()), Duration.ofMillis(600));
            Outcome outcome = slow.provision(request("network.vpc", Map.of("cidr", "10.0.0.0/16"), Map.of()));
            assertThat(outcome.retryable()).isTrue();
            assertThat(outcome.failureReason()).contains("did not answer");
        }
    }
}
