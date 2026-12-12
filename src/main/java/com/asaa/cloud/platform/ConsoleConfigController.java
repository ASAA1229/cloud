package com.asaa.cloud.platform;

import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public, non-secret settings the browser console needs to sign users in with authorization code + PKCE.
 * Endpoints follow Keycloak's layout under the issuer (ADR RP-3); the issuer is the browser-facing address.
 */
@RestController
@RequestMapping("/api/v1/platform")
public class ConsoleConfigController {

    private final String issuer;
    private final String clientId;

    public ConsoleConfigController(@Value("${asaa.cloud.oidc.issuer-uri:}") String issuer,
                                   @Value("${asaa.cloud.console.client-id:asaa-cloud-console}") String clientId) {
        this.issuer = issuer == null ? "" : issuer.replaceAll("/+$", "");
        this.clientId = clientId;
    }

    @GetMapping("/console-config")
    public Map<String, Object> consoleConfig() {
        if (!StringUtils.hasText(issuer)) {
            return Map.of("authEnabled", false);
        }
        String oidc = issuer + "/protocol/openid-connect";
        return Map.of(
            "authEnabled", true,
            "issuer", issuer,
            "clientId", clientId,
            "scope", "openid",
            "authorizationEndpoint", oidc + "/auth",
            "tokenEndpoint", oidc + "/token",
            "endSessionEndpoint", oidc + "/logout");
    }
}
