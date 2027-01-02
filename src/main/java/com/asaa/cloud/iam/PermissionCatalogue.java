package com.asaa.cloud.iam;

import java.util.List;

import com.asaa.cloud.tenancy.Role;

/**
 * What each organization role may do: the least-privilege model the API enforces (RBAC). Each entry names an action
 * as it appears in the audit log, the lowest role that may perform it, and whether only a person (not a service
 * account) may. Roles are cumulative: VIEWER < MEMBER < ADMIN < OWNER. Object actions additionally follow the bucket's
 * own read or write role, which can only be stricter than the entry here.
 * PermissionCatalogueTest checks this list against every access check in the source code, so it cannot drift.
 */
public final class PermissionCatalogue {

    public enum Scope { ORGANIZATION, BUCKET }

    public record Permission(String action, String service, Role minimumRole, boolean peopleOnly, Scope scope,
                             String description) {
    }

    public record RoleView(Role role, String description) {
    }

    public static final List<RoleView> ROLES = List.of(
        new RoleView(Role.VIEWER, "Read-only: organization, members, projects, resources, operations, policy, quotas, buckets"),
        new RoleView(Role.MEMBER, "Viewer, plus create and rename projects, create, delete, start and stop resources, upload and delete objects"),
        new RoleView(Role.ADMIN, "Member, plus rename the organization, manage members, invitations, service accounts, API keys, policy, approvals; read audit log and usage"),
        new RoleView(Role.OWNER, "Admin, plus grant or remove the OWNER role; an organization always keeps one owner"));

    private static Permission org(String action, String service, Role role, String description) {
        return new Permission(action, service, role, false, Scope.ORGANIZATION, description);
    }

    private static Permission person(String action, String service, Role role, String description) {
        return new Permission(action, service, role, true, Scope.ORGANIZATION, description);
    }

    private static Permission bucket(String action, Role role, String description) {
        return new Permission(action, "storage", role, false, Scope.BUCKET, description);
    }

    public static final List<Permission> PERMISSIONS = List.of(
        person("organization.create", "identity", Role.VIEWER, "Create an organization (any signed-in person; becomes its OWNER)"),
        org("organization.read", "identity", Role.VIEWER, "Read the organization"),
        person("organization.rename", "identity", Role.ADMIN, "Change the organization's slug and name"),
        org("membership.list", "identity", Role.VIEWER, "List members and their roles"),
        person("membership.set_role", "identity", Role.ADMIN, "Add a member or change a role (OWNER for the OWNER role)"),
        person("membership.remove", "identity", Role.ADMIN, "Remove a member (OWNER to remove an OWNER; never the last one)"),
        org("invitation.list", "identity", Role.ADMIN, "List invitations"),
        person("invitation.create", "identity", Role.ADMIN, "Invite a person by email (OWNER to invite an OWNER)"),
        person("invitation.withdraw", "identity", Role.ADMIN, "Withdraw a waiting invitation"),
        org("service_account.list", "identity", Role.ADMIN, "List service accounts"),
        org("service_account.read", "identity", Role.ADMIN, "Read a service account"),
        person("service_account.create", "identity", Role.ADMIN, "Create a service account (VIEWER, MEMBER or ADMIN)"),
        person("service_account.disable", "identity", Role.ADMIN, "Disable a service account and all its keys"),
        org("api_key.list", "identity", Role.ADMIN, "List API keys (secrets are never shown again)"),
        person("api_key.create", "identity", Role.ADMIN, "Create an API key (its secret is shown once)"),
        person("api_key.revoke", "identity", Role.ADMIN, "Revoke an API key"),
        org("audit.list", "identity", Role.ADMIN, "Read the audit log"),
        org("audit.export", "identity", Role.ADMIN, "Export the audit log (CSV, NDJSON)"),
        org("audit.verify", "identity", Role.ADMIN, "Check the audit log's hash chain"),
        org("usage.read", "identity", Role.ADMIN, "Read metered usage"),
        org("project.list", "platform", Role.VIEWER, "List projects"),
        org("project.read", "platform", Role.VIEWER, "Read a project"),
        org("project.create", "platform", Role.MEMBER, "Create a project"),
        org("project.rename", "platform", Role.MEMBER, "Change a project's slug and name"),
        org("resource.list", "platform", Role.VIEWER, "List resources (compute, networking, buckets)"),
        org("resource.read", "platform", Role.VIEWER, "Read a resource"),
        org("resource.create", "platform", Role.MEMBER, "Create a resource"),
        org("resource.delete", "platform", Role.MEMBER, "Delete a resource"),
        org("resource.power", "compute", Role.MEMBER, "Start, stop or restart a compute instance"),
        org("operation.list", "platform", Role.VIEWER, "List a resource's operations"),
        org("operation.read", "platform", Role.VIEWER, "Read an operation"),
        org("operation.cancel", "platform", Role.MEMBER, "Cancel a create operation"),
        org("quota.read", "platform", Role.VIEWER, "Read quotas and usage against them"),
        org("policy.read", "platform", Role.VIEWER, "Read the provisioning policy"),
        org("policy.update", "platform", Role.ADMIN, "Replace the provisioning policy"),
        org("approval.list", "platform", Role.VIEWER, "List approval requests"),
        org("approval.read", "platform", Role.VIEWER, "Read an approval request"),
        person("approval.approve", "platform", Role.ADMIN, "Approve a request (never your own)"),
        person("approval.reject", "platform", Role.ADMIN, "Reject a request"),
        org("approval.withdraw", "platform", Role.MEMBER, "Withdraw a request (the requester, or ADMIN)"),
        org("storage.bucket.list", "storage", Role.VIEWER, "List buckets with object counts and sizes"),
        org("storage.bucket.read", "storage", Role.VIEWER, "Read a bucket"),
        org("storage.usage.read", "storage", Role.VIEWER, "Read storage usage and limits"),
        bucket("storage.object.list", Role.VIEWER, "List objects (the bucket's read role)"),
        bucket("storage.object.read", Role.VIEWER, "Read and download objects (the bucket's read role)"),
        bucket("storage.object.sign", Role.VIEWER, "Create an expiring download link (the bucket's read role)"),
        bucket("storage.object.put", Role.MEMBER, "Upload or replace objects (the bucket's write role)"),
        bucket("storage.object.delete", Role.MEMBER, "Delete objects (the bucket's write role)"));

    private PermissionCatalogue() {
    }
}
