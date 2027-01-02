package com.asaa.cloud.provisioning;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.asaa.cloud.audit.AuditService;
import com.asaa.cloud.metering.UsageLedger;
import com.asaa.cloud.observability.PlatformMetrics;
import com.asaa.cloud.identity.AppUser;
import com.asaa.cloud.rowsecurity.PlatformPath;
import com.asaa.cloud.rowsecurity.RowSecurity;
import com.asaa.cloud.tenancy.Project;
import com.asaa.cloud.tenancy.Role;
import com.asaa.cloud.tenancy.TenancyService;
import com.asaa.cloud.tenancy.TenantAccess;
import com.asaa.cloud.web.ApiExceptions;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Provisioning operations (RES-02 to RES-06). Each request is authorized by {@link TenantAccess} (VIEWER reads,
 * MEMBER changes), validated against the catalogue, the organization's policy and its quotas, and audited.
 * A create the policy flags waits for an approval ({@link ApprovalService}) before its operation is queued. Create and delete only record the
 * resource and queue an operation; {@link OperationWorker} calls the provider in the background.
 */
@Service
public class ProvisioningService {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<ResourceState> GONE = List.of(ResourceState.DELETED);
    static final List<OperationState> ACTIVE = List.of(OperationState.PENDING, OperationState.RUNNING);

    private final ResourceCatalog catalog;
    private final CloudResourceRepository resources;
    private final IdempotencyRecordRepository idempotency;
    private final ResourceOperationRepository operations;
    private final QuotaService quotas;
    private final PolicyService policies;
    private final ApprovalService approvals;
    private final OperationSettings settings;
    private final TenantAccess access;
    private final TenancyService tenancy;
    private final AuditService audit;
    private final PlatformMetrics metrics;
    private final UsageLedger usage;
    private final RowSecurity rowSecurity;

    ProvisioningService(ResourceCatalog catalog, CloudResourceRepository resources, IdempotencyRecordRepository idempotency,
                        ResourceOperationRepository operations, QuotaService quotas, PolicyService policies,
                        ApprovalService approvals, OperationSettings settings,
                        TenantAccess access, TenancyService tenancy, AuditService audit, PlatformMetrics metrics,
                        UsageLedger usage, RowSecurity rowSecurity) {
        this.catalog = catalog;
        this.resources = resources;
        this.idempotency = idempotency;
        this.operations = operations;
        this.quotas = quotas;
        this.policies = policies;
        this.approvals = approvals;
        this.settings = settings;
        this.access = access;
        this.tenancy = tenancy;
        this.audit = audit;
        this.metrics = metrics;
        this.usage = usage;
        this.rowSecurity = rowSecurity;
    }

    /** A resource with its active operation and pending approval request, if any. */
    public record Tracked(CloudResource resource, ResourceOperation operation, ApprovalRequest approval) {
    }

    /**
     * Result of a create call: either an operation was queued or, when the policy requires it, an approval request
     * was opened. {@code replayed} is true when an earlier request with the same key is returned.
     */
    public record Created(CloudResource resource, ResourceOperation operation, ApprovalRequest approval, boolean replayed) {
    }

    /** Returns the organization id once the caller is known to be a member (404 otherwise). */
    @Transactional(readOnly = true)
    public UUID readable(AppUser user, UUID organizationId) {
        return access.require(user, organizationId, Role.VIEWER, "resource.list").getOrganizationId();
    }

    @Transactional(readOnly = true)
    public List<Tracked> list(AppUser user, UUID organizationId, UUID projectId, boolean includeDeleted) {
        access.require(user, organizationId, Role.VIEWER, "resource.list");
        Project project = tenancy.project(user, organizationId, projectId);
        List<CloudResource> found = includeDeleted
            ? resources.findByOrganizationIdAndProjectIdOrderByCreatedAt(organizationId, project.getId())
            : resources.findByOrganizationIdAndProjectIdAndStateNotOrderByCreatedAt(organizationId, project.getId(),
                ResourceState.DELETED);
        Map<UUID, ResourceOperation> active = operations
            .findByOrganizationIdAndProjectIdAndStateIn(organizationId, project.getId(), ACTIVE).stream()
            .collect(Collectors.toMap(ResourceOperation::getResourceId, Function.identity(), (a, b) -> a));
        Map<UUID, ApprovalRequest> pending = approvals.pendingByResource(organizationId, project.getId());
        return found.stream().map(r -> new Tracked(r, active.get(r.getId()), pending.get(r.getId()))).toList();
    }

