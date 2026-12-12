package com.asaa.cloud.platform;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(PlatformOverviewController.class)
class PlatformOverviewControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void overviewReturnsPlatformAndInitialServiceCatalogue() throws Exception {
        mockMvc.perform(get("/api/v1/platform/overview"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.platform").value("ASAA Cloud"))
            .andExpect(jsonPath("$.stage").value("foundation"))
            .andExpect(jsonPath("$.services.length()").value(5))
            .andExpect(jsonPath("$.services[0].id").value("identity"));
    }
}
