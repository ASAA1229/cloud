package com.asaa.cloud.rowsecurity;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

/** Test data: an organization with at least one row in every table that holds organization data. */
final class Organizations {

    /** The column that names the organization, per table, where it is not organization_id. */
    static String owner(String table) {
        return switch (table) {
            case "organization" -> "id";
            case "audit_chain" -> "chain_id";
            case "storage_object_content" -> "(SELECT o.organization_id FROM storage_object o WHERE o.id = object_id)";
            default -> "organization_id";
        };
    }

    private Organizations() {
    }

    /** Written as the tables' owner; works on the V11 schema too. */
    static UUID seed(JdbcTemplate owner) {
        UUID org = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        UUID account = UUID.randomUUID();
        UUID project = UUID.randomUUID();
        UUID resource = UUID.randomUUID();
        UUID object = UUID.randomUUID();
        String slug = "o-" + org.toString().substring(0, 13);
        for (UUID u : new UUID[] {user, account}) {
            owner.update("INSERT INTO app_user (id, issuer, subject, verified_email, created_at, last_seen_at) VALUES (?, 'seed', ?, ?, now(), now())",
                u, u.toString(), u + "@example.test");
        }
        owner.update("INSERT INTO organization (id, slug, name, created_at, created_by) VALUES (?, ?, 'x', now(), ?)", org, slug, user);
        owner.update("INSERT INTO organization_membership VALUES (?, ?, 'OWNER', now())", org, user);
        owner.update("INSERT INTO organization_invitation VALUES (gen_random_uuid(), ?, ?, 'VIEWER', 'PENDING', ?, now(), now() + interval '1 day', NULL)",
            org, org + "@example.test", user);
        owner.update("INSERT INTO organization_quota VALUES (?, 'resources.total', 7)", org);
        owner.update("INSERT INTO project VALUES (?, ?, 'p-1', 'x', now(), ?)", project, org, user);
        owner.update("""
            INSERT INTO cloud_resource (id, organization_id, project_id, type, name, provider_id, simulated, state, spec, created_at, created_by, updated_at)
            VALUES (?, ?, ?, 'storage.bucket', 'r-1', 'row-security-test', false, 'ACTIVE', '{}', now(), ?, now())""", resource, org, project, user);
        owner.update("INSERT INTO idempotency_record VALUES (?, 'k', 'h', ?, ?, now())", org, resource, user);
        owner.update("""
            INSERT INTO resource_operation (id, organization_id, project_id, resource_id, provider_id, kind, state, attempts, max_attempts,
                next_attempt_at, deadline_at, cancel_requested, created_at, updated_at)
            VALUES (gen_random_uuid(), ?, ?, ?, 'row-security-test', 'CREATE', 'SUCCEEDED', 1, 1, now(), now(), false, now(), now())""",
            org, project, resource);
        owner.update("INSERT INTO provisioning_policy VALUES (?, '{}', ?, now())", org, user);
        owner.update("""
            INSERT INTO approval_request (id, organization_id, project_id, resource_id, requested_by, reasons, state, expires_at, created_at)
            VALUES (gen_random_uuid(), ?, ?, ?, ?, 'r', 'REJECTED', now(), now())""", org, project, resource, user);
        owner.update("INSERT INTO service_account (id, organization_id, user_id, name, created_by, created_at) VALUES (?, ?, ?, 's-1', ?, now())",
            account, org, account, user);
        owner.update("""
            INSERT INTO api_key (id, service_account_id, organization_id, name, secret_hash, created_by, created_at, expires_at)
            VALUES (gen_random_uuid(), ?, ?, 'k', sha256('x'), ?, now(), now() + interval '1 day')""", account, org, user);
        owner.update("""
            INSERT INTO usage_event (organization_id, project_id, resource_id, resource_type, provider_id, simulated, event, occurred_at)
            VALUES (?, ?, ?, 'storage.bucket', 'row-security-test', false, 'START', now())""", org, project, resource);
        owner.update("INSERT INTO storage_bucket VALUES (?, ?, ?, 'r-1', 'VIEWER', 'MEMBER', now())", resource, org, project);
        owner.update("INSERT INTO storage_object VALUES (?, ?, ?, 'a.txt', 1, 'text/plain', 'x', ?, now(), ?, now())", object, resource, org, user, user);
        owner.update("INSERT INTO storage_object_content VALUES (?, 'x')", object);
        owner.update("INSERT INTO audit_event (occurred_at, actor_user_id, organization_id, action, outcome) VALUES (now(), ?, ?, 'seed', 'SUCCESS')", user, org);
        return org;
    }

    static UUID ownerOf(JdbcTemplate owner, UUID org) {
        return owner.queryForObject("SELECT created_by FROM organization WHERE id = ?", UUID.class, org);
    }
}
