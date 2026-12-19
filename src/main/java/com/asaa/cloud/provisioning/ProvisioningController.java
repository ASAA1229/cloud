package com.asaa.cloud.provisioning;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.asaa.cloud.identity.CurrentUserService;

/**
 * Provisioning API: the provider/catalogue discovery endpoints and project-scoped resources.
 * Creating a resource requires an {@code Idempotency-Key} header; a retry with the same key and body returns the
 * original resource with {@code Idempotent-Replayed: true}. Create and delete are asynchronous: they return
 * 202 Accepted and an operation to follow ({@code GET .../operations/{id}}), which can be cancelled while it runs.
 */
@RestController
@RequestMapping("/api/v1")
@Validated
public class ProvisioningController {

    static final String NAME = "^[a-z0-9][a-z0-9-]{1,38}[a-z0-9]$";
    static final String IDEMPOTENCY_KEY = "^[A-Za-z0-9._:-]{8,100}$";

    private final CurrentUserService currentUser;
    private final ProvisioningService provisioning;
    private final ResourceCatalog catalog;

    ProvisioningController(CurrentUserService currentUser, ProvisioningService provisioning, ResourceCatalog catalog) {
        this.currentUser = currentUser;
        this.provisioning = provisioning;
        this.catalog = catalog;
    }

    public record ProviderView(String id, String displayName, boolean simulated, List<String> supportedTypes) {
    }

    public record CreateResourceRequest(
        @NotBlank String type,
        @NotBlank @Pattern(regexp = NAME, message = "3-40 characters: lowercase letters, digits and hyphens; no leading or trailing hyphen") String name,
        Map<String, Object> spec) {
    }

    public record OperationView(UUID id, UUID resourceId, OperationKind kind, OperationState state, int attempts,
                                int maxAttempts, Instant nextAttemptAt, Instant deadlineAt, boolean cancelRequested,
                                String lastError, Instant createdAt, Instant startedAt, Instant finishedAt) {
        static OperationView of(ResourceOperation o) {
            return o == null ? null : new OperationView(o.getId(), o.getResourceId(), o.getKind(), o.getState(),
                o.getAttempts(), o.getMaxAttempts(), o.getNextAttemptAt(), o.getDeadlineAt(), o.isCancelRequested(),
                o.getLastError(), o.getCreatedAt(), o.getStartedAt(), o.getFinishedAt());
        }
    }

    public record ResourceView(UUID id, UUID organizationId, UUID projectId, String type, String name, String provider,
                               boolean simulated, ResourceState state, Map<String, Object> spec, String providerResourceId,
                               String failureReason, UUID createdBy, Instant createdAt, Instant updatedAt,
                               OperationView activeOperation, ApprovalService.ApprovalView pendingApproval) {
        static ResourceView of(CloudResource r, ResourceOperation active, ApprovalRequest approval) {
            return new ResourceView(r.getId(), r.getOrganizationId(), r.getProjectId(), r.getType(), r.getName(),
                r.getProviderId(), r.isSimulated(), r.getState(), ProvisioningService.specOf(r), r.getProviderResourceId(),
                r.getFailureReason(), r.getCreatedBy(), r.getCreatedAt(), r.getUpdatedAt(), OperationView.of(active),
                ApprovalService.ApprovalView.of(approval, r));
        }

        static ResourceView of(ProvisioningService.Tracked t) {
            return of(t.resource(), t.operation(), t.approval());
        }
    }

    @GetMapping("/providers")
    List<ProviderView> providers() {
        return catalog.providers().stream()
            .map(p -> new ProviderView(p.id(), p.displayName(), p.simulated(), p.supportedTypes().stream().sorted().toList()))
            .toList();
    }

    @GetMapping("/resource-types")
    List<ResourceTypeSpec> resourceTypes() {
        return catalog.availableTypes();
    }

    private String base(UUID organizationId, UUID projectId) {
        return "/api/v1/organizations/" + organizationId + "/projects/" + projectId + "/resources";
    }

    private static String operationPath(UUID organizationId, UUID operationId) {
        return "/api/v1/organizations/" + organizationId + "/operations/" + operationId;
    }

