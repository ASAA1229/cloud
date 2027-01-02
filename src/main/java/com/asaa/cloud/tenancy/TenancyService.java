package com.asaa.cloud.tenancy;

import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.asaa.cloud.audit.AuditService;
import com.asaa.cloud.identity.AppUser;
import com.asaa.cloud.identity.AppUserRepository;
import com.asaa.cloud.rowsecurity.PlatformPath;
import com.asaa.cloud.rowsecurity.RowSecurity;
import com.asaa.cloud.web.ApiExceptions;

@Service
public class TenancyService {

    private final OrganizationRepository organizations;
    private final MembershipRepository memberships;
    private final ProjectRepository projects;
    private final AppUserRepository users;
    private final TenantAccess access;
    private final AuditService audit;
    private final InvitationService invitations;
    private final TransactionTemplate transaction;
    private final RowSecurity rowSecurity;
    private final int maxOrganizationsPerPerson;

    TenancyService(OrganizationRepository organizations, MembershipRepository memberships, ProjectRepository projects,
                   AppUserRepository users, TenantAccess access, AuditService audit, InvitationService invitations,
                   TransactionTemplate transaction, RowSecurity rowSecurity,
                   @Value("${asaa.cloud.quotas.organizations-per-person:5}") int maxOrganizationsPerPerson) {
        if (maxOrganizationsPerPerson < 1) {
            throw new IllegalStateException("asaa.cloud.quotas.organizations-per-person must be at least 1");
        }
        this.organizations = organizations;
        this.memberships = memberships;
        this.projects = projects;
        this.users = users;
        this.access = access;
        this.audit = audit;
        this.invitations = invitations;
        this.transaction = transaction;
        this.rowSecurity = rowSecurity;
        this.maxOrganizationsPerPerson = maxOrganizationsPerPerson;
    }

    public record OrganizationView(UUID id, String slug, String name, Role role) {
    }

    public record MemberView(UUID userId, String email, String displayName, Role role) {
    }

    /**
     * Any signed-in person (not a service account) may create an organization and becomes its OWNER, up to a limit per
     * person. It counts the organizations they created, whoever owns them now, so handing one over does not free a
     * place; being invited to others never counts. A person already over the limit keeps everything they have.
     */
    public OrganizationView createOrganization(AppUser user, String slug, String name) {
        access.requireHuman(user, null, "organization.create");
        try {
            return transaction.execute(status -> createWithinLimit(user, slug, name));
        } catch (ApiExceptions.QuotaExceeded e) {
            audit.denied(user.getId(), null, "organization.create", "user", user.getId(), "organization limit");
            throw e;
        }
    }

    private OrganizationView createWithinLimit(AppUser user, String slug, String name) {
        organizations.lockCreator(user.getId());
        long created = rowSecurity.platform(PlatformPath.ORGANIZATION_LIMITS, () -> organizations.countByCreatedBy(user.getId()));
        if (created >= maxOrganizationsPerPerson) {
            throw new ApiExceptions.QuotaExceeded("Organization limit reached: one person may create "
                + maxOrganizationsPerPerson + " and you have created " + created
                + ". You keep full access to them, and can still join organizations you are invited to.");
        }
        String taken = "Organization slug '" + slug + "' is already taken";
        if (rowSecurity.platform(PlatformPath.ORGANIZATION_LIMITS, () -> organizations.existsBySlug(slug))) {
            throw new ApiExceptions.Conflict(taken);
        }
        Organization organization = new Organization(slug, name, user.getId());
        rowSecurity.enter(organization.getId()); // its creator is about to become its owner
        flushOrConflict(() -> organizations.saveAndFlush(organization), taken);
        memberships.saveAndFlush(new Membership(organization.getId(), user.getId(), Role.OWNER));
        audit.successAtCommit(user.getId(), organization.getId(), "organization.create", "organization", organization.getId());
        return new OrganizationView(organization.getId(), slug, name, Role.OWNER);
    }

