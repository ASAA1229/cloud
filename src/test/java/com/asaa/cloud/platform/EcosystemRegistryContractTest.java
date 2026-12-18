package com.asaa.cloud.platform;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Drift guard for the vendored ASAA ecosystem registry (contracts/asaa-ecosystem/v1). Every ASAA1229 project keeps an
 * identical copy; this checks that cloud's copy is valid JSON, has the registry shape and still lists every project.
 */
class EcosystemRegistryContractTest {

    static final Path CONTRACTS = Path.of("contracts", "asaa-ecosystem", "v1");
    static final Set<String> PROJECTS = Set.of("ASAA", "JARVIS", "TEMPLATES", "PORTFOLIO", "CONFIGURATION", "CLOUD");
    private static final Pattern SERVICE_ID = Pattern.compile("^[a-z][a-z0-9-]{1,39}$");
    private static final Pattern BASE_URL = Pattern.compile("^https?://[A-Za-z0-9.-]+(:[0-9]{1,5})?$");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    static JsonNode read(String file) throws Exception {
        return JSON.readTree(Files.readString(CONTRACTS.resolve(file)));
    }

    private static Set<String> strings(JsonNode array) {
        Set<String> out = new HashSet<>();
        array.forEach(n -> out.add(n.asString()));
        return out;
    }

    @Test
    void registryHasTheV1ShapeAndListsEveryProject() throws Exception {
        JsonNode registry = read("ecosystem-registry.json");
        assertThat(registry.path("schema").asString()).isEqualTo("asaa.ecosystem-registry.v1");
        Set<String> topLevel = new HashSet<>(registry.propertyNames());
        assertThat(topLevel).containsExactlyInAnyOrder("schema", "orgId", "projects", "contracts");
        assertThat(registry.path("orgId").asString()).isNotBlank();
        assertThat(registry.path("contracts").path("correlationHeader").asString()).isEqualTo("X-Request-ID");

        Set<String> codes = new HashSet<>();
        for (JsonNode project : registry.path("projects")) {
            String code = project.path("code").asString();
            assertThat(codes.add(code)).as("duplicate project %s", code).isTrue();
            assertThat(project.path("repository").asString()).startsWith("https://github.com/ASAA1229/");
            assertThat(project.path("classification").asString()).isNotBlank();
            assertThat(project.path("services").isArray()).as("%s.services", code).isTrue();
            for (JsonNode service : project.path("services")) {
                String id = service.path("service").asString();
                assertThat(id).as("%s service id", code).matches(SERVICE_ID);
                List<String> urls = new java.util.ArrayList<>();
                for (String key : List.of("devBaseUrl", "localProdBaseUrl")) {
                    if (service.has(key)) {
                        urls.add(service.path(key).asString());
                    }
                }
                assertThat(urls).as("%s base URL", id).isNotEmpty().allMatch(u -> BASE_URL.matcher(u).matches());
                if (service.has("manifestPath")) {
                    assertThat(service.path("manifestPath").asString()).isEqualTo("/.well-known/asaa-service");
                }
            }
        }
        assertThat(codes).isEqualTo(PROJECTS);
    }

    @Test
    void cloudIsRegisteredWithItsManifestEndpoint() throws Exception {
        JsonNode cloud = null;
        for (JsonNode project : read("ecosystem-registry.json").path("projects")) {
            if ("CLOUD".equals(project.path("code").asString())) {
                cloud = project;
            }
        }
        assertThat(cloud).isNotNull();
        assertThat(cloud.path("repository").asString()).isEqualTo("https://github.com/ASAA1229/cloud");
        JsonNode console = cloud.path("services").get(0);
        assertThat(console.path("service").asString()).isEqualTo(ServiceManifestController.SERVICE_ID);
        assertThat(console.path("manifestPath").asString()).isEqualTo("/.well-known/asaa-service");
    }

    @Test
    void everyContractSchemaAcceptsEveryRegisteredProject() throws Exception {
        Set<String> codes = new HashSet<>();
        read("ecosystem-registry.json").path("projects").forEach(p -> codes.add(p.path("code").asString()));
        JsonNode registrySchema = read("ecosystem-registry.schema.json");
        assertThat(registrySchema.path("properties").path("schema").path("const").asString()).isEqualTo("asaa.ecosystem-registry.v1");
        assertThat(strings(registrySchema.path("properties").path("projects").path("items").path("properties").path("code").path("enum")))
            .containsAll(codes);
        assertThat(strings(read("service-manifest.schema.json").path("properties").path("project").path("enum"))).containsAll(codes);
        assertThat(strings(read("event-envelope.schema.json").path("properties").path("project").path("enum"))).containsAll(codes);
    }
}
