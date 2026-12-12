package com.asaa.cloud.platform;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.asaa.cloud.security.SecurityConfig;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(PlatformOverviewController.class)
@Import(SecurityConfig.class)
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

    @Test
    void overviewNeverClaimsAServiceBeyondPlannedOrFoundation() throws Exception {
        mockMvc.perform(get("/api/v1/platform/overview"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.services[?(@.status != 'planned' && @.status != 'foundation')]", hasSize(0)));
    }

    @Test
    void overviewIsPublicForReadsOnly() throws Exception {
        mockMvc.perform(post("/api/v1/platform/overview"))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/platform/overview").with(jwt()))
            .andExpect(status().isMethodNotAllowed());
    }
}
