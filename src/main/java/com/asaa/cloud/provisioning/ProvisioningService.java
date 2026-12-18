package com.asaa.cloud.provisioning;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.asaa.cloud.audit.AuditService;
import com.asaa.cloud.identity.AppUser;
import com.asaa.cloud.tenancy.Project;
import com.asaa.cloud.tenancy.Role;
import com.asaa.cloud.tenancy.TenancyService;
import com.asaa.cloud.tenancy.TenantAccess;
import com.asaa.cloud.web.ApiExceptions;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Provisioning operations (RES-02, RES-04, RES-05). Each one is authorized by {@link TenantAccess}
 * (VIEWER reads, MEMBER creates and deletes), validated against the catalogue, and audited.
 * Provider calls run inside the request; asynchronous operations (RES-03) come with the first real adapter.
 */
@Service
public class ProvisioningService {

    private static final Logger log = LoggerFactory.getLogger(ProvisioningService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<ResourceState> GONE = List.of(ResourceState.DELETED);

    private final ResourceCatalog catalog;
    private final CloudResourceRepository resources;
    private final IdempotencyRecordRepository idempotency;
    private final TenantAccess access;
    private final TenancyService tenancy;
    private final AuditService audit;

    ProvisioningService(ResourceCatalog catalog, CloudResourceRepository resources, IdempotencyRecordRepository idempotency,
                        TenantAccess access, TenancyService tenancy, AuditService audit) {
        this.catalog = catalog;
        this.resources = resources;
        this.idempotency = idempotency;
        this.access = access;
        this.tenancy = tenancy;
        this.audit = audit;
    }

    /** Result of a create call: {@code replayed} is true when an earlier request with the same key is returned. */
    public record Created(CloudResource resource, boolean replayed) {
    }

    @Transactional(readOnly = true)
    public List<CloudResource> list(AppUser user, UUID organizationId, UUID projectId, boolean includeDeleted) {
        access.require(user, organizationId, Role.VIEWER, "resource.list");
        Project project = tenancy.project(user, organizationId, projectId);
        return includeDeleted
            ? resources.findByOrganizationIdAndProjectIdOrderByCreatedAt(organizationId, project.getId())
            : resources.findByOrganizationIdAndProjectIdAndStateNotOrderByCreatedAt(organizationId, project.getId(),
                ResourceState.DELETED);
    }

    @Transactional(readOnly = true)
    public CloudResource get(AppUser user, UUID organizationId, UUID projectId, UUID resourceId) {
        access.require(user, organizationId, Role.VIEWER, "resource.read");
        return find(organizationId, tenancy.project(user, organizationId, projectId).getId(), resourceId);
    }

    @Transactional
    public Created create(AppUser user, UUID organizationId, UUID projectId, String idempotencyKey,
                          String type, String name, Map<String, Object> requestedSpec) {
        access.require(user, organizationId, Role.MEMBER, "resource.create");
        Project project = tenancy.project(user, organizationId, projectId);
        ResourceTypeSpec typeSpec = catalog.type(type)
            .orElseThrow(() -> new ApiExceptions.BadRequest("Unknown resource type '" + type + "'"));
        ProviderAdapter provider = catalog.providerFor(type)
            .orElseThrow(() -> new ApiExceptions.BadRequest("No enabled provider supports '" + type + "'"));
        Map<String, Object> spec;
        try {
            spec = typeSpec.normalize(requestedSpec);
        } catch (ResourceTypeSpec.InvalidSpecException e) {
            throw new ApiExceptions.BadRequest(e.getMessage());
        }
        String specJson = JSON.writeValueAsString(spec);
        String hash = sha256(project.getId() + "\n" + type + "\n" + name + "\n" + specJson);

        IdempotencyRecord previous = idempotency.findById(new IdempotencyRecord.Key(organizationId, idempotencyKey)).orElse(null);
        if (previous != null) {
            if (!previous.getRequestHash().equals(hash)) {
                audit.denied(user.getId(), organizationId, "resource.create", "idempotency_key", idempotencyKey,
                    "key reused with a different request");
                throw new ApiExceptions.Conflict("This Idempotency-Key was already used for a different request");
            }
            return new Created(resources.findById(previous.getResourceId()).orElseThrow(), true);
        }
        if (resources.existsByOrganizationIdAndProjectIdAndNameAndStateNotIn(organizationId, project.getId(), name, GONE)) {
            throw new ApiExceptions.Conflict("A resource named '" + name + "' already exists in this project");
        }

        CloudResource resource;
        try {
            // Ids are assigned in the constructor, so Spring Data merges: keep working on the managed copy it returns.
            resource = resources.saveAndFlush(
                new CloudResource(organizationId, project.getId(), type, name, provider, specJson, user.getId()));
            idempotency.saveAndFlush(new IdempotencyRecord(organizationId, idempotencyKey, hash, resource.getId(), user.getId()));
        } catch (DataIntegrityViolationException e) {
            // A concurrent request with the same key or name won the race.
            throw new ApiExceptions.Conflict("A concurrent request with this Idempotency-Key or name is already being processed");
        }

        resource.moveTo(ResourceState.PROVISIONING);
        UUID resourceId = resource.getId();
        ProviderAdapter.Outcome outcome = call(provider, () -> provider.provision(new ProviderAdapter.Request(
            resourceId, organizationId, project.getId(), type, name, spec)));
        if (outcome.succeeded()) {
            resource.markActive(outcome.providerResourceId());
        } else {
            resource.markFailed(outcome.failureReason());
        }
        audit.success(user.getId(), organizationId, "resource.create", "resource", resource.getId());
        return new Created(resource, false);
    }

    /** Idempotent: deleting a resource that is already DELETED returns it unchanged. */
    @Transactional
    public CloudResource delete(AppUser user, UUID organizationId, UUID projectId, UUID resourceId) {
        access.require(user, organizationId, Role.MEMBER, "resource.delete");
        CloudResource resource = find(organizationId, tenancy.project(user, organizationId, projectId).getId(), resourceId);
        if (resource.getState() == ResourceState.DELETED) {
            return resource;
        }
        if (!resource.getState().canTransitionTo(ResourceState.DELETING)) {
            throw new ApiExceptions.Conflict("A resource in state " + resource.getState() + " cannot be deleted yet");
        }
        resource.moveTo(ResourceState.DELETING);
        ProviderAdapter provider = catalog.provider(resource.getProviderId()).orElse(null);
        ProviderAdapter.Outcome outcome;
        if (resource.getProviderResourceId() == null) {
            outcome = ProviderAdapter.Outcome.ok(null); // never created at the provider: nothing to remove
        } else if (provider == null) {
            outcome = ProviderAdapter.Outcome.failed("Provider '" + resource.getProviderId() + "' is not enabled");
        } else {
            outcome = call(provider, () -> provider.deprovision(resource.getProviderResourceId(), resource.getType()));
        }
        if (outcome.succeeded()) {
            resource.moveTo(ResourceState.DELETED);
        } else {
            resource.markFailed(outcome.failureReason());
        }
        audit.success(user.getId(), organizationId, "resource.delete", "resource", resource.getId());
        return resource;
    }

    public static Map<String, Object> specOf(CloudResource resource) {
        return JSON.readValue(resource.getSpec(), new TypeReference<Map<String, Object>>() { });
    }

    private CloudResource find(UUID organizationId, UUID projectId, UUID resourceId) {
        return resources.findByIdAndOrganizationIdAndProjectId(resourceId, organizationId, projectId)
            .orElseThrow(() -> new ApiExceptions.NotFound("Resource not found"));
    }

    /** An adapter that throws is treated as a failed operation; internals stay in the log, not in the API. */
    private static ProviderAdapter.Outcome call(ProviderAdapter provider, java.util.function.Supplier<ProviderAdapter.Outcome> op) {
        try {
            ProviderAdapter.Outcome outcome = op.get();
            return outcome == null ? ProviderAdapter.Outcome.failed("Provider returned no result") : outcome;
        } catch (RuntimeException e) {
            log.warn("Provider {} failed", provider.id(), e);
            return ProviderAdapter.Outcome.failed("Provider error");
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
