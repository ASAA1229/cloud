package com.asaa.cloud.tenancy;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.asaa.cloud.audit.AuditChainVerifier;
import com.asaa.cloud.audit.AuditEvent;
import com.asaa.cloud.audit.AuditEventRepository;
import com.asaa.cloud.audit.AuditService;
import com.asaa.cloud.identity.AppUser;
import com.asaa.cloud.identity.CurrentUserService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;

/** Versioned tenancy API. Every endpoint needs a bearer token; access is decided by {@link TenantAccess}. */
@Tag(name = "Tenancy")
@RestController
@RequestMapping("/api/v1")
@Validated
public class TenancyController {

    static final String SLUG = "^[a-z0-9][a-z0-9-]{1,38}[a-z0-9]$";

    private final CurrentUserService currentUser;
    private final TenancyService tenancy;
    private final TenantAccess access;
    private final AuditEventRepository auditEvents;
    private final AuditChainVerifier auditChain;
    private final AuditService audit;

    private final TransactionTemplate transaction;

    TenancyController(CurrentUserService currentUser, TenancyService tenancy, TenantAccess access,
                      AuditEventRepository auditEvents, AuditChainVerifier auditChain, AuditService audit,
                      TransactionTemplate transaction) {
        this.currentUser = currentUser;
        this.tenancy = tenancy;
        this.access = access;
        this.auditEvents = auditEvents;
        this.auditChain = auditChain;
        this.audit = audit;
        this.transaction = transaction;
    }

    public record Me(UUID id, String email, boolean emailVerified, String displayName, List<TenancyService.OrganizationView> organizations) {
    }

    public record CreateRequest(
        @NotBlank @Pattern(regexp = SLUG, message = "3-40 characters: lowercase letters, digits and hyphens; no leading or trailing hyphen") String slug,
        @NotBlank @Size(max = 100) String name) {
    }

    public record ProfileRequest(@NotBlank @Size(max = 8192) String idToken) {
    }

    public record RoleRequest(@NotNull Role role) {
    }

    public record ProjectView(UUID id, UUID organizationId, String slug, String name, Instant createdAt) {
        static ProjectView of(Project p) {
            return new ProjectView(p.getId(), p.getOrganizationId(), p.getSlug(), p.getName(), p.getCreatedAt());
        }
    }

    public record AuditView(long id, Instant occurredAt, UUID actorUserId, String action, String targetType,
                            String targetId, String outcome, String requestId, String detail) {
        static AuditView of(AuditEvent e) {
            return new AuditView(e.getId(), e.getOccurredAt(), e.getActorUserId(), e.getAction(), e.getTargetType(),
                e.getTargetId(), e.getOutcome(), e.getRequestId(), e.getDetail());
        }
    }

    @Operation(operationId = "getMe", summary = "The signed-in user and their organizations")
    @GetMapping("/me")
    Me me(@AuthenticationPrincipal Jwt jwt) {
        return me(currentUser.resolve(jwt));
    }

    @Operation(operationId = "updateMyProfile", summary = "Take the caller's name and verified email from their OIDC ID token")
    @PutMapping("/me/profile")
    Me updateProfile(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody ProfileRequest request) {
        return me(currentUser.updateProfile(jwt, request.idToken()));
    }

    private Me me(AppUser user) {
        return new Me(user.getId(), user.getEmail(), user.hasVerifiedEmail(), user.getDisplayName(), tenancy.myOrganizations(user));
    }

