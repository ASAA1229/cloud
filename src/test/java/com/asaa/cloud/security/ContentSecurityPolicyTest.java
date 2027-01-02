package com.asaa.cloud.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ContentSecurityPolicyTest {

    @Test
    void allowsOnlyTheIdentityProviderOriginForConnections() {
        String csp = SecurityConfig.contentSecurityPolicy("http://localhost:8081/realms/asaa-cloud");
        assertThat(csp)
            .contains("script-src 'self'")
            .doesNotContain("unsafe-inline")
            .doesNotContain("unsafe-eval")
            .contains("connect-src 'self' http://localhost:8081;")
            .contains("frame-ancestors 'none'")
            .contains("object-src 'none'");
    }

    @Test
    void withoutIssuerOnlySelf() {
        assertThat(SecurityConfig.contentSecurityPolicy("")).contains("connect-src 'self';");
    }

    /**
     * The console on Vercel (static/vercel.json) has the same policy as the one this server sends, for the hosted identity
     * provider. So what the browser tests prove about the pages here holds there too; ConsoleHostedCspIT covers the rest.
     */
    @Test
    void theHostedConsoleSendsTheSamePolicy() throws Exception {
        JsonNode vercel = JsonMapper.builder().build().readTree(Files.readString(Path.of("src/main/resources/static/vercel.json")));
        JsonNode rule = vercel.path("headers").path(0);
        assertThat(rule.path("source").asString()).isEqualTo("/(.*)");
        String policy = null;
        for (JsonNode header : rule.path("headers")) {
            if ("Content-Security-Policy".equals(header.path("key").asString())) {
                policy = header.path("value").asString();
            }
        }
        assertThat(policy).isEqualTo(SecurityConfig.contentSecurityPolicy("https://dev-w6xjx46hg3jssm5m.us.auth0.com"));
    }
}
