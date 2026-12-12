package com.asaa.cloud.tenancy;

import java.util.UUID;

import org.springframework.stereotype.Component;

import com.asaa.cloud.audit.AuditService;
import com.asaa.cloud.identity.AppUser;
import com.asaa.cloud.web.ApiExceptions;

/**
 * The single place where organization access is decided. Server-side, deny by default:
 * - not a member (or the organization does not exist): 404, so outsiders cannot probe which organizations exist;
 * - member with too low a role: 403.
 * Both denials are written to the audit log.
 */
@Component
public class TenantAccess {

    private final MembershipRepository memberships;
    private final AuditService audit;

    TenantAccess(MembershipRepository memberships, AuditService audit) {
        this.memberships = memberships;
        this.audit = audit;
    }

    public Membership require(AppUser user, UUID organizationId, Role required, String action) {
        Membership membership = memberships.findById(new Membership.Key(organizationId, user.getId())).orElse(null);
        if (membership == null) {
            audit.denied(user.getId(), organizationId, action, "organization", organizationId, "not a member");
            throw new ApiExceptions.NotFound("Organization not found");
        }
        if (!membership.getRole().atLeast(required)) {
            audit.denied(user.getId(), organizationId, action, "organization", organizationId,
                "role " + membership.getRole() + " below required " + required);
            throw new ApiExceptions.Forbidden("This action requires the " + required + " role or higher");
        }
        return membership;
    }
}
