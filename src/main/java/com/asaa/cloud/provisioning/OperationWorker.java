package com.asaa.cloud.provisioning;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.asaa.cloud.audit.AuditService;
import com.asaa.cloud.metering.UsageLedger;
import com.asaa.cloud.observability.PlatformMetrics;
import com.asaa.cloud.rowsecurity.PlatformPath;
import com.asaa.cloud.rowsecurity.RowSecurity;
import com.asaa.cloud.tenancy.Role;
import com.asaa.cloud.tenancy.TenantAccess;

/**
 * Runs queued provisioning operations (RES-03). Each operation is handled in three steps so no database
 * transaction or row lock is held while a provider works:
 * <ol>
 * <li>claim (short transaction, SKIP LOCKED, lease set),</li>
 * <li>call the provider with a timeout (no transaction),</li>
 * <li>record the result (short transaction, row locked, ignored if the lease was lost to another worker).</li>
 * </ol>
 * A worker only claims operations of providers enabled in this instance. Operations run one at a time per
 * instance; run more instances (or add a pool here) for more throughput.
 */
@Component
class OperationWorker {

    @Configuration
    @EnableScheduling
    static class Scheduling {
    }

    private static final Logger log = LoggerFactory.getLogger(OperationWorker.class);

    private final ResourceOperationRepository operations;
    private final CloudResourceRepository resources;
    private final ResourceCatalog catalog;
    private final OperationSettings settings;
    private final AuditService audit;
    private final PlatformMetrics metrics;
    private final UsageLedger usage;
    private final PolicyService policies;
    private final QuotaService quotas;
    private final ApprovalRequestRepository approvals;
    private final TenantAccess access;
    private final RowSecurity rowSecurity;
    private final TransactionTemplate tx;
    private final ExecutorService calls = Executors.newVirtualThreadPerTaskExecutor();