    @Transactional(readOnly = true)
    public List<OrganizationView> myOrganizations(AppUser user) {
        rowSecurity.enterPerson(user.getId());
        return memberships.findByUserId(user.getId()).stream()
            .map(m -> organizations.findById(m.getOrganizationId())
                .map(o -> new OrganizationView(o.getId(), o.getSlug(), o.getName(), m.getRole())).orElse(null))
            .filter(v -> v != null)
            .toList();
    }

    @Transactional(readOnly = true)
    public OrganizationView getOrganization(AppUser user, UUID organizationId) {
        Membership membership = access.require(user, organizationId, Role.VIEWER, "organization.read");
        Organization o = organizations.findById(organizationId).orElseThrow(() -> new ApiExceptions.NotFound("Organization not found"));
        return new OrganizationView(o.getId(), o.getSlug(), o.getName(), membership.getRole());
    }

    /** ADMIN or higher, a person. The slug is only a readable name for people and the CLI; ids stay the same. */
    @Transactional
    public OrganizationView renameOrganization(AppUser user, UUID organizationId, String slug, String name) {
        Membership caller = access.require(user, organizationId, Role.ADMIN, "organization.rename");
        access.requireHuman(user, organizationId, "organization.rename");
        Organization o = organizations.findById(organizationId).orElseThrow(() -> new ApiExceptions.NotFound("Organization not found"));
        String taken = "Organization slug '" + slug + "' is already taken";
        if (rowSecurity.platform(PlatformPath.ORGANIZATION_LIMITS, () -> organizations.existsBySlugAndIdNot(slug, organizationId))) {
            throw new ApiExceptions.Conflict(taken);
        }
        o.rename(slug, name);
        flushOrConflict(() -> organizations.saveAndFlush(o), taken);
        audit.success(user.getId(), organizationId, "organization.rename", "organization", organizationId);
        return new OrganizationView(organizationId, slug, name, caller.getRole());
    }

    /** Someone else may take the slug between the check and the write; the unique constraint then decides. */
    private static void flushOrConflict(Runnable write, String message) {
        try {
            write.run();
        } catch (DataIntegrityViolationException e) {
            throw new ApiExceptions.Conflict(message);
        }
    }

    @Transactional(readOnly = true)
    public List<MemberView> members(AppUser user, UUID organizationId) {
        access.require(user, organizationId, Role.VIEWER, "membership.list");
        return memberships.findByOrganizationId(organizationId).stream()
            .map(m -> users.findById(m.getUserId())
                .map(u -> new MemberView(u.getId(), u.getEmail(), u.getDisplayName(), m.getRole())).orElse(null))
            .filter(v -> v != null)
            .toList();
    }

    /**
     * ADMIN or higher may add a member or change a role. Only an OWNER may grant or remove OWNER,
     * and the last OWNER can never be demoted. The target must have signed in at least once.
     */
    @Transactional
    public MemberView setRole(AppUser user, UUID organizationId, UUID targetUserId, Role newRole) {
        rowSecurity.enter(organizationId); // the lock comes before the access check, and a row not visible is not locked
        organizations.lock(organizationId);
        Membership caller = access.require(user, organizationId, Role.ADMIN, "membership.set_role");
        access.requireHuman(user, organizationId, "membership.set_role");
        AppUser target = users.findById(targetUserId)
            .orElseThrow(() -> new ApiExceptions.NotFound("User not found; they must sign in once before being added"));
        if (target.isServiceAccount()) {
            throw new ApiExceptions.Conflict("A service account's role is set through the service-account API");
        }
        Membership existing = memberships.findById(new Membership.Key(organizationId, targetUserId)).orElse(null);
        boolean touchesOwner = newRole == Role.OWNER || (existing != null && existing.getRole() == Role.OWNER);
        if (touchesOwner && caller.getRole() != Role.OWNER) {
            audit.denied(user.getId(), organizationId, "membership.set_role", "user", targetUserId, "only an OWNER may grant or remove OWNER");
            throw new ApiExceptions.Forbidden("Only an OWNER may grant or remove the OWNER role");
        }
        if (existing != null && existing.getRole() == Role.OWNER && newRole != Role.OWNER
                && memberships.countByOrganizationIdAndRole(organizationId, Role.OWNER) <= 1) {
            throw new ApiExceptions.Conflict("The last OWNER cannot be demoted");
        }
        if (existing == null) {
            memberships.save(new Membership(organizationId, targetUserId, newRole));
        } else {
            existing.setRole(newRole);
        }
        audit.success(user.getId(), organizationId, "membership.set_role", "user", targetUserId + " -> " + newRole);
        return new MemberView(target.getId(), target.getEmail(), target.getDisplayName(), newRole);
    }

