package com.asaa.cloud.iam;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.asaa.cloud.identity.AppUser;
import com.asaa.cloud.observability.PlatformMetrics;
import com.asaa.cloud.rowsecurity.PlatformPath;
import com.asaa.cloud.rowsecurity.RowSecurity;

/**
 * Authenticates {@code Authorization: Bearer asaa_sk_...} API keys (IAM-10). On success the request carries the same
 * kind of principal as a signed-in person (a {@link Jwt} built here, never sent anywhere), whose issuer is
 * {@link AppUser#SERVICE_ACCOUNT_ISSUER} and whose subject is the service account's identity, so controllers,
 * tenant-access checks, rate limiting and audit work unchanged.
 *
 * <p>Every failure (unknown, malformed, wrong secret, expired, revoked, disabled account) gives the same 401, so a
 * caller cannot tell which check failed.</p>
 */
@Component
public class ApiKeyAuthenticationManager implements AuthenticationManager {

    /** last_used_at is written at most this often per key, so busy keys do not cause a write per request. */
    private static final Duration LAST_USED_GRANULARITY = Duration.ofMinutes(1);
    /** Hash compared when the key id is unknown, so a miss takes as long as a wrong secret. */
    private static final byte[] DUMMY_HASH = ApiKeySecret.hash("not-a-real-secret");

    private final JdbcClient jdbc;
    private final PlatformMetrics metrics;
    private final RowSecurity rowSecurity;
    private final TransactionTemplate transaction;

    public ApiKeyAuthenticationManager(JdbcClient jdbc, PlatformMetrics metrics, RowSecurity rowSecurity,
                                       TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.metrics = metrics;
        this.rowSecurity = rowSecurity;
        this.transaction = transaction;
    }

    private record KeyRow(UUID keyId, byte[] secretHash, Instant expiresAt, Instant revokedAt, Instant lastUsedAt,
                          Instant disabledAt, String issuer, String subject, String accountName, UUID organizationId) {
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        try {
            Authentication result = check(authentication);
            metrics.apiKeyAuthentication(true);
            return result;
        } catch (AuthenticationException e) {
            metrics.apiKeyAuthentication(false);
            throw e;
        }
    }

    private Authentication check(Authentication authentication) {
        if (!(authentication instanceof BearerTokenAuthenticationToken bearer)) {
            throw new InvalidBearerTokenException("Unsupported credentials");
        }
        ApiKeySecret.Parsed parsed = ApiKeySecret.parse(bearer.getToken()).orElseThrow(ApiKeyAuthenticationManager::invalid);
        KeyRow row = rowSecurity.platform(PlatformPath.API_KEY_LOOKUP, () -> jdbc.sql("""
                SELECT k.id, k.secret_hash, k.expires_at, k.revoked_at, k.last_used_at, s.disabled_at,
                       u.issuer, u.subject, s.name, s.organization_id
                  FROM api_key k
                  JOIN service_account s ON s.id = k.service_account_id
                  JOIN app_user u ON u.id = s.user_id
                 WHERE k.id = :id
                """)
            .param("id", parsed.keyId())
            .query((rs, n) -> new KeyRow(rs.getObject(1, UUID.class), rs.getBytes(2), instant(rs.getTimestamp(3)),
                instant(rs.getTimestamp(4)), instant(rs.getTimestamp(5)), instant(rs.getTimestamp(6)),
                rs.getString(7), rs.getString(8), rs.getString(9), rs.getObject(10, UUID.class)))
            .optional()).orElse(null);
        boolean secretOk = ApiKeySecret.matches(parsed.secret(), row == null ? DUMMY_HASH : row.secretHash());
        Instant now = Instant.now();
        if (row == null || !secretOk || row.revokedAt() != null || row.disabledAt() != null
                || !now.isBefore(row.expiresAt()) || !AppUser.SERVICE_ACCOUNT_ISSUER.equals(row.issuer())) {
            throw invalid();
        }
        if (row.lastUsedAt() == null || row.lastUsedAt().isBefore(now.minus(LAST_USED_GRANULARITY))) {
            transaction.executeWithoutResult(status -> {
                rowSecurity.enter(row.organizationId());
                jdbc.sql("UPDATE api_key SET last_used_at = :now WHERE id = :id")
                    .param("now", Timestamp.from(now)).param("id", row.keyId()).update();
            });
        }
        Jwt principal = Jwt.withTokenValue("api-key:" + row.keyId())
            .header("alg", "none")
            .issuer(row.issuer())
            .subject(row.subject())
            .claim("name", row.accountName())
            .claim("asaa_api_key_id", row.keyId().toString())
            .claim("asaa_organization_id", row.organizationId().toString())
            .issuedAt(now)
            .expiresAt(row.expiresAt())
            .build();
        return new JwtAuthenticationToken(principal, List.of(), row.subject());
    }

    private static InvalidBearerTokenException invalid() {
        return new InvalidBearerTokenException("Invalid API key");
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