    OperationWorker(ResourceOperationRepository operations, CloudResourceRepository resources, ResourceCatalog catalog,
                    OperationSettings settings, AuditService audit, PlatformMetrics metrics, UsageLedger usage,
                    PolicyService policies, QuotaService quotas, ApprovalRequestRepository approvals, TenantAccess access,
                    RowSecurity rowSecurity, PlatformTransactionManager transactionManager) {
        this.operations = operations;
        this.resources = resources;
        this.catalog = catalog;
        this.settings = settings;
        this.audit = audit;
        this.metrics = metrics;
        this.usage = usage;
        this.policies = policies;
        this.quotas = quotas;
        this.approvals = approvals;
        this.access = access;
        this.rowSecurity = rowSecurity;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /**
     * One claimed attempt: everything the provider call needs, captured inside the claim transaction. With an
     * {@code ending} the provider is only asked whether the resource exists after all.
     */
    record Attempt(UUID operationId, int attempt, OperationKind kind, String providerId, String type,
                   String providerResourceId, ProviderAdapter.Request request, Ending ending) {
    }

    /**
     * Why a create is given up.
     *
     * @param reason  shown when nothing exists at the provider
     * @param cause   the same without any claim about what exists there
     * @param refused the organization's rules no longer allow it
     */
    record Ending(String reason, String cause, boolean refused) {
    }

    @Scheduled(fixedDelayString = "${asaa.cloud.provisioning.operations.poll-interval:PT1S}")
    void poll() {
        if (!settings.workerEnabled) {
            return;
        }
        try {
            for (int i = 0; i < settings.batchSize && runOne(); i++) {
                // keep going while work is due
            }
        } catch (RuntimeException e) {
            log.error("Operation worker poll failed", e);
        }
    }

    /** Returns false when nothing was due. */
    boolean runOne() {
        List<String> providerIds = catalog.providers().stream().map(ProviderAdapter::id).toList();
        if (providerIds.isEmpty()) {
            return false;
        }
        Claim claim = tx.execute(status -> claim(providerIds));
        if (claim == null) {
            return false;
        }
        if (claim.attempt() != null) {
            ProviderAdapter.Outcome outcome = call(claim.attempt());
            tx.executeWithoutResult(status -> complete(claim.attempt(), outcome));
        }
        return true;
    }

    /** {@code attempt} is null when the operation was settled during the claim (deadline, lost worker, cancel). */
    record Claim(Attempt attempt) {
    }

    private Claim claim(List<String> providerIds) {
        Instant now = Instant.now();
        ResourceOperation op = rowSecurity.platform(PlatformPath.OPERATION_CLAIM, () -> operations.claimNext(providerIds, now)).orElse(null);
        if (op == null) {
            return null;
        }
        rowSecurity.enter(op.getOrganizationId());
        CloudResource resource = resources.findById(op.getResourceId()).orElseThrow();
        boolean leaseExpired = op.getState() == OperationState.RUNNING;
        Ending ending = null;
        if (now.isAfter(op.getDeadlineAt())) {
            String cause = op.getFirstError() == null ? "Operation deadline reached" : op.getFirstError() + " (operation deadline reached)";
            ending = new Ending(op.isWaitingForCapacity() ? RetryPolicy.capacityWaitOver(op.getFirstError()) : cause, cause, false);
        } else if (leaseExpired && op.isCancelRequested()) {
            settle(op, resource, RetryPolicy.Action.CANCEL, "Cancelled by request; the worker running it stopped");
            return new Claim(null);
        } else if (leaseExpired && op.getAttempts() >= op.getMaxAttempts()) {
            String cause = "Worker stopped during the last attempt";
            ending = new Ending(cause, cause, false);
        } else if (op.isWaitingForCapacity()) {
            String refusal = refusal(resource);
            ending = refusal == null ? null : new Ending(refusal, refusal, true);
        }
        if (ending != null && !mayExist(op)) {
            giveUp(op, resource, ending, ending.reason());
            return new Claim(null);
        }
        op.start(now, now.plus(settings.lease()));
        if (op.getKind() == OperationKind.CREATE && resource.getState() == ResourceState.REQUESTED) {
            resource.moveTo(ResourceState.PROVISIONING);
        }
        ProviderAdapter.Request request = new ProviderAdapter.Request(resource.getId(), resource.getOrganizationId(),
            resource.getProjectId(), resource.getType(), resource.getName(), ProvisioningService.specOf(resource),
            references(resource));
        return new Claim(new Attempt(op.getId(), op.getAttempts(), op.getKind(), op.getProviderId(), resource.getType(),
            resource.getProviderResourceId(), request, ending));
    }

    /** Whether an earlier try of this create may have made something at the provider although no answer said so. */
    private boolean mayExist(ResourceOperation op) {
        return op.getKind() == OperationKind.CREATE && op.getStartedAt() != null
            && catalog.provider(op.getProviderId()).map(ProviderAdapter::mayLeaveRemains).orElse(false);
    }

    /**
     * Why a create that has waited for capacity, possibly for hours, may no longer be launched, or null. The rules are
     * those of the create request, as they are now: the requester's role, the policy with its approvals, and the quotas.
     */
    private String refusal(CloudResource resource) {
        UUID organizationId = resource.getOrganizationId();
        if (!access.stillHas(resource.getCreatedBy(), organizationId, Role.MEMBER)) {
            return "Not created: whoever requested it may no longer create resources in this organization";
        }
        Map<String, Object> spec = ProvisioningService.specOf(resource);
        ProvisioningPolicy policy = policies.policyOf(organizationId);
        List<String> violations = policy.violations(resource.getType(), spec);
        if (!violations.isEmpty()) {
            return "Not created: the organization's provisioning policy no longer allows this: " + String.join("; ", violations);
        }
        List<String> approvalReasons = policy.approvalReasons(resource.getType(), spec);
        if (!approvalReasons.isEmpty() && !approvals.existsByResourceIdAndState(resource.getId(), ApprovalState.APPROVED)) {
            return "Not created: the organization's provisioning policy now asks for an approval first: "
                + String.join("; ", approvalReasons) + ". Delete this one and request it again";
        }
        String overLimit = quotas.overLimit(organizationId, resource.getType(), spec);
        return overLimit == null ? null : "Not created: the organization's quota no longer allows this: " + overLimit;
    }

    /** The network and subnet the resource names, so a provider can place it (a machine's network comes from its subnet). */
    private Map<String, ProviderAdapter.Reference> references(CloudResource resource) {
        Map<String, Object> spec = ProvisioningService.specOf(resource);
        Map<String, ProviderAdapter.Reference> found = new HashMap<>();
        if (spec.get("network") == null && spec.get("subnet") == null) {
            return found;
        }
        Map<String, CloudResource> byName = new HashMap<>();
        resources.findByOrganizationIdAndProjectIdAndStateNotOrderByCreatedAt(resource.getOrganizationId(),
            resource.getProjectId(), ResourceState.DELETED).forEach(r -> byName.put(r.getName(), r));
        CloudResource subnet = parent(byName, spec.get("subnet"), ResourceCatalog.NETWORK_SUBNET, resource);
        if (subnet != null) {
            found.put("subnet", new ProviderAdapter.Reference(subnet.getId(), subnet.getProviderResourceId()));
        }
        CloudResource network = parent(byName, subnet == null ? spec.get("network") : ProvisioningService.specOf(subnet).get("network"),
            ResourceCatalog.NETWORK_VPC, resource);
        if (network != null) {
            found.put("network", new ProviderAdapter.Reference(network.getId(), network.getProviderResourceId()));
        }
        return found;
    }

    private static CloudResource parent(Map<String, CloudResource> byName, Object name, String type, CloudResource child) {
        CloudResource found = name == null ? null : byName.get(name);
        return found != null && found.getType().equals(type) && found.getProviderId().equals(child.getProviderId()) ? found : null;
    }

    private ProviderAdapter.Outcome call(Attempt attempt) {
        ProviderAdapter provider = catalog.provider(attempt.providerId()).orElse(null);
        if (provider == null) {
            return ProviderAdapter.Outcome.failed("Provider '" + attempt.providerId() + "' is not enabled");
        }
        if (attempt.kind() == OperationKind.DELETE && attempt.providerResourceId() == null
                && !provider.mayLeaveRemains()) {
            return ProviderAdapter.Outcome.ok(null); // never created at the provider: nothing to remove
        }
        if (attempt.kind().isPowerAction() && attempt.providerResourceId() == null) {
            return ProviderAdapter.Outcome.failed("The resource does not exist at the provider");
        }
        Future<ProviderAdapter.Outcome> future = calls.submit(() -> switch (attempt.kind()) {
            case CREATE -> attempt.ending() == null ? provider.provision(attempt.request()) : provider.findCreated(attempt.request());
            case DELETE -> provider.deprovision(attempt.request(), attempt.providerResourceId());
            case START, STOP, RESTART -> provider.power(attempt.request(), attempt.providerResourceId(),
                attempt.kind(), attempt.operationId());
        });
        try {
            ProviderAdapter.Outcome outcome = future.get(settings.callTimeout.toMillis(), TimeUnit.MILLISECONDS);
            return outcome == null ? ProviderAdapter.Outcome.retryLater("Provider returned no result") : outcome;
        } catch (TimeoutException e) {
            future.cancel(true);
            return ProviderAdapter.Outcome.retryLater("Provider call timed out after " + settings.callTimeout.toMillis() + " ms");
        } catch (ExecutionException e) {
            log.warn("Provider {} failed on operation {}", provider.id(), attempt.operationId(), e.getCause());
            return ProviderAdapter.Outcome.retryLater("Provider error");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return ProviderAdapter.Outcome.retryLater("Worker interrupted");
        }
    }

    private void complete(Attempt attempt, ProviderAdapter.Outcome outcome) {
        rowSecurity.enter(attempt.request().organizationId());
        ResourceOperation op = operations.lockById(attempt.operationId()).orElse(null);
        if (op == null || op.getState() != OperationState.RUNNING || op.getAttempts() != attempt.attempt()) {
            log.warn("Dropping result of operation {} attempt {}: lease lost", attempt.operationId(), attempt.attempt());
            return;
        }
        CloudResource resource = resources.findById(op.getResourceId()).orElseThrow();
        Instant now = Instant.now();
        Instant deadline = op.getDeadlineAt();
        if (attempt.ending() != null) {
            // A machine found while it starts, after a wait for capacity, gets the usual time to finish. Only once:
            // accepting it ends the wait.
            if (!outcome.succeeded() && !(outcome.accepted() && op.isWaitingForCapacity())) {
                giveUp(op, resource, attempt.ending(), afterLooking(attempt, outcome));
                return;
            }
            log.info("Operation {} was about to be given up, but {} has its resource", op.getId(), op.getProviderId());
            deadline = now.plus(settings.deadline);
        }
        // Counted from the request, not from this answer: Oracle forgets a retry token 24 hours after its first use.
        Instant waitUntil = op.getCapacityWaitUntil() != null ? op.getCapacityWaitUntil() : op.getCreatedAt().plus(settings.capacityWait);
        RetryPolicy.Decision decision = RetryPolicy.decide(outcome, op.getAttempts(), op.getMaxAttempts(),
            op.isCancelRequested(), now, deadline,
            outcome.inProgress() ? settings.waitDelay() : settings.backoff(op.getAttempts()),
            new RetryPolicy.CapacityWait(op.getKind() == OperationKind.CREATE, op.isWaitingForCapacity(), waitUntil,
                settings.capacityDelay(), op.getFirstError()));
        if (decision.action() == RetryPolicy.Action.WAIT) {
            op.waitUntil(decision.retryAt(), decision.reason(), settings.deadline, outcome.accepted());
            return;
        }
        if (decision.action() == RetryPolicy.Action.WAIT_FOR_CAPACITY) {
            op.waitForCapacity(decision.retryAt(), waitUntil, decision.reason());
            metrics.operationRetried(op.getKind().name());
            log.info("Operation {} waits for free capacity at {}: next try {}, until {}", op.getId(), op.getProviderId(),
                decision.retryAt(), waitUntil);
            return;
        }
        if (decision.action() == RetryPolicy.Action.RETRY) {
            if (outcome.obstacle() != ProviderAdapter.Obstacle.RATE_LIMITED) {
                op.noteFailure(decision.reason());
            }
            op.retryAt(decision.retryAt(), decision.reason());
            metrics.operationRetried(op.getKind().name());
            return;
        }
        if (decision.action() == RetryPolicy.Action.SUCCEED) {
            // Metering (BIL-01) is written in this transaction, so usage and resource state always agree.
            if (op.getKind().isPowerAction()) {
                resource.setPowerState(op.getKind() == OperationKind.STOP ? PowerState.STOPPED : PowerState.RUNNING);
                op.finish(OperationState.SUCCEEDED, decision.reason());
                metrics.operationFinished(op.getKind().name(), "SUCCEEDED", op.getCreatedAt(), op.getFinishedAt());
                audit.success(null, op.getOrganizationId(), "resource." + switch (op.getKind()) {
                    case STOP -> "stopped";
                    case RESTART -> "restarted";
                    default -> "started";
                }, "resource", resource.getId());
                return;
            }
            if (op.getKind() == OperationKind.CREATE) {
                resource.markActive(outcome.providerResourceId(), outcome.address());
                usage.start(resource.getOrganizationId(), resource.getProjectId(), resource.getId(), resource.getType(),
                    resource.getProviderId(), resource.isSimulated(), resource.getUpdatedAt());
            } else {
                resource.moveTo(ResourceState.DELETED);
                usage.stop(resource.getId(), resource.getUpdatedAt());
            }
            op.finish(OperationState.SUCCEEDED, decision.reason());
            metrics.operationFinished(op.getKind().name(), "SUCCEEDED", op.getCreatedAt(), op.getFinishedAt());
            audit.success(null, op.getOrganizationId(),
                op.getKind() == OperationKind.CREATE ? "resource.provisioned" : "resource.deprovisioned",
                "resource", resource.getId());
            return;
        }
        settle(op, resource, decision.action(), decision.reason());
    }

    /** The reason a create failed, after the provider was asked what exists. Without an answer nothing is claimed. */
    private String afterLooking(Attempt attempt, ProviderAdapter.Outcome outcome) {
        Ending ending = attempt.ending();
        if (!outcome.retryable()) {
            return outcome.failureReason() == null || ending.refused() ? ending.reason() : outcome.failureReason();
        }
        String provider = catalog.provider(attempt.providerId()).map(ProviderAdapter::displayName).orElse("The provider");
        return ending.cause() + (outcome.accepted() ? ". It exists at " + provider + " but was not ready in time. Delete removes it"
            : ". " + provider + " could not be asked whether it was created after all, so it may exist there. Delete removes it");
    }

    private void giveUp(ResourceOperation op, CloudResource resource, Ending ending, String reason) {
        settle(op, resource, RetryPolicy.Action.FAIL, reason);
        if (ending.refused()) {
            audit.denied(null, op.getOrganizationId(), "resource.create", "resource", resource.getId(), reason);
        }
    }

    /**
     * Ends an operation as FAILED or CANCELLED; the resource becomes FAILED with the reason. A failed power action
     * leaves the resource as it was (ACTIVE, previous power state): the operation carries the error.
     */
    private void settle(ResourceOperation op, CloudResource resource, RetryPolicy.Action action, String reason) {
        op.finish(action == RetryPolicy.Action.CANCEL ? OperationState.CANCELLED : OperationState.FAILED, reason);
        metrics.operationFinished(op.getKind().name(), op.getState().name(), op.getCreatedAt(), op.getFinishedAt());
        if (!op.getKind().isPowerAction() && resource.getState().canTransitionTo(ResourceState.FAILED)) {
            resource.markFailed(reason);
        }
        audit.success(null, op.getOrganizationId(),
            action == RetryPolicy.Action.CANCEL ? "operation.cancelled" : "operation.failed", "operation", op.getId());
    }

    @PreDestroy
    void shutdown() {
        calls.shutdownNow();
    }
}