    @GetMapping("/organizations/{organizationId}/projects/{projectId}/resources")
    List<ResourceView> list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId, @PathVariable UUID projectId,
                            @RequestParam(defaultValue = "false") boolean includeDeleted) {
        return provisioning.list(currentUser.resolve(jwt), organizationId, projectId, includeDeleted).stream()
            .map(ResourceView::of).toList();
    }

    /**
     * 202 Accepted: the resource is recorded and its CREATE operation queued (Location: the operation), or, when the
     * policy requires an approval, the resource is AWAITING_APPROVAL (Location: the approval request).
     * A replay of an earlier request returns 200 with Idempotent-Replayed: true.
     */
    @PostMapping("/organizations/{organizationId}/projects/{projectId}/resources")
    ResponseEntity<ResourceView> create(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                        @PathVariable UUID projectId,
                                        @RequestHeader("Idempotency-Key")
                                        @Pattern(regexp = IDEMPOTENCY_KEY, message = "8-100 characters: letters, digits, '.', '_', ':' or '-'")
                                        String idempotencyKey,
                                        @Valid @RequestBody CreateResourceRequest request) {
        var created = provisioning.create(currentUser.resolve(jwt), organizationId, projectId, idempotencyKey,
            request.type(), request.name(), request.spec());
        ResourceView view = ResourceView.of(created.resource(), created.operation(), created.approval());
        if (created.replayed()) {
            return ResponseEntity.status(HttpStatus.OK).header("Idempotent-Replayed", "true").body(view);
        }
        URI follow = created.operation() != null
            ? URI.create(operationPath(organizationId, created.operation().getId()))
            : URI.create("/api/v1/organizations/" + organizationId + "/approvals/" + created.approval().getId());
        return ResponseEntity.accepted()
            .location(follow)
            .header("Content-Location", base(organizationId, projectId) + "/" + view.id())
            .body(view);
    }

    @GetMapping("/organizations/{organizationId}/projects/{projectId}/resources/{resourceId}")
    ResourceView get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId, @PathVariable UUID projectId,
                     @PathVariable UUID resourceId) {
        return ResourceView.of(provisioning.get(currentUser.resolve(jwt), organizationId, projectId, resourceId));
    }

    /** 202 with the queued DELETE operation, or 200 when the resource is already (or immediately) deleted. */
    @DeleteMapping("/organizations/{organizationId}/projects/{projectId}/resources/{resourceId}")
    ResponseEntity<ResourceView> delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                        @PathVariable UUID projectId, @PathVariable UUID resourceId) {
        var deleted = provisioning.delete(currentUser.resolve(jwt), organizationId, projectId, resourceId);
        if (deleted.operation() == null) {
            return ResponseEntity.ok(ResourceView.of(deleted));
        }
        return ResponseEntity.accepted()
            .location(URI.create(operationPath(organizationId, deleted.operation().getId())))
            .body(ResourceView.of(deleted));
    }

    @GetMapping("/organizations/{organizationId}/projects/{projectId}/resources/{resourceId}/operations")
    List<OperationView> history(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                @PathVariable UUID projectId, @PathVariable UUID resourceId) {
        return provisioning.history(currentUser.resolve(jwt), organizationId, projectId, resourceId).stream()
            .map(OperationView::of).toList();
    }

    @GetMapping("/organizations/{organizationId}/operations/{operationId}")
    OperationView operation(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId, @PathVariable UUID operationId) {
        return OperationView.of(provisioning.operation(currentUser.resolve(jwt), organizationId, operationId));
    }

    @PostMapping("/organizations/{organizationId}/operations/{operationId}/cancel")
    OperationView cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId, @PathVariable UUID operationId) {
        return OperationView.of(provisioning.cancel(currentUser.resolve(jwt), organizationId, operationId));
    }

    @GetMapping("/organizations/{organizationId}/quotas")
    List<QuotaService.Usage> quotas(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId) {
        return provisioning.quotas(currentUser.resolve(jwt), organizationId);
    }
}