    @Transactional(readOnly = true)
    public Tracked get(AppUser user, UUID organizationId, UUID projectId, UUID resourceId) {
        access.require(user, organizationId, Role.VIEWER, "resource.read");
        CloudResource resource = find(organizationId, tenancy.project(user, organizationId, projectId).getId(), resourceId);
        return new Tracked(resource, activeOperation(resource.getId()), approvals.pendingFor(resource.getId()));
    }

    @Transactional(readOnly = true)
    public List<ResourceOperation> history(AppUser user, UUID organizationId, UUID projectId, UUID resourceId) {
        access.require(user, organizationId, Role.VIEWER, "operation.list");
        CloudResource resource = find(organizationId, tenancy.project(user, organizationId, projectId).getId(), resourceId);
        return operations.findByOrganizationIdAndResourceIdOrderByCreatedAt(organizationId, resource.getId());
    }

    @Transactional(readOnly = true)
    public ResourceOperation operation(AppUser user, UUID organizationId, UUID operationId) {
        access.require(user, organizationId, Role.VIEWER, "operation.read");
        return operations.findByIdAndOrganizationId(operationId, organizationId)
            .orElseThrow(() -> new ApiExceptions.NotFound("Operation not found"));
    }

    @Transactional(readOnly = true)
    public List<QuotaService.Usage> quotas(AppUser user, UUID organizationId) {
        access.require(user, organizationId, Role.VIEWER, "quota.read");
        return quotas.usage(organizationId);
    }

    @Transactional
    public Created create(AppUser user, UUID organizationId, UUID projectId, String idempotencyKey,
                          String type, String name, Map<String, Object> requestedSpec) {
        access.require(user, organizationId, Role.MEMBER, "resource.create");
        Project project = tenancy.project(user, organizationId, projectId);
        ResourceTypeSpec typeSpec = catalog.type(type)
            .orElseThrow(() -> new ApiExceptions.BadRequest("Unknown resource type '" + type + "'"));
        IdempotencyRecord previous = idempotency.findById(new IdempotencyRecord.Key(organizationId, idempotencyKey)).orElse(null);
        CloudResource original = previous == null ? null : resources.findById(previous.getResourceId()).orElseThrow();
        // A replay is read with the settings of the provider that got the original, even if another one leads now.
        ProviderAdapter provider = (original == null ? java.util.Optional.<ProviderAdapter>empty() : catalog.provider(original.getProviderId()))
            .or(() -> catalog.providerFor(type, organizationId))
            .orElseThrow(() -> new ApiExceptions.BadRequest("No enabled provider supports '" + type + "'"));
        String refusal = provider.refusal(type, requestedSpec == null ? Map.of() : requestedSpec);
        if (refusal != null) {
            throw new ApiExceptions.BadRequest(refusal);
        }
        Map<String, Object> spec;
        try {
            spec = provider.offer(typeSpec).normalize(requestedSpec);
            NetworkRules.validate(type, spec);
            if (NetworkRules.ATTACHED.contains(type)) {
                CloudResource network = activeParent(organizationId, project.getId(), ResourceCatalog.NETWORK_VPC,
                    (String) spec.get("network"), provider);
                NetworkRules.validateAgainstNetwork(type, spec, specOf(network));
            }
            if (ResourceCatalog.COMPUTE_VM.equals(type) && spec.get("subnet") != null) {
                activeParent(organizationId, project.getId(), ResourceCatalog.NETWORK_SUBNET, (String) spec.get("subnet"), provider);
            }
        } catch (ResourceTypeSpec.InvalidSpecException e) {
            throw new ApiExceptions.BadRequest(e.getMessage());
        }
        String specJson = JSON.writeValueAsString(spec);
        String hash = sha256(project.getId() + "\n" + type + "\n" + name + "\n" + specJson);

        if (previous != null) {
            if (!previous.getRequestHash().equals(hash)) {
                audit.denied(user.getId(), organizationId, "resource.create", "idempotency_key", idempotencyKey,
                    "key reused with a different request");
                throw new ApiExceptions.Conflict("This Idempotency-Key was already used for a different request");
            }
            return new Created(original, activeOperation(original.getId()), approvals.pendingFor(original.getId()), true);
        }

        ProvisioningPolicy policy = policies.policyOf(organizationId);
        List<String> violations = policy.violations(type, spec);
        if (!violations.isEmpty()) {
            String detail = "The organization's provisioning policy does not allow this: " + String.join("; ", violations);
            audit.denied(user.getId(), organizationId, "resource.create", "project", project.getId(), detail);
            throw new ApiExceptions.PolicyDenied(detail);
        }
        List<String> approvalReasons = policy.approvalReasons(type, spec);

        try {
            quotas.checkAndReserve(organizationId, type, spec);
        } catch (ApiExceptions.QuotaExceeded e) {
            audit.denied(user.getId(), organizationId, "resource.create", "project", project.getId(), e.getMessage());
            throw e;
        }
        String limit = provider.limitReached(type, spec, () -> {
            resources.lockProviderLimits(provider.id());
            return rowSecurity.platform(PlatformPath.PROVIDER_LIMITS, () ->
                resources.findByProviderIdAndTypeAndStateNot(provider.id(), type, ResourceState.DELETED).stream()
                    .map(ProvisioningService::specOf).toList());
        });
        if (limit != null) {
            audit.denied(user.getId(), organizationId, "resource.create", "project", project.getId(), limit);
            throw new ApiExceptions.QuotaExceeded(limit);
        }
        if (resources.existsByOrganizationIdAndProjectIdAndNameAndStateNotIn(organizationId, project.getId(), name, GONE)) {
            throw new ApiExceptions.Conflict("A resource named '" + name + "' already exists in this project");
        }

        boolean needsApproval = !approvalReasons.isEmpty();
        CloudResource resource;
        try {
            // Ids are assigned in the constructor, so Spring Data merges: keep working on the managed copy it returns.
            resource = resources.saveAndFlush(
                new CloudResource(organizationId, project.getId(), type, name, provider, specJson, user.getId(), needsApproval));
            idempotency.saveAndFlush(new IdempotencyRecord(organizationId, idempotencyKey, hash, resource.getId(), user.getId()));
        } catch (DataIntegrityViolationException e) {
            // A concurrent request with the same key or name won the race.
            throw new ApiExceptions.Conflict("A concurrent request with this Idempotency-Key or name is already being processed");
        }
        audit.success(user.getId(), organizationId, "resource.create", "resource", resource.getId());
        if (needsApproval) {
            return new Created(resource, null, approvals.open(resource, user.getId(), approvalReasons, policy), false);
        }
        ResourceOperation operation = operations.saveAndFlush(
            new ResourceOperation(resource, OperationKind.CREATE, settings.maxAttempts, settings.deadline, user.getId()));
        return new Created(resource, operation, null, false);
    }

