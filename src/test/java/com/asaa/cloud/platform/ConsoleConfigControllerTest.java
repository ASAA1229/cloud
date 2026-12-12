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
}