    @Operation(operationId = "createOrganization", summary = "Create an organization; the caller becomes its OWNER (people only, not service accounts)")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Created; Location points at the new item"),
        @ApiResponse(responseCode = "403", description = "Service accounts may not create organizations",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(ref = "#/components/schemas/Problem"))),
        @ApiResponse(responseCode = "422", description = "The caller already created as many organizations as one person may",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(ref = "#/components/schemas/Problem")))
    })
    @PostMapping("/organizations")
    ResponseEntity<TenancyService.OrganizationView> createOrganization(@AuthenticationPrincipal Jwt jwt,
                                                                       @Valid @RequestBody CreateRequest request) {
        var created = tenancy.createOrganization(currentUser.resolve(jwt), request.slug(), request.name());
        return ResponseEntity.created(URI.create("/api/v1/organizations/" + created.id())).body(created);
    }

    @Operation(operationId = "listOrganizations", summary = "Organizations the caller belongs to")
    @GetMapping("/organizations")
    List<TenancyService.OrganizationView> organizations(@AuthenticationPrincipal Jwt jwt) {
        return tenancy.myOrganizations(currentUser.resolve(jwt));
    }

    @Operation(operationId = "getOrganization", summary = "One organization (VIEWER+)")
    @GetMapping("/organizations/{organizationId}")
    TenancyService.OrganizationView organization(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId) {
        return tenancy.getOrganization(currentUser.resolve(jwt), organizationId);
    }

    @Operation(operationId = "renameOrganization", summary = "Change an organization's slug and name (a person with ADMIN+); its id stays the same")
    @PutMapping("/organizations/{organizationId}")
    TenancyService.OrganizationView renameOrganization(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                                       @Valid @RequestBody CreateRequest request) {
        return tenancy.renameOrganization(currentUser.resolve(jwt), organizationId, request.slug(), request.name());
    }

    @Operation(operationId = "listMembers", summary = "Members of an organization and their roles (VIEWER+)")
    @GetMapping("/organizations/{organizationId}/members")
    List<TenancyService.MemberView> members(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId) {
        return tenancy.members(currentUser.resolve(jwt), organizationId);
    }

    @Operation(operationId = "setMemberRole", summary = "Add a member or change a role (ADMIN+; only an OWNER grants or removes OWNER)")
    @PutMapping("/organizations/{organizationId}/members/{userId}")
    TenancyService.MemberView setRole(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                      @PathVariable UUID userId, @Valid @RequestBody RoleRequest request) {
        return tenancy.setRole(currentUser.resolve(jwt), organizationId, userId, request.role());
    }

    @Operation(operationId = "removeMember", summary = "Remove a member (ADMIN+; only an OWNER removes an OWNER, never the last one)")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "Removed; the person loses all access to the organization")
    })
    @DeleteMapping("/organizations/{organizationId}/members/{userId}")
    ResponseEntity<Void> removeMember(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                      @PathVariable UUID userId) {
        tenancy.removeMember(currentUser.resolve(jwt), organizationId, userId);
        return ResponseEntity.noContent().build();
    }

    @Operation(operationId = "listProjects", summary = "Projects of an organization (VIEWER+)")
    @GetMapping("/organizations/{organizationId}/projects")
    List<ProjectView> projects(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId) {
        return tenancy.projects(currentUser.resolve(jwt), organizationId).stream().map(ProjectView::of).toList();
    }

    @Operation(operationId = "createProject", summary = "Create a project (MEMBER+)")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Created; Location points at the new item")
    })
    @PostMapping("/organizations/{organizationId}/projects")
    ResponseEntity<ProjectView> createProject(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                              @Valid @RequestBody CreateRequest request) {
        Project project = tenancy.createProject(currentUser.resolve(jwt), organizationId, request.slug(), request.name());
        return ResponseEntity.created(URI.create("/api/v1/organizations/" + organizationId + "/projects/" + project.getId()))
            .body(ProjectView.of(project));
    }

    @Operation(operationId = "getProject", summary = "One project (VIEWER+)")
    @GetMapping("/organizations/{organizationId}/projects/{projectId}")
    ProjectView project(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId, @PathVariable UUID projectId) {
        return ProjectView.of(tenancy.project(currentUser.resolve(jwt), organizationId, projectId));
    }

    @Operation(operationId = "renameProject", summary = "Change a project's slug and name (MEMBER+); its id stays the same")
    @PutMapping("/organizations/{organizationId}/projects/{projectId}")
    ProjectView renameProject(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId, @PathVariable UUID projectId,
                              @Valid @RequestBody CreateRequest request) {
        return ProjectView.of(tenancy.renameProject(currentUser.resolve(jwt), organizationId, projectId, request.slug(), request.name()));
    }

    /** ADMIN or higher; newest first. */
    @Operation(operationId = "listAuditEvents", summary = "Audit trail of an organization, newest first (ADMIN+)")
    @GetMapping("/organizations/{organizationId}/audit-events")
    List<AuditView> auditEvents(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
        AppUser user = currentUser.resolve(jwt);
        return transaction.execute(status -> {
            access.require(user, organizationId, Role.ADMIN, "audit.list");
            return auditEvents.findByOrganizationIdOrderByIdDesc(organizationId, PageRequest.of(0, limit)).stream()
                .map(AuditView::of).toList();
        });
    }

    @Operation(operationId = "verifyAuditEvents", summary = "Check that no audit event was changed or removed (ADMIN+)",
        description = "Recomputes the organization's hash chain over all its events. A database owner could recompute a "
            + "whole chain unnoticed; to detect that, note headSequence and headHash outside the platform and compare later.")
    @GetMapping("/organizations/{organizationId}/audit-events/verification")
    AuditChainVerifier.Result verifyAuditEvents(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId) {
        AppUser user = currentUser.resolve(jwt);
        AuditChainVerifier.Result result = transaction.execute(status -> {
            access.require(user, organizationId, Role.ADMIN, "audit.verify");
            return auditChain.verify(organizationId);
        });
        audit.success(user.getId(), organizationId, "audit.verify", "organization", organizationId);
        return result;
    }
}
