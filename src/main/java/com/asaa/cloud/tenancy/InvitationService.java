package com.asaa.cloud.tenancy;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.asaa.cloud.audit.AuditService;
import com.asaa.cloud.identity.AppUser;
import com.asaa.cloud.rowsecurity.RowSecurity;
import com.asaa.cloud.web.ApiExceptions;

/**
 * Invitations by email (IAM-11). No email is sent: the invited person sees the invitation after signing in with that
 * address, verified by the identity provider. Nothing the inviter gets back depends on whether an account exists.
 * Every change of members or invitations of one organization is serialized by {@link OrganizationRepository#lock}.
 */
@Service
public class InvitationService {

    static final Duration LIFETIME = Duration.ofDays(7);
    static final int MAX_PENDING = 50;

    public enum State { PENDING, ACCEPTED, DECLINED, WITHDRAWN, EXPIRED }

    public record InvitationView(UUID id, String email, Role role, State state, Instant createdAt, Instant expiresAt) {
    }

    /** What the invited person sees; {@code invitedBy} is the inviter's verified email, if they have one. */
    public record MyInvitationView(UUID id, String organizationName, String organizationSlug, Role role,
                                   String invitedBy, Instant expiresAt) {
    }

    private record Accepted(Role role, UUID invitedBy) {
    }

    private static final String SELECT = "SELECT id, email, role, state, created_at, expires_at FROM organization_invitation ";

    private final JdbcClient jdbc;
    private final OrganizationRepository organizations;
    private final MembershipRepository memberships;
    private final TenantAccess access;
    private final AuditService audit;
    private final RowSecurity rowSecurity;

    InvitationService(JdbcClient jdbc, OrganizationRepository organizations, MembershipRepository memberships,
                      TenantAccess access, AuditService audit, RowSecurity rowSecurity) {
        this.jdbc = jdbc;
        this.organizations = organizations;
        this.memberships = memberships;
        this.access = access;
        this.audit = audit;
        this.rowSecurity = rowSecurity;
    }

    private static InvitationView view(ResultSet rs, Instant now) throws SQLException {
        State state = State.valueOf(rs.getString("state"));
        Instant expiresAt = rs.getTimestamp("expires_at").toInstant();
        return new InvitationView(rs.getObject("id", UUID.class), rs.getString("email"), Role.valueOf(rs.getString("role")),
            state == State.PENDING && !expiresAt.isAfter(now) ? State.EXPIRED : state,
            rs.getTimestamp("created_at").toInstant(), expiresAt);
    }

