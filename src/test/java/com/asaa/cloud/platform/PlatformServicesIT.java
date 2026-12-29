package com.asaa.cloud.platform;

import static com.asaa.cloud.ApiTestSupport.idOf;
import static com.asaa.cloud.ApiTestSupport.person;
import static com.asaa.cloud.ApiTestSupport.resources;
import static com.asaa.cloud.ApiTestSupport.unique;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.asaa.cloud.ApiTestSupport;
import com.asaa.cloud.PostgresSupport;
import com.asaa.cloud.contract.ContractValidation;

/**
 * Platform services in a full application against a real PostgreSQL: computed service statuses, compute power actions
 * and networking through the (simulated, and labelled so) provider, the monitoring view and the published role model.
 * Every response is checked against the committed OpenAPI contract.
 */
@SpringBootTest(properties = {
    "asaa.cloud.provisioning.operations.poll-interval=PT0.1S",
    "asaa.cloud.storage.signing-key=platform-services-test-key-0123456789"})
@AutoConfigureMockMvc
@Import(ContractValidation.class)
class PlatformServicesIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    @Autowired
    MockMvc mvc;

    ApiTestSupport api;

    @BeforeEach
    void setUp() {
        api = new ApiTestSupport(mvc);
    }

    private static final String VM = "{\"type\":\"compute.vm\",\"name\":\"%s\",\"spec\":{\"image\":\"debian-13\",\"vcpus\":1}}";

    /**
     * With a database, the PostgreSQL object store and a signing key, storage and monitoring are operational. Compute
     * and networking only have the simulator, so they must say CONFIGURATION_REQUIRED and simulated. No OIDC issuer is
     * configured in this test, so identity must say CONFIGURATION_REQUIRED too.
     */
    @Test
    void statusesReflectRealChecks() throws Exception {
        mvc.perform(get("/api/v1/platform/overview")).andExpect(status().isOk())
            .andExpect(jsonPath("$.services[?(@.id == 'storage')].status").value(hasItem("operational")))
            .andExpect(jsonPath("$.services[?(@.id == 'observability')].status").value(hasItem("operational")))
            .andExpect(jsonPath("$.services[?(@.id == 'compute')].status").value(hasItem("configuration_required")))
            .andExpect(jsonPath("$.services[?(@.id == 'compute')].simulated").value(hasItem(true)))
            .andExpect(jsonPath("$.services[?(@.id == 'network')].status").value(hasItem("configuration_required")))
            .andExpect(jsonPath("$.services[?(@.id == 'network')].summary").value(hasItem(containsString("simulator"))))
            .andExpect(jsonPath("$.services[?(@.id == 'identity')].status").value(hasItem("configuration_required")))
            .andExpect(jsonPath("$.services[?(@.id == 'identity')].summary").value(hasItem(containsString("ASAA_CLOUD_OIDC_ISSUER_URI"))));
    }

    @Test
    void computeInstancesStartStopAndRestartWithRoleChecks() throws Exception {
        RequestPostProcessor alice = person(unique("alice"));
        RequestPostProcessor viewer = person(unique("viewer"));
        String org = api.createOrg(alice);
        String project = api.createProject(alice, org);
        api.addMember(alice, org, viewer, "VIEWER");
        String vm = api.createActive(alice, org, project, VM.formatted(unique("vm")));
        String path = resources(org, project) + "/" + vm;
        mvc.perform(get(path).with(alice))
            .andExpect(jsonPath("$.powerState").value("RUNNING"))
            .andExpect(jsonPath("$.simulated").value(true));

        mvc.perform(post(path + "/actions/stop").with(viewer)).andExpect(status().isForbidden());
        mvc.perform(post(path + "/actions/start").with(alice)).andExpect(status().isConflict());
        mvc.perform(post(path + "/actions/explode").with(alice)).andExpect(status().isBadRequest());

        mvc.perform(post(path + "/actions/stop").with(alice)).andExpect(status().isAccepted())
            .andExpect(header().string("Location", containsString("/operations/")))
            .andExpect(jsonPath("$.activeOperation.kind").value("STOP"));
        // One operation at a time.
        mvc.perform(post(path + "/actions/restart").with(alice)).andExpect(status().isConflict());
        api.await(alice, org, project, vm, "ACTIVE");
        mvc.perform(get(path).with(alice)).andExpect(jsonPath("$.powerState").value("STOPPED"));
        mvc.perform(post(path + "/actions/start").with(alice)).andExpect(status().isAccepted());
        api.await(alice, org, project, vm, "ACTIVE");
        mvc.perform(post(path + "/actions/restart").with(alice)).andExpect(status().isAccepted());
        api.await(alice, org, project, vm, "ACTIVE");
        mvc.perform(get(path).with(alice)).andExpect(jsonPath("$.powerState").value("RUNNING"));
        mvc.perform(get(path + "/operations").with(alice))
            .andExpect(jsonPath("$[*].kind", hasItems("CREATE", "STOP", "START", "RESTART")))
            .andExpect(jsonPath("$[?(@.kind == 'RESTART')].state").value(hasItem("SUCCEEDED")));
        mvc.perform(get("/api/v1/organizations/" + org + "/audit-events?limit=200").with(alice))
            .andExpect(jsonPath("$[*].action", hasItems("resource.stop", "resource.stopped", "resource.start",
                "resource.restart", "resource.restarted")));

        // Power actions only apply to compute.
        String network = api.createActive(alice, org, project, "{\"type\":\"network.vpc\",\"name\":\"" + unique("net") + "\"}");
        mvc.perform(post(resources(org, project) + "/" + network + "/actions/stop").with(alice)).andExpect(status().isConflict());
    }

    @Test
    void networksSubnetsAndFirewallRulesAreValidatedAndDependent() throws Exception {
        RequestPostProcessor alice = person(unique("alice"));
        String org = api.createOrg(alice);
        String project = api.createProject(alice, org);
        String netName = unique("net");

        api.create(alice, org, project, "{\"type\":\"network.subnet\",\"name\":\"" + unique("sub")
                + "\",\"spec\":{\"network\":\"" + netName + "\",\"cidr\":\"10.0.1.0/24\"}}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.detail").value(containsString("No ACTIVE virtual network")));
        api.create(alice, org, project, "{\"type\":\"network.vpc\",\"name\":\"" + netName + "\",\"spec\":{\"cidr\":\"10.0.0.1/16\"}}")
            .andExpect(status().isBadRequest());
        String vpc = api.createActive(alice, org, project,
            "{\"type\":\"network.vpc\",\"name\":\"" + netName + "\",\"spec\":{\"cidr\":\"10.0.0.0/16\"}}");
        mvc.perform(get(resources(org, project) + "/" + vpc).with(alice)).andExpect(jsonPath("$.simulated").value(true));

        api.create(alice, org, project, "{\"type\":\"network.subnet\",\"name\":\"" + unique("sub")
                + "\",\"spec\":{\"network\":\"" + netName + "\",\"cidr\":\"10.9.0.0/24\"}}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.detail").value(containsString("is not inside network")));
        String subnet = api.createActive(alice, org, project, "{\"type\":\"network.subnet\",\"name\":\"" + unique("sub")
            + "\",\"spec\":{\"network\":\"" + netName + "\",\"cidr\":\"10.0.1.0/24\"}}");
        api.create(alice, org, project, "{\"type\":\"network.firewall-rule\",\"name\":\"" + unique("fw")
                + "\",\"spec\":{\"network\":\"" + netName + "\",\"source\":\"0.0.0.0/0\",\"portFrom\":443,\"portTo\":80}}")
            .andExpect(status().isBadRequest());
        String rule = api.createActive(alice, org, project, "{\"type\":\"network.firewall-rule\",\"name\":\"" + unique("fw")
            + "\",\"spec\":{\"network\":\"" + netName + "\",\"source\":\"192.168.0.0/16\",\"portFrom\":22,\"portTo\":22}}");

        // The network cannot be deleted while a subnet or rule uses it.
        mvc.perform(delete(resources(org, project) + "/" + vpc).with(alice)).andExpect(status().isConflict())
            .andExpect(jsonPath("$.detail").value(containsString("still used by")));
        mvc.perform(delete(resources(org, project) + "/" + subnet).with(alice)).andExpect(status().isAccepted());
        mvc.perform(delete(resources(org, project) + "/" + rule).with(alice)).andExpect(status().isAccepted());
        api.await(alice, org, project, subnet, "DELETED");
        api.await(alice, org, project, rule, "DELETED");
        mvc.perform(delete(resources(org, project) + "/" + vpc).with(alice)).andExpect(status().isAccepted());
        api.await(alice, org, project, vpc, "DELETED");
    }

    @Test
    void monitoringNeedsSignInAndReportsRecordedFigures() throws Exception {
        mvc.perform(get("/api/v1/platform/monitoring")).andExpect(status().isUnauthorized());
        RequestPostProcessor alice = person(unique("alice"));
        mvc.perform(get("/api/v1/me").with(alice)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/platform/monitoring").with(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$.services.length()").value(5))
            .andExpect(jsonPath("$.http.requests").value(greaterThan(0)))
            .andExpect(jsonPath("$.endpoints[*].uri").value(hasItem("/api/v1/me")))
            .andExpect(jsonPath("$.resources.databaseConnectionsMax").value(greaterThan(0)));
    }

    @Test
    void roleModelIsPublishedToSignedInUsers() throws Exception {
        mvc.perform(get("/api/v1/iam/roles")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/iam/roles").with(person(unique("alice")))).andExpect(status().isOk())
            .andExpect(jsonPath("$.roles[*].role", hasItems("VIEWER", "MEMBER", "ADMIN", "OWNER")))
            .andExpect(jsonPath("$.permissions[?(@.action == 'api_key.create')].peopleOnly").value(hasItem(true)))
            .andExpect(jsonPath("$.permissions[?(@.action == 'storage.object.put')].scope").value(hasItem("BUCKET")));
    }

    @Test
    void cancellingAPowerActionIsRefused() throws Exception {
        RequestPostProcessor alice = person(unique("alice"));
        String org = api.createOrg(alice);
        String project = api.createProject(alice, org);
        String vm = api.createActive(alice, org, project, VM.formatted(unique("vm")));
        String json = ApiTestSupport.body(mvc.perform(post(resources(org, project) + "/" + vm + "/actions/stop").with(alice))
            .andExpect(status().isAccepted()));
        String operationId = com.jayway.jsonpath.JsonPath.read(json, "$.activeOperation.id");
        // Either still pending (409: only CREATE can be cancelled) or already finished (409 as well).
        mvc.perform(post("/api/v1/organizations/" + org + "/operations/" + operationId + "/cancel").with(alice))
            .andExpect(status().isConflict());
        api.await(alice, org, project, vm, "ACTIVE");
        idOf(mvc.perform(get(resources(org, project) + "/" + vm).with(alice)).andExpect(jsonPath("$.powerState").value("STOPPED")));
    }
}