    /**
     * Queues deletion. Idempotent: a resource that is already DELETED is returned unchanged. A resource that never
     * reached the provider is deleted at once, without an operation; a failed create at a provider that may have left
     * something behind is cleaned up there first. A create that waits for free capacity is cancelled by deleting it.
     */
    @Transactional
    public Tracked delete(AppUser user, UUID organizationId, UUID projectId, UUID resourceId) {
        access.require(user, organizationId, Role.MEMBER, "resource.delete");
        UUID project = tenancy.project(user, organizationId, projectId).getId();
        // Locked before the resource is read, so its state includes what a worker was just recording.
        ResourceOperation waiting = operations.lockWaitingForCapacity(resourceId, organizationId, ACTIVE).orElse(null);
        CloudResource resource = find(organizationId, project, resourceId);
        // A try that is running right now may still create the machine: the removal starts when it can no longer do so.
        Instant tryEnds = waiting == null ? null : waiting.getLeaseUntil();
        if (waiting != null) {
            finishCancelled(waiting, resource, "Cancelled because the resource was deleted");
            operations.flush();
        }
        if (resource.getState() == ResourceState.DELETED) {
            return new Tracked(resource, null, null);
        }
        if (resource.getState() == ResourceState.AWAITING_APPROVAL) {
            approvals.withdrawForDelete(resource, user.getId());
        }
        ResourceOperation running = activeOperation(resource.getId());
        if (running != null) {
            throw new ApiExceptions.Conflict("Operation " + running.getId() + " (" + running.getKind()
                + ") is still in progress on this resource; cancel it or wait for it to finish");
        }
        if (!resource.getState().canTransitionTo(ResourceState.DELETING)) {
            throw new ApiExceptions.Conflict("A resource in state " + resource.getState() + " cannot be deleted yet");
        }
        String blocker = deletionBlocker(resource);
        if (blocker != null) {
            audit.denied(user.getId(), organizationId, "resource.delete", "resource", resource.getId(), blocker);
            throw new ApiExceptions.Conflict(blocker);
        }
        resource.moveTo(ResourceState.DELETING);
        ResourceOperation operation = null;
        boolean atProvider = resource.getProviderResourceId() != null
            || (operations.existsByResourceIdAndStartedAtIsNotNull(resource.getId())
                && catalog.provider(resource.getProviderId()).map(ProviderAdapter::mayLeaveRemains).orElse(!resource.isSimulated()));
        if (!atProvider) {
            resource.moveTo(ResourceState.DELETED);
            usage.stop(resource.getId(), resource.getUpdatedAt());
        } else {
            if (catalog.provider(resource.getProviderId()).isEmpty()) {
                throw new ApiExceptions.Conflict("Provider '" + resource.getProviderId() + "' is not enabled, so this resource cannot be removed now");
            }
            operation = new ResourceOperation(resource, OperationKind.DELETE, settings.maxAttempts, settings.deadline, user.getId());
            if (tryEnds != null) {
                operation.notBefore(tryEnds);
            }
            operation = operations.saveAndFlush(operation);
        }
        // Audit events are final and commit on their own, so they follow the last check that can still refuse the request.
        if (waiting != null) {
            audit.success(user.getId(), organizationId, "operation.cancel", "operation", waiting.getId());
        }
        audit.success(user.getId(), organizationId, "resource.delete", "resource", resource.getId());
        return new Tracked(resource, operation, null);
    }

