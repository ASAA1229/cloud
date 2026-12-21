package com.asaa.cloud.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.asaa.cloud.PostgresSupport;
import com.asaa.cloud.web.OpenApiConfig;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * DEV-02. The API's generated OpenAPI document must equal the reviewed, committed contract, so no API change ships
 * unreviewed. To accept an intended change, regenerate the committed file and review its diff:
 * {@code mvnw verify -Dit.test=OpenApiContractIT -Dasaa.contract.update=true}.
 */
@SpringBootTest(properties = "springdoc.api-docs.enabled=true")
@AutoConfigureMockMvc
class OpenApiContractIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    private static final JsonMapper CANONICAL = JsonMapper.builder()
        .enable(SerializationFeature.INDENT_OUTPUT)
        .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
        .build();

    @Autowired
    MockMvc mvc;

    /** Stable form: sorted keys, indented, LF line ends, without the server URL (it depends on the test's port). */
    static String canonical(String json) {
        JsonNode node = CANONICAL.readTree(json);
        ((ObjectNode) node).remove("servers");
        // The pretty printer uses the platform line separator; the contract always uses LF.
        return CANONICAL.writeValueAsString(CANONICAL.treeToValue(node, Object.class)).replace("\r\n", "\n") + "\n";
    }

    private String generated() throws Exception {
        return canonical(mvc.perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andReturn().getResponse().getContentAsString());
    }

    @Test
    void generatedContractEqualsTheCommittedContract() throws Exception {
        String generated = generated();
        if (Boolean.getBoolean("asaa.contract.update")) {
            Files.createDirectories(ApiContract.FILE.getParent());
            Files.writeString(ApiContract.FILE, generated);
            return;
        }
        String committed = Files.exists(ApiContract.FILE) ? Files.readString(ApiContract.FILE).replace("\r\n", "\n") : "";
        if (!committed.equals(generated)) {
            Path actual = Path.of("target", "openapi-generated.json");
            Files.createDirectories(actual.getParent());
            Files.writeString(actual, generated);
            throw new AssertionError("The API no longer matches the committed contract " + ApiContract.FILE + ".\n"
                + differences(committed, generated) + "\nGenerated document: " + actual.toAbsolutePath()
                + "\nIf the change is intended, run: mvnw verify -Dit.test=OpenApiContractIT -Dasaa.contract.update=true"
                + " and commit the reviewed diff.");
        }
    }

    private static String differences(String committed, String generated) {
        if (committed.isEmpty()) {
            return "No committed contract exists yet.";
        }
        JsonNode a = CANONICAL.readTree(committed);
        JsonNode b = CANONICAL.readTree(generated);
        List<String> lines = new ArrayList<>();
        for (String section : List.of("paths", "components/schemas")) {
            JsonNode x = a.at("/" + section);
            JsonNode y = b.at("/" + section);
            Set<String> keys = new TreeSet<>(x.propertyNames());
            keys.addAll(y.propertyNames());
            for (String k : keys) {
                if (!x.has(k)) {
                    lines.add("  added   " + section + " " + k);
                } else if (!y.has(k)) {
                    lines.add("  REMOVED " + section + " " + k + " (breaking for clients)");
                } else if (!x.get(k).equals(y.get(k))) {
                    lines.add("  changed " + section + " " + k);
                }
            }
        }
        return lines.isEmpty() ? "Differences outside paths/schemas (info, security, ...)." : String.join("\n", lines);
    }

    /** Rules every operation in the committed contract must follow. */
    @Test
    void committedContractIsCompleteAndConsistent() {
        JsonNode root = ApiContract.get().root();
        assertThat(root.path("openapi").asString()).startsWith("3.1");
        assertThat(root.at("/components/securitySchemes/bearer/scheme").asString()).isEqualTo("bearer");
        Set<String> operationIds = new HashSet<>();
        List<String> problems = new ArrayList<>();
        root.path("paths").properties().forEach(path -> path.getValue().properties().forEach(entry -> {
            String where = entry.getKey().toUpperCase() + " " + path.getKey();
            JsonNode op = entry.getValue();
            String id = op.path("operationId").asString("");
            if (id.isEmpty() || !operationIds.add(id)) {
                problems.add(where + ": missing or duplicate operationId '" + id + "'");
            }
            if (op.path("summary").asString("").isBlank()) {
                problems.add(where + ": no summary");
            }
            if (op.path("tags").isEmpty()) {
                problems.add(where + ": no tag");
            }
            if (!path.getKey().startsWith("/api/v1/") && !path.getKey().startsWith("/.well-known/")) {
                problems.add(where + ": outside the versioned API");
            }
            JsonNode responses = op.path("responses");
            if (responses.propertyNames().stream().noneMatch(s -> s.startsWith("2"))) {
                problems.add(where + ": no success response");
            }
            boolean isPublic = OpenApiConfig.PUBLIC_PATHS.contains(path.getKey());
            boolean openSecurity = op.has("security") && op.get("security").isEmpty();
            if (isPublic != openSecurity) {
                problems.add(where + ": security does not match SecurityConfig (public=" + isPublic + ")");
            }
            if (!isPublic && !responses.has("401")) {
                problems.add(where + ": no 401 response");
            }
            for (Map.Entry<String, JsonNode> r : responses.properties()) {
                if (r.getKey().startsWith("4") && !r.getKey().equals("401")
                        && !r.getValue().at("/content/application~1problem+json/schema/$ref").asString().equals("#/components/schemas/Problem")) {
                    problems.add(where + ": " + r.getKey() + " is not an RFC 9457 problem");
                }
            }
        }));
        assertThat(problems).as("contract rules").isEmpty();
        assertThat(operationIds).hasSizeGreaterThanOrEqualTo(30);
    }

    @Test
    void contractIsPublicAndNeedsNoTokenWhenEnabled() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
    }
}
