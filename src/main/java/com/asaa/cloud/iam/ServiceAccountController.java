package com.asaa.cloud.iam;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.asaa.cloud.identity.CurrentUserService;
import com.asaa.cloud.tenancy.Role;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;

/** Service accounts and API keys of an organization (IAM-10). Listing needs ADMIN; changes need a person with ADMIN+. */
@Tag(name = "Service accounts")
@RestController
@RequestMapping("/api/v1/organizations/{organizationId}/service-accounts")
@Validated
public class ServiceAccountController {

    private final CurrentUserService currentUser;
    private final ServiceAccountService accounts;

    ServiceAccountController(CurrentUserService currentUser, ServiceAccountService accounts) {
        this.currentUser = currentUser;
        this.accounts = accounts;
    }

    public record CreateServiceAccountRequest(
        @NotBlank @Pattern(regexp = "^[a-z0-9][a-z0-9-]{1,38}[a-z0-9]$",
            message = "3-40 characters: lowercase letters, digits and hyphens; no leading or trailing hyphen") String name,
        @Size(max = 500) String description,
        @NotNull Role role) {
    }

    public record CreateApiKeyRequest(
        @NotBlank @Size(max = 100) String name,
        @Min(1) @Max(ServiceAccountService.MAX_KEY_DAYS) Integer expiresInDays) {
    }

    @Operation(operationId = "listServiceAccounts", summary = "Service accounts of an organization, active and disabled (ADMIN+)")
    @GetMapping
    List<ServiceAccountService.ServiceAccountView> list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId) {
        return accounts.list(currentUser.resolve(jwt), organizationId);
    }

    @Operation(operationId = "createServiceAccount",
        summary = "Create a service account with a VIEWER, MEMBER or ADMIN role (a person with ADMIN+)")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Created; Location points at the new item")
    })
    @PostMapping
    ResponseEntity<ServiceAccountService.ServiceAccountView> create(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID organizationId, @Valid @RequestBody CreateServiceAccountRequest request) {
        var created = accounts.create(currentUser.resolve(jwt), organizationId, request.name(), request.description(), request.role());
        return ResponseEntity.created(URI.create("/api/v1/organizations/" + organizationId + "/service-accounts/" + created.id()))
            .body(created);
    }

    @Operation(operationId = "getServiceAccount", summary = "One service account (ADMIN+)")
    @GetMapping("/{serviceAccountId}")
    ServiceAccountService.ServiceAccountView get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                                 @PathVariable UUID serviceAccountId) {
        return accounts.get(currentUser.resolve(jwt), organizationId, serviceAccountId);
    }

    @Operation(operationId = "disableServiceAccount",
        summary = "Disable a service account for good: revokes its keys and removes its membership (a person with ADMIN+)")
    @DeleteMapping("/{serviceAccountId}")
    ServiceAccountService.ServiceAccountView disable(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                                     @PathVariable UUID serviceAccountId) {
        return accounts.disable(currentUser.resolve(jwt), organizationId, serviceAccountId);
    }

    @Operation(operationId = "listApiKeys", summary = "API keys of a service account; secrets are never returned (ADMIN+)")
    @GetMapping("/{serviceAccountId}/keys")
    List<ServiceAccountService.ApiKeyView> keys(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                                @PathVariable UUID serviceAccountId) {
        return accounts.keys(currentUser.resolve(jwt), organizationId, serviceAccountId);
    }

    @Operation(operationId = "createApiKey",
        summary = "Create an API key (expires in 1-365 days, default 90; at most 2 active). The secret is in this response only (a person with ADMIN+)")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Created; the secret is shown once and cannot be retrieved again")
    })
    @PostMapping("/{serviceAccountId}/keys")
    ResponseEntity<ServiceAccountService.CreatedApiKey> createKey(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID organizationId, @PathVariable UUID serviceAccountId,
            @Valid @RequestBody CreateApiKeyRequest request) {
        int days = request.expiresInDays() == null ? 90 : request.expiresInDays();
        var created = accounts.createKey(currentUser.resolve(jwt), organizationId, serviceAccountId, request.name(), days);
        return ResponseEntity.created(URI.create("/api/v1/organizations/" + organizationId + "/service-accounts/"
                + serviceAccountId + "/keys/" + created.key().id()))
            .cacheControl(CacheControl.noStore())
            .body(created);
    }

    @Operation(operationId = "revokeApiKey", summary = "Revoke an API key; takes effect on the next request (a person with ADMIN+)")
    @DeleteMapping("/{serviceAccountId}/keys/{keyId}")
    ServiceAccountService.ApiKeyView revokeKey(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                               @PathVariable UUID serviceAccountId, @PathVariable UUID keyId) {
        return accounts.revokeKey(currentUser.resolve(jwt), organizationId, serviceAccountId, keyId);
    }
}