    /**
     * Cancels a CREATE operation. Still queued (or waiting for a retry): cancelled now, and the resource becomes
     * FAILED. Running: marked, and the worker cancels it unless the provider call succeeds first.
     * DELETE operations cannot be cancelled, because the resource may already be partly removed.
     */
    @Transactional
    public ResourceOperation cancel(AppUser user, UUID organizationId, UUID operationId) {
        access.require(user, organizationId, Role.MEMBER, "operation.cancel");
        ResourceOperation op = operations.lockByIdAndOrganizationId(operationId, organizationId)
            .orElseThrow(() -> new ApiExceptions.NotFound("Operation not found"));
        if (op.getState().isFinished()) {
            throw new ApiExceptions.Conflict("The operation already finished (" + op.getState() + ")");
        }
        if (op.getKind() != OperationKind.CREATE) {
            throw new ApiExceptions.Conflict(op.getKind() + " operations cannot be cancelled; only CREATE can");
        }
        if (op.getState() == OperationState.PENDING) {
            finishCancelled(op, resources.findById(op.getResourceId()).orElseThrow(), "Cancelled by request");
        } else {
            op.requestCancel();
        }
        audit.success(user.getId(), organizationId, "operation.cancel", "operation", op.getId());
        return op;
    }

    private void finishCancelled(ResourceOperation op, CloudResource resource, String reason) {
        op.finish(OperationState.CANCELLED, reason + " before the provider finished");
        metrics.operationFinished(op.getKind().name(), "CANCELLED", op.getCreatedAt(), op.getFinishedAt());
        resource.markFailed(reason);
    }

    /**
     * Queues a power action (START, STOP or RESTART) on an ACTIVE compute resource (MEMBER+). START needs a STOPPED
     * resource, STOP and RESTART a RUNNING one; only one operation may run on a resource at a time.
     */
    @Transactional
    public Tracked power(AppUser user, UUID organizationId, UUID projectId, UUID resourceId, OperationKind action) {
        String auditAction = "resource." + action.name().toLowerCase(java.util.Locale.ROOT);
        access.require(user, organizationId, Role.MEMBER, "resource.power");
        CloudResource resource = find(organizationId, tenancy.project(user, organizationId, projectId).getId(), resourceId);
        if (!action.isPowerAction()) {
            throw new ApiExceptions.BadRequest("Unknown action " + action);
        }
        if (!ResourceCatalog.COMPUTE_VM.equals(resource.getType())) {
            throw new ApiExceptions.Conflict("Only compute resources can be started, stopped or restarted");
        }
        if (resource.getState() != ResourceState.ACTIVE) {
            throw new ApiExceptions.Conflict("The resource is " + resource.getState() + "; it must be ACTIVE");
        }
        ResourceOperation running = activeOperation(resource.getId());
        if (running != null) {
            throw new ApiExceptions.Conflict("Operation " + running.getId() + " (" + running.getKind()
                + ") is still in progress on this resource; wait for it to finish");
        }
        PowerState current = resource.getPowerState() == null ? PowerState.RUNNING : resource.getPowerState();
        PowerState required = action == OperationKind.START ? PowerState.STOPPED : PowerState.RUNNING;
        if (current != required) {
            throw new ApiExceptions.Conflict("The resource is " + current + "; " + action + " needs it " + required);
        }
        if (catalog.provider(resource.getProviderId()).isEmpty()) {
            throw new ApiExceptions.Conflict("Provider '" + resource.getProviderId() + "' is not enabled");
        }
        ResourceOperation operation = operations.saveAndFlush(
            new ResourceOperation(resource, action, settings.maxAttempts, settings.deadline, user.getId()));
        audit.success(user.getId(), organizationId, auditAction, "resource", resource.getId());
        return new Tracked(resource, operation, null);
    }

