package com.asaa.cloud.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;

class ConsoleConfigControllerTest {

    @Test
    void disabledWithoutIssuer() {
        assertThat(new ConsoleConfigController("", "asaa-cloud-console").consoleConfig())
            .isEqualTo(Map.of("authEnabled", false));
    }

    @Test
    void publishesKeycloakEndpointsUnderTheIssuer() {
        Map<String, Object> config = new ConsoleConfigController("http://localhost:8081/realms/asaa-cloud/", "asaa-cloud-console").consoleConfig();
        assertThat(config)
            .containsEntry("authEnabled", true)
            .containsEntry("clientId", "asaa-cloud-console")
            .containsEntry("issuer", "http://localhost:8081/realms/asaa-cloud")
            .containsEntry("authorizationEndpoint", "http://localhost:8081/realms/asaa-cloud/protocol/openid-connect/auth")
            .containsEntry("tokenEndpoint", "http://localhost:8081/realms/asaa-cloud/protocol/openid-connect/token")
            .containsEntry("endSessionEndpoint", "http://localhost:8081/realms/asaa-cloud/protocol/openid-connect/logout")
            .doesNotContainKey("clientSecret");
    }

    @Test
    void usesExplicitEndpointsAndAudienceForOtherProviders() {
        Map<String, Object> config = new ConsoleConfigController("https://tenant.us.auth0.com/", "console-client", "asaa-cloud-api",
            "https://tenant.us.auth0.com/authorize", "https://tenant.us.auth0.com/oauth/token", "https://tenant.us.auth0.com/oidc/logout").consoleConfig();
        assertThat(config)
            .containsEntry("issuer", "https://tenant.us.auth0.com")
            .containsEntry("clientId", "console-client")
            .containsEntry("audience", "asaa-cloud-api")
            .containsEntry("authorizationEndpoint", "https://tenant.us.auth0.com/authorize")
            .containsEntry("tokenEndpoint", "https://tenant.us.auth0.com/oauth/token")
            .containsEntry("endSessionEndpoint", "https://tenant.us.auth0.com/oidc/logout");
    }

    @Test
    void omitsAudienceWhenNotConfigured() {
        assertThat(new ConsoleConfigController("http://localhost:8081/realms/asaa-cloud", "asaa-cloud-console").consoleConfig())
            .doesNotContainKey("audience");
    }
}
