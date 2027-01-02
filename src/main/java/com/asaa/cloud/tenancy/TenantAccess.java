package com.asaa.cloud.tenancy;

import java.util.UUID;

import org.springframework.stereotype.Component;

import com.asaa.cloud.audit.AuditService;
import com.asaa.cloud.identity.AppUser;
import com.asaa.cloud.rowsecurity.RowSecurity;
import com.asaa.cloud.web.ApiExceptions;

/**
 * The single place where organization access is decided. Server-side, deny by default:
 * - not a member (or the organization does not exist): 404, so outsiders cannot probe which organizations exist;
 * - member with too low a role: 403.
 * Both denials are written to the audit log.
 *
 * <p>It is also what opens the organization to the database ({@link RowSecurity}), for the caller's transaction only: a
 * request that skips this check finds no rows. So it needs a transaction that also covers the queries that follow.
 */
@Component
public class TenantAccess {

    private final MembershipRepository memberships;
    private final AuditService audit;
    private final RowSecurity rowSecurity;

    TenantAccess(MembershipRepository memberships, AuditService audit, RowSecurity rowSecurity) {
        this.memberships = memberships;
        this.audit = audit;
        this.rowSecurity = rowSecurity;
    }

    public Membership require(AppUser user, UUID organizationId, Role required, String action) {
        rowSecurity.enter(organizationId);
        Membership membership = memberships.findById(new Membership.Key(organizationId, user.getId())).orElse(null);
        if (membership == null) {
            rowSecurity.leave();
            audit.denied(user.getId(), organizationId, action, "organization", organizationId, "not a member");
            throw new ApiExceptions.NotFound("Organization not found");
        }
        if (!membership.getRole().atLeast(required)) {
            rowSecurity.leave();
            audit.denied(user.getId(), organizationId, action, "organization", organizationId,
                "role " + membership.getRole() + " below required " + required);
            throw new ApiExceptions.Forbidden("This action requires the " + required + " role or higher");
        }
        return membership;
    }

    /** For background work on somebody's behalf: whether they still have at least this role. Nothing is audited. */
    public boolean stillHas(UUID userId, UUID organizationId, Role required) {
        return memberships.findById(new Membership.Key(organizationId, userId))
            .filter(m -> m.getRole().atLeast(required)).isPresent();
    }

    /**
     * Actions that only a person may take (IAM-10): creating organizations, changing memberships, managing service
     * accounts and API keys, and deciding approvals. A service account gets 403 and the attempt is audited.
     */
    public void requireHuman(AppUser user, UUID organizationId, String action) {
        if (user.isServiceAccount()) {
            audit.denied(user.getId(), organizationId, action, "organization", organizationId, "service accounts may not do this");
            throw new ApiExceptions.Forbidden("A service account may not perform this action; a person must");
        }
    }
}
