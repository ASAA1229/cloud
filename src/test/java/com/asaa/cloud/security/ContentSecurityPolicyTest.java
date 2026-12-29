package com.asaa.cloud.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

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
}
