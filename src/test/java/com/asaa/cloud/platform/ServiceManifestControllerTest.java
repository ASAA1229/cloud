package com.asaa.cloud.platform;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.asaa.cloud.security.SecurityConfig;
import com.asaa.cloud.web.RequestIdFilter;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ServiceManifestController.class)
@Import({SecurityConfig.class, RequestIdFilter.class})
class ServiceManifestControllerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    private MockMvc mockMvc;

    private static Set<String> strings(JsonNode array) {
        Set<String> out = new HashSet<>();
        array.forEach(n -> out.add(n.asString()));
        return out;
    }

    @Test
    void manifestIsPublicAndMatchesTheVendoredV1Schema() throws Exception {
        MvcResult result = mockMvc.perform(get("/.well-known/asaa-service"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andReturn();
        String text = result.getResponse().getContentAsString();
        JsonNode manifest = JSON.readTree(text);
        JsonNode schema = EcosystemRegistryContractTest.read("service-manifest.schema.json");
        JsonNode props = schema.path("properties");

        Set<String> keys = new HashSet<>(manifest.propertyNames());
        assertThat(keys).containsAll(strings(schema.path("required")));
        assertThat(props.propertyNames()).containsAll(keys); // additionalProperties: false
        assertThat(manifest.path("schema").asString()).isEqualTo(props.path("schema").path("const").asString());
        assertThat(manifest.path("service").asString()).isEqualTo("asaa-cloud-console")
            .matches(Pattern.compile(props.path("service").path("pattern").asString()));
        assertThat(manifest.path("project").asString()).isEqualTo("CLOUD").isIn(strings(props.path("project").path("enum")));
        assertThat(manifest.path("version").asString()).isNotEmpty().hasSizeLessThanOrEqualTo(64);
        assertThat(manifest.get("commit").isNull()).isTrue();
        assertThat(manifest.path("environment").asString()).isIn(strings(props.path("environment").path("enum")));
        assertThat(manifest.path("status").asString()).isIn(strings(props.path("status").path("enum")));
        Instant.parse(manifest.path("checkedAt").asString());
        Set<String> checkStates = strings(props.path("checks").path("additionalProperties").path("enum"));
        manifest.path("checks").forEach(v -> assertThat(v.asString()).isIn(checkStates));
        Pattern capability = Pattern.compile(props.path("capabilities").path("items").path("pattern").asString());
        manifest.path("capabilities").forEach(c -> assertThat(c.asString()).matches(capability));
        assertThat(manifest.path("contracts").path("serviceManifest").asString()).isEqualTo("v1");
        assertThat(text).doesNotContain("jdbc:", "password", "localhost");
    }

    @Test
    void manifestIsReadOnly() throws Exception {
        mockMvc.perform(post("/.well-known/asaa-service")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/.well-known/asaa-service").with(jwt())).andExpect(status().isMethodNotAllowed());
    }

    @Test
    void buildValuesAreValidatedBeforeTheyAreServed() {
        assertThat(ServiceManifestController.validCommit("ABCDEF1234567")).isEqualTo("abcdef1234567");
        assertThat(ServiceManifestController.validCommit("not-a-sha")).isNull();
        assertThat(ServiceManifestController.validCommit(null)).isNull();
        assertThat(ServiceManifestController.validEnvironment("local-prod")).isEqualTo("local-prod");
        assertThat(ServiceManifestController.validEnvironment("weird")).isEqualTo("development");
        assertThat(ServiceManifestController.sanitizeVersion("1.2.3<script>")).isEqualTo("1.2.3script");
        assertThat(ServiceManifestController.sanitizeVersion(null)).isEqualTo("0.1.0-SNAPSHOT");
    }

    @Test
    void requestIdIsEchoedWhenSafeAndReplacedWhenNot() throws Exception {
        mockMvc.perform(get("/.well-known/asaa-service").header("X-Request-ID", "trace-12345678"))
            .andExpect(header().string("X-Request-Id", "trace-12345678"));
        String replaced = mockMvc.perform(get("/.well-known/asaa-service").header("X-Request-ID", "bad id\"}{"))
            .andReturn().getResponse().getHeader("X-Request-Id");
        assertThat(replaced).matches("[0-9a-f-]{36}");
        String generated = mockMvc.perform(get("/.well-known/asaa-service"))
            .andReturn().getResponse().getHeader("X-Request-Id");
        assertThat(generated).matches("[0-9a-f-]{36}");
    }

    /** On Render the running service finds its commit in the environment; a build value, when there is one, wins. */
    @Nested
    @TestPropertySource(properties = "RENDER_GIT_COMMIT=ad106e4ad106e4ad106e4ad106e4ad106e4ad106")
    class OnRender {

        @Test
        void reportsTheDeployedCommit() throws Exception {
            assertThat(commit()).isEqualTo("ad106e4ad106e4ad106e4ad106e4ad106e4ad106");
        }

        @Nested
        @TestPropertySource(properties = "ASAA_CLOUD_BUILD_COMMIT=1234567")
        class WithABuildValue {

            @Test
            void theBuildValueWins() throws Exception {
                assertThat(commit()).isEqualTo("1234567");
            }
        }

        @Nested
        @TestPropertySource(properties = "RENDER_GIT_COMMIT=main")
        class Malformed {

            @Test
            void isNotServed() throws Exception {
                assertThat(commit()).isNull();
            }
        }

        private String commit() throws Exception {
            JsonNode commit = JSON.readTree(mockMvc.perform(get("/.well-known/asaa-service")).andReturn().getResponse()
                .getContentAsString()).get("commit");
            return commit.isNull() ? null : commit.asString();
        }
    }
}
