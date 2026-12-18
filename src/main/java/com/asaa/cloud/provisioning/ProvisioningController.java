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
 * original resource with {@code Idempotent-Replayed: true}.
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

    public record ResourceView(UUID id, UUID organizationId, UUID projectId, String type, String name, String provider,
                               boolean simulated, ResourceState state, Map<String, Object> spec, String providerResourceId,
                               String failureReason, UUID createdBy, Instant createdAt, Instant updatedAt) {
        static ResourceView of(CloudResource r) {
            return new ResourceView(r.getId(), r.getOrganizationId(), r.getProjectId(), r.getType(), r.getName(),
                r.getProviderId(), r.isSimulated(), r.getState(), ProvisioningService.specOf(r), r.getProviderResourceId(),
                r.getFailureReason(), r.getCreatedBy(), r.getCreatedAt(), r.getUpdatedAt());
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

    @GetMapping("/organizations/{organizationId}/projects/{projectId}/resources")
    List<ResourceView> list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId, @PathVariable UUID projectId,
                            @RequestParam(defaultValue = "false") boolean includeDeleted) {
        return provisioning.list(currentUser.resolve(jwt), organizationId, projectId, includeDeleted).stream()
            .map(ResourceView::of).toList();
    }

    @PostMapping("/organizations/{organizationId}/projects/{projectId}/resources")
    ResponseEntity<ResourceView> create(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                        @PathVariable UUID projectId,
                                        @RequestHeader("Idempotency-Key")
                                        @Pattern(regexp = IDEMPOTENCY_KEY, message = "8-100 characters: letters, digits, '.', '_', ':' or '-'")
                                        String idempotencyKey,
                                        @Valid @RequestBody CreateResourceRequest request) {
        var created = provisioning.create(currentUser.resolve(jwt), organizationId, projectId, idempotencyKey,
            request.type(), request.name(), request.spec());
        ResourceView view = ResourceView.of(created.resource());
        if (created.replayed()) {
            return ResponseEntity.status(HttpStatus.OK).header("Idempotent-Replayed", "true").body(view);
        }
        return ResponseEntity.created(URI.create(base(organizationId, projectId) + "/" + view.id())).body(view);
    }

    @GetMapping("/organizations/{organizationId}/projects/{projectId}/resources/{resourceId}")
    ResourceView get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId, @PathVariable UUID projectId,
                     @PathVariable UUID resourceId) {
        return ResourceView.of(provisioning.get(currentUser.resolve(jwt), organizationId, projectId, resourceId));
    }

    @DeleteMapping("/organizations/{organizationId}/projects/{projectId}/resources/{resourceId}")
    ResourceView delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId, @PathVariable UUID projectId,
                        @PathVariable UUID resourceId) {
        return ResourceView.of(provisioning.delete(currentUser.resolve(jwt), organizationId, projectId, resourceId));
    }
}
