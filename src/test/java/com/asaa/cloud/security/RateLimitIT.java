package com.asaa.cloud.security;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.asaa.cloud.PostgresSupport;
import org.springframework.context.annotation.Import;
import com.asaa.cloud.contract.ContractValidation;

/** The limiter as wired into the real security filter chain, with tiny limits so the test is quick. */
@SpringBootTest(properties = {
    "asaa.cloud.rate-limit.anonymous-per-minute=3",
    "asaa.cloud.rate-limit.authenticated-per-minute=4"
})
@AutoConfigureMockMvc
@Import(ContractValidation.class)
class RateLimitIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    @Autowired
    MockMvc mvc;

    private static RequestPostProcessor from(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    private static RequestPostProcessor user(String subject) {
        return jwt().jwt(j -> j.subject(subject).issuer("https://idp.test/realms/asaa"));
    }

    @Test
    void anonymousCallersAreLimitedPerAddressWithProblemDetails() throws Exception {
        for (int i = 0; i < 3; i++) {
            mvc.perform(get("/api/v1/platform/overview").with(from("192.0.2.10")))
                .andExpect(status().isOk())
                .andExpect(header().string("RateLimit-Limit", "3"));
        }
        mvc.perform(get("/api/v1/platform/overview").with(from("192.0.2.10")))
            .andExpect(status().isTooManyRequests())
            .andExpect(header().string("Retry-After", "20"))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.status").value(429))
            .andExpect(jsonPath("$.title").value("Too many requests"))
            .andExpect(jsonPath("$.instance").doesNotExist());
        // A different address has its own allowance; requests without a token to protected endpoints count too.
        mvc.perform(get("/api/v1/platform/overview").with(from("192.0.2.11"))).andExpect(status().isOk());
        for (int i = 0; i < 3; i++) {
            mvc.perform(get("/api/v1/me").with(from("192.0.2.12"))).andExpect(status().isUnauthorized());
        }
        mvc.perform(get("/api/v1/me").with(from("192.0.2.12"))).andExpect(status().isTooManyRequests());
    }

    @Test
    void signedInCallersAreLimitedPerIdentityNotPerAddress() throws Exception {
        String subject = "rate-" + UUID.randomUUID();
        for (int i = 0; i < 4; i++) {
            // Changing address does not reset a signed-in caller's allowance.
            mvc.perform(get("/api/v1/me").with(user(subject)).with(from("198.51.100." + i)))
                .andExpect(status().isOk());
        }
        mvc.perform(get("/api/v1/me").with(user(subject)).with(from("198.51.100.99")))
            .andExpect(status().isTooManyRequests());
        mvc.perform(get("/api/v1/me").with(user("rate-other-" + UUID.randomUUID())).with(from("198.51.100.99")))
            .andExpect(status().isOk());
    }

    @Test
    void consoleFilesAndHealthAreNotLimited() throws Exception {
        for (int i = 0; i < 6; i++) {
            mvc.perform(get("/actuator/health").with(from("192.0.2.50"))).andExpect(status().isOk());
        }
    }
}
