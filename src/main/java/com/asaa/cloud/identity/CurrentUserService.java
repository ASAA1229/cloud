package com.asaa.cloud.identity;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.asaa.cloud.web.ApiExceptions;

/**
 * Maps a validated token to an {@link AppUser}, creating the user on first sight.
 * The upsert is a single statement, so concurrent first requests cannot create duplicates.
 */
@Service
public class CurrentUserService {

    private final JdbcClient jdbc;
    private final AppUserRepository users;
    private final IdTokenVerifier idTokens;

    public CurrentUserService(JdbcClient jdbc, AppUserRepository users, IdTokenVerifier idTokens) {
        this.jdbc = jdbc;
        this.users = users;
        this.idTokens = idTokens;
    }

    @Transactional
    public AppUser resolve(Jwt jwt) {
        return users.findById(upsert(jwt)).orElseThrow();
    }

    private UUID upsert(Jwt jwt) {
        String issuer = jwt.getClaimAsString("iss");
        String subject = jwt.getSubject();
        if (issuer == null || issuer.isBlank() || subject == null || subject.isBlank()) {
            throw new ApiExceptions.Forbidden("Token has no issuer or subject");
        }
        Timestamp now = Timestamp.from(Instant.now());
        return jdbc.sql("""
                INSERT INTO app_user (id, issuer, subject, email, display_name, created_at, last_seen_at)
                VALUES (:id, :issuer, :subject, :email, :name, :now, :now)
                ON CONFLICT (issuer, subject) DO UPDATE
                   SET email = COALESCE(EXCLUDED.email, app_user.email),
                       display_name = COALESCE(EXCLUDED.display_name, app_user.display_name),
                       last_seen_at = EXCLUDED.last_seen_at
                RETURNING id
                """)
            .param("id", UUID.randomUUID())
            .param("issuer", issuer)
            .param("subject", subject)
            .param("email", jwt.getClaimAsString("email"))
            .param("name", displayName(jwt))
            .param("now", now)
            .query(UUID.class)
            .single();
    }

    /**
     * Stores the caller's name and verified email from their ID token. Needed for providers whose access tokens carry
     * neither (Auth0); without it members, approvals and the audit log could only show user ids.
     */
    @Transactional
    public AppUser updateProfile(Jwt jwt, String idToken) {
        Jwt verified = idTokens.verify(jwt, idToken);
        UUID id = upsert(jwt);
        jdbc.sql("UPDATE app_user SET email = COALESCE(:email, email), display_name = COALESCE(:name, display_name) WHERE id = :id")
            .param("email", Boolean.TRUE.equals(verified.getClaimAsBoolean("email_verified")) ? verified.getClaimAsString("email") : null)
            .param("name", displayName(verified))
            .param("id", id)
            .update();
        return users.findById(id).orElseThrow();
    }

    private static String displayName(Jwt jwt) {
        String name = jwt.getClaimAsString("name");
        return name != null ? name : jwt.getClaimAsString("preferred_username");
    }
}
