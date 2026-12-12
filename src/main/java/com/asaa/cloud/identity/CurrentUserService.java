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

    public CurrentUserService(JdbcClient jdbc, AppUserRepository users) {
        this.jdbc = jdbc;
        this.users = users;
    }

    @Transactional
    public AppUser resolve(Jwt jwt) {
        String issuer = jwt.getClaimAsString("iss");
        String subject = jwt.getSubject();
        if (issuer == null || issuer.isBlank() || subject == null || subject.isBlank()) {
            throw new ApiExceptions.Forbidden("Token has no issuer or subject");
        }
        Timestamp now = Timestamp.from(Instant.now());
        UUID id = jdbc.sql("""
                INSERT INTO app_user (id, issuer, subject, email, display_name, created_at, last_seen_at)
                VALUES (:id, :issuer, :subject, :email, :name, :now, :now)
                ON CONFLICT (issuer, subject) DO UPDATE
                   SET email = EXCLUDED.email, display_name = EXCLUDED.display_name, last_seen_at = EXCLUDED.last_seen_at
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
        return users.findById(id).orElseThrow();
    }

    private static String displayName(Jwt jwt) {
        String name = jwt.getClaimAsString("name");
        return name != null ? name : jwt.getClaimAsString("preferred_username");
    }
}
