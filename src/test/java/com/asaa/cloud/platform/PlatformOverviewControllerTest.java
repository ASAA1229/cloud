package com.asaa.cloud.platform;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.asaa.cloud.security.SecurityConfig;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(PlatformOverviewController.class)
@Import({SecurityConfig.class, ServiceStatusService.class})
class PlatformOverviewControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void overviewReturnsPlatformAndInitialServiceCatalogue() throws Exception {
        mockMvc.perform(get("/api/v1/platform/overview").accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.platform").value("ASAA Cloud"))
            .andExpect(jsonPath("$.stage").value("foundation"))
            .andExpect(jsonPath("$.environment").value("local-development"))
            .andExpect(jsonPath("$.generatedAt").isString())
            .andExpect(jsonPath("$.services.length()").value(5))
            .andExpect(jsonPath("$.services[0].id").value("identity"));
    }

    /**
     * This web slice has no database, no provisioning catalogue and no storage backend, so the computed statuses must say
     * so: nothing may be reported as operational without its checks passing.
     */
    @Test
    void statusesAreComputedFromChecksNotLabels() throws Exception {
        mockMvc.perform(get("/api/v1/platform/overview"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.services[?(@.status == 'operational')]", hasSize(0)))
            .andExpect(jsonPath("$.services[?(@.id == 'identity')].status").value(hasItem("unavailable")))
            .andExpect(jsonPath("$.services[?(@.id == 'storage')].status").value(hasItem("planned")))
            .andExpect(jsonPath("$.services[?(@.id == 'compute')].checks[*].name").value(hasItem("Database reachable")))
            .andExpect(jsonPath("$.services[0].checks[0].kind").value("IMPLEMENTATION"))
            .andExpect(jsonPath("$.services[0].summary").isString());
    }

    @Test
    void overviewIsPublicForReadsOnly() throws Exception {
        mockMvc.perform(post("/api/v1/platform/overview"))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/platform/overview").with(jwt()))
            .andExpect(status().isMethodNotAllowed());
    }

    @Nested
    @TestPropertySource(properties = "RENDER=true")
    class OnRender {

        @Test
        void aHostedCopyDoesNotCallItselfLocal() throws Exception {
            mockMvc.perform(get("/api/v1/platform/overview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.environment").value("hosted-preview"))
                .andExpect(jsonPath("$.stage").value("foundation"));
        }
    }
}
