package com.asaa.cloud.contract;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;

/**
 * Import into an integration test to check every MockMvc response against the committed OpenAPI contract.
 */
@TestConfiguration(proxyBeanMethods = false)
public class ContractValidation {

    @Bean
    MockMvcBuilderCustomizer contractCheckedResponses() {
        return builder -> builder.alwaysExpect(result -> ApiContract.get().check(
            result.getRequest().getMethod(),
            result.getRequest().getRequestURI(),
            result.getResponse().getStatus(),
            result.getResponse().getContentType(),
            result.getResponse().getContentAsString()));
    }
}
