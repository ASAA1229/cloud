package com.asaa.cloud.observability;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;

/**
 * The Prometheus scrape endpoint ({@code /actuator/prometheus}, OBS-03) has its own filter chain: it accepts only
 * {@code Authorization: Bearer <ASAA_METRICS_SCRAPE_TOKEN>} (compared in constant time), not user tokens or API keys.
 * Without a configured token it is closed (401), so metrics are never public by accident.
 */
@Configuration
public class MetricsSecurity {

    static final int MIN_TOKEN_LENGTH = 32;

    @Bean
    @Order(1)
    SecurityFilterChain metricsFilterChain(HttpSecurity http,
                                           @Value("${asaa.cloud.metrics.scrape-token:}") String scrapeToken) throws Exception {
        String token = scrapeToken == null ? "" : scrapeToken.strip();
        if (!token.isEmpty() && token.length() < MIN_TOKEN_LENGTH) {
            throw new IllegalStateException("asaa.cloud.metrics.scrape-token must be at least " + MIN_TOKEN_LENGTH
                + " characters (for example: openssl rand -hex 32)");
        }
        byte[] expected = ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
        http.securityMatcher("/actuator/prometheus")
            .authorizeHttpRequests(auth -> auth.anyRequest().access((authentication, context) -> {
                String header = context.getRequest().getHeader("Authorization");
                boolean ok = !token.isEmpty() && header != null
                    && MessageDigest.isEqual(header.getBytes(StandardCharsets.UTF_8), expected);
                return new AuthorizationDecision(ok);
            }))
            .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .requestCache(cache -> cache.disable())
            // Read-only GET with a bearer header, no cookies or sessions: CSRF does not apply.
            .csrf(csrf -> csrf.disable());
        return http.build();
    }
}
