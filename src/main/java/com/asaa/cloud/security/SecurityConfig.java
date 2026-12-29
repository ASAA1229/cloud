package com.asaa.cloud.security;

import java.net.URI;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.util.StringUtils;

import com.asaa.cloud.iam.ApiKeyAuthenticationManager;
import com.asaa.cloud.iam.ApiKeySecret;
import com.asaa.cloud.identity.IdTokenVerifier;

/**
 * Deny by default. Only the console's static files, the public platform overview, the ecosystem service manifest,
 * signed object download links, the OpenAPI contract and health/info are open;
 * every other request needs a valid bearer token: a JWT from the configured OIDC provider, or a service-account
 * API key (IAM-10).
 * The API is stateless: no sessions, no cookies, so CSRF protection is not applicable.
 * API calls are rate limited per signed-in identity or, for anonymous callers, per address ({@link RateLimiter}).
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http,
                                            @Value("${asaa.cloud.oidc.issuer-uri:}") String issuer,
                                            RateLimiter rateLimiter,
                                            JwtDecoder jwtDecoder,
                                            ObjectProvider<ApiKeyAuthenticationManager> apiKeyManager) throws Exception {
        // Bearer tokens are either OIDC access tokens (JWT) or service-account API keys (IAM-10, prefix asaa_sk_).
        // The prefix decides which manager checks the token; neither falls back to the other.
        // Web-layer test slices have no database and so no key manager: keys are then rejected, never accepted.
        ApiKeyAuthenticationManager available = apiKeyManager.getIfAvailable();
        AuthenticationManager apiKeys = available != null ? available : authentication -> {
            throw new InvalidBearerTokenException("API keys are not available");
        };
        DefaultBearerTokenResolver bearerTokens = new DefaultBearerTokenResolver();
        AuthenticationManager jwts = new ProviderManager(new JwtAuthenticationProvider(jwtDecoder));
        AuthenticationManagerResolver<HttpServletRequest> managers =
            request -> ApiKeySecret.looksLikeKey(bearerTokens.resolve(request)) ? apiKeys : jwts;
        http
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.GET, "/", "/index.html", "/app.js", "/styles.css", "/favicon.ico").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/platform/overview", "/api/v1/platform/console-config").permitAll()
                // ASAA ecosystem service manifest (contracts/asaa-ecosystem/v1): public, secret-free, read-only
                .requestMatchers(HttpMethod.GET, "/.well-known/asaa-service").permitAll()
                // Signed object download links: the HMAC signature in the link is the authorization (StorageService)
                .requestMatchers(HttpMethod.GET, "/api/v1/storage/signed/*").permitAll()
                .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                // OpenAPI contract of the API (DEV-02): off by default (springdoc.api-docs.enabled); public when enabled
                .requestMatchers(HttpMethod.GET, "/v3/api-docs").permitAll()
                .requestMatchers("/error").permitAll()
                .anyRequest().authenticated())
            .oauth2ResourceServer(oauth -> oauth
                .bearerTokenResolver(bearerTokens)
                .authenticationManagerResolver(managers))
            .addFilterAfter(new RateLimitFilter(rateLimiter), BearerTokenAuthenticationFilter.class)
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .csrf(csrf -> csrf.disable())
            .headers(headers -> headers
                .contentSecurityPolicy(csp -> csp.policyDirectives(contentSecurityPolicy(issuer)))
                .referrerPolicy(referrer -> referrer.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER)));
        return http.build();
    }

    @Bean
    RateLimiter rateLimiter(@Value("${asaa.cloud.rate-limit.enabled:true}") boolean enabled,
                            @Value("${asaa.cloud.rate-limit.authenticated-per-minute:300}") long authenticatedPerMinute,
                            @Value("${asaa.cloud.rate-limit.anonymous-per-minute:60}") long anonymousPerMinute,
                            @Value("${asaa.cloud.rate-limit.max-tracked-clients:100000}") int maxClients) {
        return new RateLimiter(enabled, authenticatedPerMinute, anonymousPerMinute, maxClients);
    }

    /**
     * Scripts only from this app (no inline script), network calls only to this app and the identity provider,
     * no framing. The console's web fonts are the only third-party content allowed.
     */
    static String contentSecurityPolicy(String issuer) {
        String idp = originOf(issuer);
        return String.join("; ",
            "default-src 'self'",
            "script-src 'self'",
            "style-src 'self' https://fonts.googleapis.com",
            "font-src 'self' https://fonts.gstatic.com",
            "img-src 'self' data:",
            "connect-src 'self'" + (idp.isEmpty() ? "" : " " + idp),
            "form-action 'self'" + (idp.isEmpty() ? "" : " " + idp),
            "frame-ancestors 'none'",
            "base-uri 'none'",
            "object-src 'none'");
    }

    private static String originOf(String url) {
        if (!StringUtils.hasText(url)) {
            return "";
        }
        URI uri = URI.create(url);
        return uri.getScheme() + "://" + uri.getAuthority();
    }

    /**
     * Without an issuer configured every token is rejected, so the API stays closed rather than open.
     * With an issuer, tokens must be signed by it, unexpired, issued by it, and carry the configured audience.
     * Signing keys come from the issuer's metadata, or from jwk-set-uri when the app reaches the provider at a
     * different (internal) address than the one in the tokens; the issuer claim is checked either way.
     * Keys/metadata are fetched on first use, so the app starts even if the provider is not up yet.
     */
    @Bean
    JwtDecoder jwtDecoder(@Value("${asaa.cloud.oidc.issuer-uri:}") String issuer,
                          @Value("${asaa.cloud.oidc.jwk-set-uri:}") String jwkSetUri,
                          @Value("${asaa.cloud.oidc.audience:asaa-cloud-api}") String audience) {
        if (!StringUtils.hasText(issuer)) {
            return token -> {
                throw new BadJwtException("No identity provider is configured (asaa.cloud.oidc.issuer-uri)");
            };
        }
        return decoder(issuer, jwkSetUri, audience);
    }

    /** Verifies ID tokens of the console client: same provider and keys, but the audience is the client id. */
    @Bean
    IdTokenVerifier idTokenVerifier(@Value("${asaa.cloud.oidc.issuer-uri:}") String issuer,
                                    @Value("${asaa.cloud.oidc.jwk-set-uri:}") String jwkSetUri,
                                    @Value("${asaa.cloud.console.client-id:asaa-cloud-console}") String clientId) {
        return new IdTokenVerifier(StringUtils.hasText(issuer) ? decoder(issuer, jwkSetUri, clientId) : token -> {
            throw new BadJwtException("No identity provider is configured (asaa.cloud.oidc.issuer-uri)");
        });
    }

    private static JwtDecoder decoder(String issuer, String jwkSetUri, String audience) {
        OAuth2TokenValidator<Jwt> validator = new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(issuer),
            new JwtClaimValidator<List<String>>(JwtClaimNames.AUD, aud -> aud != null && aud.contains(audience)));
        return new LazyJwtDecoder(() -> {
            NimbusJwtDecoder decoder = StringUtils.hasText(jwkSetUri)
                ? NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build()
                : NimbusJwtDecoder.withIssuerLocation(issuer).build();
            decoder.setJwtValidator(validator);
            return decoder;
        });
    }
}