    /** ADMIN or higher; only an OWNER may remove an OWNER, and the last OWNER can never be removed. */
    @Transactional
    public void removeMember(AppUser user, UUID organizationId, UUID targetUserId) {
        rowSecurity.enter(organizationId); // as in setRole
        organizations.lock(organizationId);
        Membership caller = access.require(user, organizationId, Role.ADMIN, "membership.remove");
        access.requireHuman(user, organizationId, "membership.remove");
        Membership target = memberships.findById(new Membership.Key(organizationId, targetUserId))
            .orElseThrow(() -> new ApiExceptions.NotFound("This user is not a member of the organization"));
        if (users.findById(targetUserId).map(AppUser::isServiceAccount).orElse(false)) {
            throw new ApiExceptions.Conflict("A service account is disabled through the service-account API");
        }
        if (target.getRole() == Role.OWNER) {
            if (caller.getRole() != Role.OWNER) {
                audit.denied(user.getId(), organizationId, "membership.remove", "user", targetUserId, "only an OWNER may remove an OWNER");
                throw new ApiExceptions.Forbidden("Only an OWNER may remove an OWNER");
            }
            if (memberships.countByOrganizationIdAndRole(organizationId, Role.OWNER) <= 1) {
                throw new ApiExceptions.Conflict("The last OWNER cannot be removed");
            }
        }
        memberships.delete(target);
        invitations.withdrawFor(organizationId, targetUserId);
        audit.success(user.getId(), organizationId, "membership.remove", "user", targetUserId);
    }

    @Transactional(readOnly = true)
    public List<Project> projects(AppUser user, UUID organizationId) {
        access.require(user, organizationId, Role.VIEWER, "project.list");
        return projects.findByOrganizationIdOrderByCreatedAt(organizationId);
    }

    @Transactional(readOnly = true)
    public Project project(AppUser user, UUID organizationId, UUID projectId) {
        access.require(user, organizationId, Role.VIEWER, "project.read");
        return projects.findByIdAndOrganizationId(projectId, organizationId)
            .orElseThrow(() -> new ApiExceptions.NotFound("Project not found"));
    }

    /** MEMBER or higher, like creating one. */
    @Transactional
    public Project renameProject(AppUser user, UUID organizationId, UUID projectId, String slug, String name) {
        access.require(user, organizationId, Role.MEMBER, "project.rename");
        Project project = projects.findByIdAndOrganizationId(projectId, organizationId)
            .orElseThrow(() -> new ApiExceptions.NotFound("Project not found"));
        String taken = "Project slug '" + slug + "' already exists in this organization";
        if (projects.existsByOrganizationIdAndSlugAndIdNot(organizationId, slug, projectId)) {
            throw new ApiExceptions.Conflict(taken);
        }
        project.rename(slug, name);
        flushOrConflict(() -> projects.saveAndFlush(project), taken);
        audit.success(user.getId(), organizationId, "project.rename", "project", projectId);
        return project;
    }

    /** MEMBER or higher may create projects. */
    @Transactional
    public Project createProject(AppUser user, UUID organizationId, String slug, String name) {
        access.require(user, organizationId, Role.MEMBER, "project.create");
        if (projects.existsByOrganizationIdAndSlug(organizationId, slug)) {
            throw new ApiExceptions.Conflict("Project slug '" + slug + "' already exists in this organization");
        }
        Project project = projects.save(new Project(organizationId, slug, name, user.getId()));
        audit.success(user.getId(), organizationId, "project.create", "project", project.getId());
        return project;
    }
}
