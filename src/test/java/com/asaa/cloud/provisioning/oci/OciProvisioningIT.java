package com.asaa.cloud.provisioning.oci;

import static com.asaa.cloud.ApiTestSupport.body;
import static com.asaa.cloud.ApiTestSupport.idOf;
import static com.asaa.cloud.ApiTestSupport.person;
import static com.asaa.cloud.ApiTestSupport.resources;
import static com.asaa.cloud.ApiTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.asaa.cloud.ApiTestSupport;
import com.asaa.cloud.PostgresSupport;
import com.asaa.cloud.contract.ContractValidation;
import com.asaa.cloud.provisioning.ProviderAdapter;
import com.jayway.jsonpath.JsonPath;

/**
 * The Oracle Cloud adapter in the full application, next to the simulator, against {@link FakeOci}: provider choice per
 * organization, waiting without using up attempts, platform-wide limits, cleaning up after a failed create, and the
 * refusal to mix providers. No request leaves this machine.
 */
@SpringBootTest(properties = {
    "asaa.cloud.provisioning.operations.poll-interval=PT0.05S",
    "asaa.cloud.provisioning.operations.max-attempts=2",
    "asaa.cloud.provisioning.operations.backoff-base=PT0.05S"})
@AutoConfigureMockMvc
@Import(ContractValidation.class)
class OciProvisioningIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    @TestConfiguration
    static class Oracle {
        @Bean
        ProviderAdapter oracleAtFakeServer() {
            return TestOci.provider();
        }
    }

    @Autowired
    MockMvc mvc;

    private final RequestPostProcessor alice = person(unique("alice"));
    private ApiTestSupport api;
    private String org;
    private String project;

    @BeforeEach
    void tenant() throws Exception {
        api = new ApiTestSupport(mvc);
        org = api.createOrg(alice);
        project = api.createProject(alice, org);
        TestOci.SERVER.slowness = 1;
    }

    private static String vm(String name, String subnet, int vcpus) {
        return "{\"type\":\"compute.vm\",\"name\":\"" + name + "\",\"spec\":{\"vcpus\":" + vcpus + ",\"subnet\":\"" + subnet
            + "\",\"sshPublicKey\":\"" + OciProviderTest.KEY + "\"}}";
    }

    private static String network(String name) {
        return "{\"type\":\"network.vpc\",\"name\":\"" + name + "\"}";
    }

    private static String subnet(String name, String network) {
        return "{\"type\":\"network.subnet\",\"name\":\"" + name + "\",\"spec\":{\"network\":\"" + network + "\",\"cidr\":\"10.0.1.0/24\"}}";
    }

    private void remove(String id) throws Exception {
        mvc.perform(delete(resources(org, project) + "/" + id).with(alice)).andExpect(status().isAccepted());
        api.await(alice, org, project, id, "DELETED");
    }

    @Test
    void aMachineWithItsNetworkLivesAtOracleFromCreateToDelete() throws Exception {
        TestOci.allow(org);
        // What is offered fits the provider; other organizations and old clients keep the simulator's catalogue.
        mvc.perform(get("/api/v1/organizations/" + org + "/resource-types").with(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.type == 'compute.vm')].fields[?(@.name == 'image')].choices[*]").value(hasItem("ubuntu-24.04")))
            .andExpect(jsonPath("$[?(@.type == 'compute.vm')].fields[?(@.name == 'subnet')].optional").value(hasItem(false)))
            .andExpect(jsonPath("$[*].type").value(not(hasItem("network.public-ip"))));
        mvc.perform(get("/api/v1/resource-types").with(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.type == 'compute.vm')].fields[?(@.name == 'subnet')].optional").value(hasItem(true)))
            .andExpect(jsonPath("$[*].type").value(hasItem("network.public-ip")));
        mvc.perform(get("/api/v1/organizations/" + org + "/resource-types").with(person(unique("mallory")))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/organizations/" + org + "/providers").with(alice)).andExpect(jsonPath("$[*].id").value(hasItem("oci")));

        String net = api.createActive(alice, org, project, network("net-1"));
        mvc.perform(get(resources(org, project) + "/" + net).with(alice))
            .andExpect(jsonPath("$.provider").value("oci")).andExpect(jsonPath("$.simulated").value(false));
        String sub = api.createActive(alice, org, project, subnet("sub-1", "net-1"));
        String rule = api.createActive(alice, org, project, "{\"type\":\"network.firewall-rule\",\"name\":\"ssh-in\",\"spec\":"
            + "{\"network\":\"net-1\",\"source\":\"203.0.113.0/24\",\"portFrom\":22,\"portTo\":22}}");

        // Settings the provider needs are required, and what it cannot do is refused in plain words.
        api.create(alice, org, project, "{\"type\":\"compute.vm\",\"name\":\"vm-0\",\"spec\":{\"image\":\"ubuntu-24.04\"}}")
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value(containsString("'subnet' is required")));
        api.create(alice, org, project, "{\"type\":\"compute.vm\",\"name\":\"vm-0\",\"spec\":{\"image\":\"debian-13\"}}")
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value(containsString("does not provide debian-13")));
        api.create(alice, org, project, "{\"type\":\"network.firewall-rule\",\"name\":\"no\",\"spec\":{\"network\":\"net-1\",\"source\":\"0.0.0.0/0\",\"action\":\"deny\"}}")
            .andExpect(status().isBadRequest());

        // Starting takes many more looks than the two attempts an operation has; waiting does not use them up.
        TestOci.SERVER.slowness = 6;
        String id = idOf(api.create(alice, org, project, vm("vm-1", "sub-1", 2)).andExpect(status().isAccepted()));
        String active = api.await(alice, org, project, id, "ACTIVE");
        assertThat((String) JsonPath.read(active, "$.address")).isEqualTo("203.0.113.7");
        assertThat((String) JsonPath.read(active, "$.powerState")).isEqualTo("RUNNING");

        // The free allowance is shared by all organizations and refused before Oracle is asked.
        int launches = TestOci.SERVER.launches.size();
        api.create(alice, org, project, vm("vm-2", "sub-1", 1)).andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.detail").value(containsString("allowance is used up")));
        assertThat(TestOci.SERVER.launches).hasSize(launches);

        TestOci.SERVER.slowness = 1;
        mvc.perform(post(resources(org, project) + "/" + id + "/actions/stop").with(alice)).andExpect(status().isAccepted());
        assertThat((String) JsonPath.read(api.await(alice, org, project, id, "ACTIVE"), "$.powerState")).isEqualTo("STOPPED");

        mvc.perform(delete(resources(org, project) + "/" + sub).with(alice)).andExpect(status().isConflict())
            .andExpect(jsonPath("$.detail").value(containsString("still used by vm-1")));
        remove(id);
        remove(rule);
        remove(sub);
        remove(net);
        assertThat(TestOci.SERVER.objects.values()).filteredOn(o -> String.valueOf(o.get("freeformTags")).contains(org))
            .allMatch(o -> "TERMINATED".equals(o.get("lifecycleState")));
        assertThat(TestOci.SERVER.signatureProblems).isEmpty();
    }

    @Test
    void aFailedCreateIsCleanedUpAtOracleWhenDeleted() throws Exception {
        TestOci.allow(org);
        TestOci.SERVER.failNext("POST", "/internetGateways", 400, "LimitExceeded", "x");
        String id = idOf(api.create(alice, org, project, network("half")).andExpect(status().isAccepted()));
        String failed = api.await(alice, org, project, id, "FAILED");
        assertThat((String) JsonPath.read(failed, "$.failureReason")).contains("limit");
        assertThat((Object) JsonPath.read(failed, "$.providerResourceId")).isNull();
        assertThat(TestOci.SERVER.live("vcns")).anyMatch(v -> String.valueOf(v.get("freeformTags")).contains(id));
        remove(id);
        assertThat(TestOci.SERVER.live("vcns")).noneMatch(v -> String.valueOf(v.get("freeformTags")).contains(id));
    }

    @Test
    void simulatedNetworksStaySimulatedAndCannotHoldRealResources() throws Exception {
        String old = api.createActive(alice, org, project, network("old-net"));
        String before = body(mvc.perform(get(resources(org, project) + "/" + old).with(alice)));
        assertThat((Boolean) JsonPath.read(before, "$.simulated")).isTrue();
        TestOci.allow(org);
        api.create(alice, org, project, subnet("sub-x", "old-net")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.detail").value(containsString("belongs to Local simulator")))
            .andExpect(jsonPath("$.detail").value(containsString("Oracle Cloud")));
        // Its owner is still the simulator, which also deletes it.
        remove(old);
        assertThat(TestOci.SERVER.requests).noneMatch(r -> r.contains(old));
    }

    @Test
    void aReplayedRequestReturnsTheSimulatedOriginalAfterOracleIsConnected() throws Exception {
        String request = "{\"type\":\"compute.vm\",\"name\":\"vm-old\",\"spec\":{\"image\":\"debian-13\"}}";
        String key = unique("key-replay");
        var create = post(resources(org, project)).with(alice).header("Idempotency-Key", key)
            .contentType("application/json").content(request);
        String id = idOf(mvc.perform(create).andExpect(status().isAccepted()));
        api.await(alice, org, project, id, "ACTIVE");
        TestOci.allow(org);
        mvc.perform(create).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id))
            .andExpect(jsonPath("$.provider").value("local-simulator"));
    }

    @Test
    void thePlatformStatusNamesTheProviderAndChecksIt() throws Exception {
        mvc.perform(get("/api/v1/platform/overview")).andExpect(status().isOk())
            .andExpect(jsonPath("$.services[?(@.id == 'compute')].simulated").value(hasItem(false)))
            .andExpect(jsonPath("$.services[?(@.id == 'compute')].checks[*].detail").value(hasItem("Provider: Oracle Cloud")))
            .andExpect(jsonPath("$.services[?(@.id == 'compute')].checks[*].name").value(hasItem("Provider reachable")));
    }
}
