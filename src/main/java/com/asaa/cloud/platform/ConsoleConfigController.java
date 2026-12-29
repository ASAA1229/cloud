package com.asaa.cloud.platform;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Public, non-secret settings the browser console needs to sign users in with authorization code + PKCE.
 * By default the endpoints follow Keycloak's layout under the issuer (ADR RP-3); the issuer is the browser-facing
 * address. Providers with another layout (for example Auth0: /authorize, /oauth/token, /oidc/logout) set the three
 * endpoints explicitly. The audience is sent with the authorization request so providers that need it (Auth0) issue
 * an access token for this API; Keycloak ignores it.
 */
@Tag(name = "Platform")
@RestController
@RequestMapping("/api/v1/platform")
public class ConsoleConfigController {

    private final String issuer;
    private final String clientId;
    private final String audience;
    private final String authorizationEndpoint;
    private final String tokenEndpoint;
    private final String endSessionEndpoint;

    @Autowired
    public ConsoleConfigController(@Value("${asaa.cloud.oidc.issuer-uri:}") String issuer,
                                   @Value("${asaa.cloud.console.client-id:asaa-cloud-console}") String clientId,
                                   @Value("${asaa.cloud.oidc.audience:}") String audience,
                                   @Value("${asaa.cloud.oidc.authorization-endpoint:}") String authorizationEndpoint,
                                   @Value("${asaa.cloud.oidc.token-endpoint:}") String tokenEndpoint,
                                   @Value("${asaa.cloud.oidc.end-session-endpoint:}") String endSessionEndpoint) {
        this.issuer = issuer == null ? "" : issuer.replaceAll("/+$", "");
        this.clientId = clientId;
        this.audience = audience == null ? "" : audience.trim();
        this.authorizationEndpoint = trimmed(authorizationEndpoint);
        this.tokenEndpoint = trimmed(tokenEndpoint);
        this.endSessionEndpoint = trimmed(endSessionEndpoint);
    }

    public ConsoleConfigController(String issuer, String clientId) {
        this(issuer, clientId, "", "", "", "");
    }

    @Operation(operationId = "getConsoleConfig", summary = "Public sign-in settings the web console needs")
    @GetMapping("/console-config")
    public Map<String, Object> consoleConfig() {
        if (!StringUtils.hasText(issuer)) {
            return Map.of("authEnabled", false);
        }
        String oidc = issuer + "/protocol/openid-connect";
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("authEnabled", true);
        config.put("issuer", issuer);
        config.put("clientId", clientId);
        config.put("scope", "openid profile email");
        config.put("authorizationEndpoint", orDefault(authorizationEndpoint, oidc + "/auth"));
        config.put("tokenEndpoint", orDefault(tokenEndpoint, oidc + "/token"));
        config.put("endSessionEndpoint", orDefault(endSessionEndpoint, oidc + "/logout"));
        if (StringUtils.hasText(audience)) {
            config.put("audience", audience);
        }
        return config;
    }

    private static String trimmed(String value) {
        return value == null ? "" : value.trim();
    }

    private static String orDefault(String value, String fallback) {
        return StringUtils.hasText(value) ? value : fallback;
    }
}
