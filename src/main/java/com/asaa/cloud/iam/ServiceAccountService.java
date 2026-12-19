package com.asaa.cloud.iam;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.asaa.cloud.audit.AuditService;
import com.asaa.cloud.identity.AppUser;
import com.asaa.cloud.tenancy.Role;
import com.asaa.cloud.tenancy.TenantAccess;
import com.asaa.cloud.web.ApiExceptions;

/**
 * Service accounts and API keys (IAM-10). Only a person with ADMIN or higher manages them; a service account can
 * never manage service accounts or keys, including its own. The service never grants OWNER.
 *
 * <p>Keys always expire (1 to 365 days) and at most {@value #MAX_ACTIVE_KEYS} may be active per account, which is
 * enough to rotate without downtime: create the new key, switch the client, revoke the old key. Disabling an account
 * revokes its keys and removes its membership, so it loses all access at once.</p>
 */
@Service
public class ServiceAccountService {

    static final int MAX_ACTIVE_KEYS = 2;
    static final int MAX_KEY_DAYS = 365;

    private final JdbcClient jdbc;
    private final TenantAccess access;
    private final AuditService audit;

    ServiceAccountService(JdbcClient jdbc, TenantAccess access, AuditService audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
    }

    public enum AccountState { ACTIVE, DISABLED }

    public enum KeyState { ACTIVE, EXPIRED, REVOKED }

    public record ServiceAccountView(UUID id, UUID organizationId, UUID userId, String name, String description,
                                     Role role, AccountState state, UUID createdBy, Instant createdAt, Instant disabledAt) {
    }

    public record ApiKeyView(UUID id, UUID serviceAccountId, String name, KeyState state, Instant createdAt,
                             Instant expiresAt, Instant lastUsedAt, Instant revokedAt) {
    }

    /** Returned once, at creation: the only time the secret is ever visible. */
    public record CreatedApiKey(ApiKeyView key, String secret) {
    }

    private static final String ACCOUNT_SELECT = """
        SELECT s.id, s.organization_id, s.user_id, s.name, s.description, m.role, s.created_by, s.created_at, s.disabled_at
          FROM service_account s
          LEFT JOIN organization_membership m ON m.organization_id = s.organization_id AND m.user_id = s.user_id
        """;

    private static final String KEY_SELECT = """
        SELECT id, service_account_id, name, created_at, expires_at, last_used_at, revoked_at FROM api_key
        """;

    private void requireManager(AppUser user, UUID organizationId, String action) {
        access.require(user, organizationId, Role.ADMIN, action);
        access.requireHuman(user, organizationId, action);
    }

    @Transactional(readOnly = true)
    public List<ServiceAccountView> list(AppUser user, UUID organizationId) {
        access.require(user, organizationId, Role.ADMIN, "service_account.list");
        return jdbc.sql(ACCOUNT_SELECT + " WHERE s.organization_id = :org ORDER BY s.created_at, s.name")
            .param("org", organizationId).query(ServiceAccountService::account).list();
    }

    @Transactional(readOnly = true)
    public ServiceAccountView get(AppUser user, UUID organizationId, UUID accountId) {
        access.require(user, organizationId, Role.ADMIN, "service_account.read");
        return find(organizationId, accountId);
    }

    @Transactional
    public ServiceAccountView create(AppUser user, UUID organizationId, String name, String description, Role role) {
        requireManager(user, organizationId, "service_account.create");
        if (role == Role.OWNER) {
            throw new ApiExceptions.BadRequest("A service account can be VIEWER, MEMBER or ADMIN, never OWNER");
        }
        if (jdbc.sql("SELECT count(*) FROM service_account WHERE organization_id = :org AND name = :name")
                .param("org", organizationId).param("name", name).query(Long.class).single() > 0) {
            throw new ApiExceptions.Conflict("A service account named '" + name + "' already exists in this organization");
        }
        UUID accountId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.sql("""
                INSERT INTO app_user (id, issuer, subject, email, display_name, created_at, last_seen_at)
                VALUES (:id, :issuer, :subject, NULL, :name, :now, :now)
                """)
            .param("id", userId).param("issuer", AppUser.SERVICE_ACCOUNT_ISSUER).param("subject", accountId.toString())
            .param("name", name).param("now", now).update();
        jdbc.sql("""
                INSERT INTO service_account (id, organization_id, user_id, name, description, created_by, created_at)
                VALUES (:id, :org, :user, :name, :description, :by, :now)
                """)
            .param("id", accountId).param("org", organizationId).param("user", userId).param("name", name)
            .param("description", description).param("by", user.getId()).param("now", now).update();
        jdbc.sql("""
                INSERT INTO organization_membership (organization_id, user_id, role, created_at)
                VALUES (:org, :user, :role, :now)
                """)
            .param("org", organizationId).param("user", userId).param("role", role.name()).param("now", now).update();
        audit.success(user.getId(), organizationId, "service_account.create", "service_account", accountId + " as " + role);
        return find(organizationId, accountId);
    }

    /** Disables the account for good: all keys revoked, membership removed. Disabling twice is a no-op. */
    @Transactional
    public ServiceAccountView disable(AppUser user, UUID organizationId, UUID accountId) {
        requireManager(user, organizationId, "service_account.disable");
        ServiceAccountView account = find(organizationId, accountId);
        if (account.state() == AccountState.DISABLED) {
            return account;
        }
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.sql("UPDATE api_key SET revoked_at = :now, revoked_by = :by WHERE service_account_id = :id AND revoked_at IS NULL")
            .param("now", now).param("by", user.getId()).param("id", accountId).update();
        jdbc.sql("UPDATE service_account SET disabled_at = :now, disabled_by = :by WHERE id = :id")
            .param("now", now).param("by", user.getId()).param("id", accountId).update();
        jdbc.sql("DELETE FROM organization_membership WHERE organization_id = :org AND user_id = :user")
            .param("org", organizationId).param("user", account.userId()).update();
        audit.success(user.getId(), organizationId, "service_account.disable", "service_account", accountId);
        return find(organizationId, accountId);
    }