    /** The ACTIVE network or subnet a new resource names; it must belong to the same provider as the new resource. */
    private CloudResource activeParent(UUID organizationId, UUID projectId, String type, String name, ProviderAdapter provider) {
        String kind = ResourceCatalog.NETWORK_VPC.equals(type) ? "virtual network" : "subnet";
        CloudResource parent = resources.findByOrganizationIdAndProjectIdAndStateNotOrderByCreatedAt(organizationId, projectId, ResourceState.DELETED)
            .stream()
            .filter(r -> type.equals(r.getType()) && r.getName().equals(name)
                && r.getState() == ResourceState.ACTIVE)
            .findFirst()
            .orElseThrow(() -> new ResourceTypeSpec.InvalidSpecException(
                "No ACTIVE " + kind + " named '" + name + "' in this project"));
        if (!parent.getProviderId().equals(provider.id())) {
            throw new ResourceTypeSpec.InvalidSpecException("The " + kind + " '" + name + "' belongs to "
                + providerName(parent.getProviderId()) + ", but this resource would be created by " + provider.displayName()
                + ". Both must be at the same provider: choose or create a " + kind + " there");
        }
        return parent;
    }

    private String providerName(String providerId) {
        return catalog.provider(providerId).map(ProviderAdapter::displayName).orElse("provider '" + providerId + "'");
    }

    /** Why the resource cannot be deleted now (dependents, or the provider's own rule), or null. */
    private String deletionBlocker(CloudResource resource) {
        if (ResourceCatalog.NETWORK_SUBNET.equals(resource.getType())) {
            List<String> machines = resources.findByOrganizationIdAndProjectIdAndStateNotOrderByCreatedAt(
                    resource.getOrganizationId(), resource.getProjectId(), ResourceState.DELETED).stream()
                .filter(r -> ResourceCatalog.COMPUTE_VM.equals(r.getType()) && resource.getName().equals(specOf(r).get("subnet")))
                .map(CloudResource::getName).toList();
            if (!machines.isEmpty()) {
                return "Subnet " + resource.getName() + " is still used by " + String.join(", ", machines) + "; delete them first";
            }
        }
        if (ResourceCatalog.NETWORK_VPC.equals(resource.getType())) {
            List<String> dependents = resources.findByOrganizationIdAndProjectIdAndStateNotOrderByCreatedAt(
                    resource.getOrganizationId(), resource.getProjectId(), ResourceState.DELETED).stream()
                .filter(r -> NetworkRules.ATTACHED.contains(r.getType())
                    && resource.getName().equals(specOf(r).get("network")))
                .map(CloudResource::getName).toList();
            if (!dependents.isEmpty()) {
                return "Network " + resource.getName() + " is still used by " + String.join(", ", dependents)
                    + "; delete them first";
            }
        }
        if (resource.getProviderResourceId() == null) {
            return null;
        }
        return catalog.provider(resource.getProviderId())
            .map(p -> p.deletionBlocker(resource.getId(), resource.getType()))
            .orElse(null);
    }

    public static Map<String, Object> specOf(CloudResource resource) {
        return JSON.readValue(resource.getSpec(), new TypeReference<Map<String, Object>>() { });
    }

    private ResourceOperation activeOperation(UUID resourceId) {
        return operations.findFirstByResourceIdAndStateIn(resourceId, ACTIVE).orElse(null);
    }

    private CloudResource find(UUID organizationId, UUID projectId, UUID resourceId) {
        return resources.findByIdAndOrganizationIdAndProjectId(resourceId, organizationId, projectId)
            .orElseThrow(() -> new ApiExceptions.NotFound("Resource not found"));
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