    /** ADMIN or higher, a person; only an OWNER may invite an OWNER. */
    @Transactional
    public InvitationView invite(AppUser user, UUID organizationId, String address, Role role) {
        rowSecurity.enter(organizationId); // the lock comes before the access check, and a row not visible is not locked
        organizations.lock(organizationId);
        Membership caller = access.require(user, organizationId, Role.ADMIN, "invitation.create");
        access.requireHuman(user, organizationId, "invitation.create");
        if (!mayGrant(caller, role)) {
            audit.denied(user.getId(), organizationId, "invitation.create", "organization", organizationId, "only an OWNER may invite an OWNER");
            throw new ApiExceptions.Forbidden("Only an OWNER may invite an OWNER");
        }
        String email = address.toLowerCase(Locale.ROOT);
        Instant now = Instant.now();
        jdbc.sql("""
                UPDATE organization_invitation SET state = 'EXPIRED', decided_at = expires_at
                 WHERE organization_id = :org AND state = 'PENDING' AND expires_at <= :now
                """).param("org", organizationId).param("now", Timestamp.from(now)).update();
        List<String> pending = jdbc.sql("SELECT email FROM organization_invitation WHERE organization_id = :org AND state = 'PENDING'")
            .param("org", organizationId).query(String.class).list();
        if (pending.contains(email)) {
            throw new ApiExceptions.Conflict("An invitation for this email is already waiting; withdraw it to change the role");
        }
        if (pending.size() >= MAX_PENDING) {
            throw new ApiExceptions.Conflict("At most " + MAX_PENDING + " invitations can wait at the same time");
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO organization_invitation (id, organization_id, email, role, state, invited_by, created_at, expires_at)
                VALUES (:id, :org, :email, :role, 'PENDING', :by, :now, :expires)
                """)
            .param("id", id).param("org", organizationId).param("email", email).param("role", role.name())
            .param("by", user.getId()).param("now", Timestamp.from(now)).param("expires", Timestamp.from(now.plus(LIFETIME))).update();
        audit.success(user.getId(), organizationId, "invitation.create", "invitation", id + " as " + role);
        return jdbc.sql(SELECT + "WHERE id = :id").param("id", id).query((rs, n) -> view(rs, now)).single();
    }

    /** Newest first, at most 100. */
    @Transactional(readOnly = true)
    public List<InvitationView> list(AppUser user, UUID organizationId) {
        access.require(user, organizationId, Role.ADMIN, "invitation.list");
        Instant now = Instant.now();
        return jdbc.sql(SELECT + "WHERE organization_id = :org ORDER BY created_at DESC LIMIT 100")
            .param("org", organizationId).query((rs, n) -> view(rs, now)).list();
    }

    @Transactional
    public void withdraw(AppUser user, UUID organizationId, UUID invitationId) {
        access.require(user, organizationId, Role.ADMIN, "invitation.withdraw");
        access.requireHuman(user, organizationId, "invitation.withdraw");
        int changed = jdbc.sql("""
                UPDATE organization_invitation SET state = 'WITHDRAWN', decided_at = :now
                 WHERE id = :id AND organization_id = :org AND state = 'PENDING' AND expires_at > :now
                """)
            .param("now", Timestamp.from(Instant.now())).param("id", invitationId).param("org", organizationId).update();
        if (changed == 0) {
            throw new ApiExceptions.NotFound("No waiting invitation with this id");
        }
        audit.success(user.getId(), organizationId, "invitation.withdraw", "invitation", invitationId);
    }

    /** Waiting invitations for the caller's verified email; empty when the provider has not verified one. */
    @Transactional(readOnly = true)
    public List<MyInvitationView> mine(AppUser user) {
        if (user.getVerifiedEmail() == null) {
            return List.of();
        }
        rowSecurity.enterPerson(user.getId());
        return jdbc.sql("""
                SELECT i.id, o.name, o.slug, i.role, u.verified_email AS inviter, i.expires_at
                  FROM organization_invitation i
                  JOIN organization o ON o.id = i.organization_id
                  JOIN app_user u ON u.id = i.invited_by
                 WHERE i.email = :email AND i.state = 'PENDING' AND i.expires_at > :now
                 ORDER BY i.created_at DESC LIMIT 100
                """)
            .param("email", user.getVerifiedEmail()).param("now", Timestamp.from(Instant.now()))
            .query((rs, n) -> new MyInvitationView(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("slug"),
                Role.valueOf(rs.getString("role")), rs.getString("inviter"), rs.getTimestamp("expires_at").toInstant()))
            .list();
    }

    @Transactional
    public TenancyService.OrganizationView accept(AppUser user, UUID invitationId) {
        UUID organizationId = organizationOf(user, invitationId);
        organizations.lock(organizationId);
        Accepted invitation = jdbc.sql("""
                UPDATE organization_invitation SET state = 'ACCEPTED', decided_at = :now
                 WHERE id = :id AND email = :email AND state = 'PENDING' AND expires_at > :now
                RETURNING role, invited_by
                """)
            .param("now", Timestamp.from(Instant.now())).param("id", invitationId).param("email", user.getVerifiedEmail())
            .query((rs, n) -> new Accepted(Role.valueOf(rs.getString("role")), rs.getObject("invited_by", UUID.class)))
            .optional().orElseThrow(InvitationService::notFound);
        if (memberships.existsById(new Membership.Key(organizationId, user.getId()))) {
            throw new ApiExceptions.Conflict("You are already a member of this organization");
        }
        // The inviter may have lost the right to grant this role since: then the invitation is worth nothing.
        Membership inviter = memberships.findById(new Membership.Key(organizationId, invitation.invitedBy())).orElse(null);
        if (inviter == null || !inviter.getRole().atLeast(Role.ADMIN) || !mayGrant(inviter, invitation.role())) {
            audit.denied(user.getId(), organizationId, "invitation.accept", "invitation", invitationId, "the inviter may no longer grant this role");
            throw new ApiExceptions.Conflict("This invitation is no longer valid; ask the organization for a new one");
        }
        memberships.save(new Membership(organizationId, user.getId(), invitation.role()));
        audit.success(user.getId(), organizationId, "invitation.accept", "invitation", invitationId + " as " + invitation.role());
        return organizations.findById(organizationId)
            .map(o -> new TenancyService.OrganizationView(o.getId(), o.getSlug(), o.getName(), invitation.role()))
            .orElseThrow(InvitationService::notFound);
    }

    @Transactional
    public void decline(AppUser user, UUID invitationId) {
        UUID organizationId = organizationOf(user, invitationId);
        int changed = jdbc.sql("""
                UPDATE organization_invitation SET state = 'DECLINED', decided_at = :now
                 WHERE id = :id AND email = :email AND state = 'PENDING' AND expires_at > :now
                """)
            .param("now", Timestamp.from(Instant.now())).param("id", invitationId).param("email", user.getVerifiedEmail()).update();
        if (changed == 0) {
            throw notFound();
        }
        audit.success(user.getId(), organizationId, "invitation.decline", "invitation", invitationId);
    }

    /** Called when a member is removed, so an older invitation cannot bring them straight back. */
    void withdrawFor(UUID organizationId, UUID userId) {
        jdbc.sql("""
                UPDATE organization_invitation SET state = 'WITHDRAWN', decided_at = :now
                 WHERE organization_id = :org AND state = 'PENDING'
                   AND email = (SELECT verified_email FROM app_user WHERE id = :user)
                """)
            .param("now", Timestamp.from(Instant.now())).param("org", organizationId).param("user", userId).update();
    }

    private static boolean mayGrant(Membership inviter, Role role) {
        return role != Role.OWNER || inviter.getRole() == Role.OWNER;
    }

    /**
     * 404 unless the invitation is addressed to the caller's verified email, so ids cannot be probed. The invitation is
     * what lets somebody who is not a member yet into the organization's rows, for the rest of this transaction.
     */
    private UUID organizationOf(AppUser user, UUID invitationId) {
        if (user.isServiceAccount() || user.getVerifiedEmail() == null) {
            throw notFound();
        }
        rowSecurity.enterPerson(user.getId());
        UUID organizationId = jdbc.sql("SELECT organization_id FROM organization_invitation WHERE id = :id AND email = :email")
            .param("id", invitationId).param("email", user.getVerifiedEmail()).query(UUID.class)
            .optional().orElseThrow(InvitationService::notFound);
        rowSecurity.enter(organizationId);
        return organizationId;
    }

    private static ApiExceptions.NotFound notFound() {
        return new ApiExceptions.NotFound("Invitation not found, expired or already answered");
    }
}