    @Transactional(readOnly = true)
    public List<ApiKeyView> keys(AppUser user, UUID organizationId, UUID accountId) {
        access.require(user, organizationId, Role.ADMIN, "api_key.list");
        find(organizationId, accountId);
        Instant now = Instant.now();
        return jdbc.sql(KEY_SELECT + " WHERE service_account_id = :id ORDER BY created_at")
            .param("id", accountId).query((rs, n) -> key(rs, now)).list();
    }

    @Transactional
    public CreatedApiKey createKey(AppUser user, UUID organizationId, UUID accountId, String name, int expiresInDays) {
        requireManager(user, organizationId, "api_key.create");
        if (expiresInDays < 1 || expiresInDays > MAX_KEY_DAYS) {
            throw new ApiExceptions.BadRequest("expiresInDays must be between 1 and " + MAX_KEY_DAYS);
        }
        ServiceAccountView account = find(organizationId, accountId);
        if (account.state() == AccountState.DISABLED) {
            throw new ApiExceptions.Conflict("The service account is disabled");
        }
        // Lock the account row so two concurrent requests cannot both pass the active-key limit.
        jdbc.sql("SELECT id FROM service_account WHERE id = :id FOR UPDATE").param("id", accountId).query(UUID.class).single();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        long active = jdbc.sql("""
                SELECT count(*) FROM api_key
                 WHERE service_account_id = :id AND revoked_at IS NULL AND expires_at > :now
                """)
            .param("id", accountId).param("now", Timestamp.from(now)).query(Long.class).single();
        if (active >= MAX_ACTIVE_KEYS) {
            throw new ApiExceptions.Conflict("At most " + MAX_ACTIVE_KEYS + " active keys per service account; revoke one first");
        }
        UUID keyId = UUID.randomUUID();
        ApiKeySecret.Generated generated = ApiKeySecret.generate(keyId);
        Instant expiresAt = now.plus(Duration.ofDays(expiresInDays));
        jdbc.sql("""
                INSERT INTO api_key (id, service_account_id, organization_id, name, secret_hash, created_by, created_at, expires_at)
                VALUES (:id, :account, :org, :name, :hash, :by, :now, :expires)
                """)
            .param("id", keyId).param("account", accountId).param("org", organizationId).param("name", name)
            .param("hash", generated.hash()).param("by", user.getId()).param("now", Timestamp.from(now))
            .param("expires", Timestamp.from(expiresAt)).update();
        audit.success(user.getId(), organizationId, "api_key.create", "api_key", keyId + " for " + accountId);
        return new CreatedApiKey(findKey(accountId, keyId), generated.token());
    }

    /** Revoking takes effect on the next request; revoking twice is a no-op. */
    @Transactional
    public ApiKeyView revokeKey(AppUser user, UUID organizationId, UUID accountId, UUID keyId) {
        requireManager(user, organizationId, "api_key.revoke");
        find(organizationId, accountId);
        ApiKeyView key = findKey(accountId, keyId);
        if (key.revokedAt() == null) {
            jdbc.sql("UPDATE api_key SET revoked_at = :now, revoked_by = :by WHERE id = :id AND revoked_at IS NULL")
                .param("now", Timestamp.from(Instant.now())).param("by", user.getId()).param("id", keyId).update();
            audit.success(user.getId(), organizationId, "api_key.revoke", "api_key", keyId);
        }
        return findKey(accountId, keyId);
    }

    private ServiceAccountView find(UUID organizationId, UUID accountId) {
        return jdbc.sql(ACCOUNT_SELECT + " WHERE s.organization_id = :org AND s.id = :id")
            .param("org", organizationId).param("id", accountId).query(ServiceAccountService::account).optional()
            .orElseThrow(() -> new ApiExceptions.NotFound("Service account not found"));
    }

    private ApiKeyView findKey(UUID accountId, UUID keyId) {
        Instant now = Instant.now();
        return jdbc.sql(KEY_SELECT + " WHERE service_account_id = :account AND id = :id")
            .param("account", accountId).param("id", keyId).query((rs, n) -> key(rs, now)).optional()
            .orElseThrow(() -> new ApiExceptions.NotFound("API key not found"));
    }

    private static ServiceAccountView account(ResultSet rs, int row) throws SQLException {
        String role = rs.getString(6);
        Instant disabledAt = instant(rs.getTimestamp(9));
        return new ServiceAccountView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
            rs.getString(4), rs.getString(5), role == null ? null : Role.valueOf(role),
            disabledAt == null ? AccountState.ACTIVE : AccountState.DISABLED, rs.getObject(7, UUID.class),
            instant(rs.getTimestamp(8)), disabledAt);
    }

    private static ApiKeyView key(ResultSet rs, Instant now) throws SQLException {
        Instant expiresAt = instant(rs.getTimestamp(5));
        Instant revokedAt = instant(rs.getTimestamp(7));
        KeyState state = revokedAt != null ? KeyState.REVOKED : now.isBefore(expiresAt) ? KeyState.ACTIVE : KeyState.EXPIRED;
        return new ApiKeyView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), state,
            instant(rs.getTimestamp(4)), expiresAt, instant(rs.getTimestamp(6)), revokedAt);
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
