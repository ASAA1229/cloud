package com.asaa.cloud.provisioning;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.asaa.cloud.audit.AuditService;
import com.asaa.cloud.identity.AppUser;
import com.asaa.cloud.rowsecurity.PlatformPath;
import com.asaa.cloud.rowsecurity.RowSecurity;
import com.asaa.cloud.tenancy.Role;
import com.asaa.cloud.tenancy.TenantAccess;
import com.asaa.cloud.web.ApiExceptions;

/**
 * Approval requests for creates the policy flags (RES-06). Rules:
 * any member sees requests; ADMIN or higher approves or rejects, but never their own request (separation of duties,
 * also a database constraint); the requester (or an ADMIN) can withdraw; an undecided request expires.
 * Approving re-checks the current policy, then queues the CREATE operation. Rejection, withdrawal and expiry leave
 * the resource FAILED with the reason, so it can be deleted.
 */
@Service
public class ApprovalService {

    private static final Logger log = LoggerFactory.getLogger(ApprovalService.class);

    private final ApprovalRequestRepository approvals;
    private final CloudResourceRepository resources;
    private final ResourceOperationRepository operations;
    private final OperationSettings settings;
    private final PolicyService policies;
    private final TenantAccess access;
    private final AuditService audit;
    private final RowSecurity rowSecurity;
    private final TransactionTemplate tx;

    ApprovalService(ApprovalRequestRepository approvals, CloudResourceRepository resources,
                    ResourceOperationRepository operations, OperationSettings settings, PolicyService policies,
                    TenantAccess access, AuditService audit, RowSecurity rowSecurity,
                    PlatformTransactionManager transactionManager) {
        this.approvals = approvals;
        this.resources = resources;
        this.operations = operations;
        this.settings = settings;
        this.policies = policies;
        this.access = access;
        this.audit = audit;
        this.rowSecurity = rowSecurity;
        this.tx = new TransactionTemplate(transactionManager);
    }

    public record ApprovalView(UUID id, UUID projectId, UUID resourceId, String resourceName, String resourceType,
                               Map<String, Object> spec, UUID requestedBy, List<String> reasons, ApprovalState state,
                               UUID decidedBy, Instant decidedAt, String decisionComment, Instant expiresAt,
                               Instant createdAt) {
        static ApprovalView of(ApprovalRequest a, CloudResource r) {
            return a == null ? null : new ApprovalView(a.getId(), a.getProjectId(), a.getResourceId(),
                r == null ? null : r.getName(), r == null ? null : r.getType(),
                r == null ? null : ProvisioningService.specOf(r), a.getRequestedBy(),
                Arrays.asList(a.getReasons().split("\n")), a.getState(), a.getDecidedBy(), a.getDecidedAt(),
                a.getDecisionComment(), a.getExpiresAt(), a.getCreatedAt());
        }
    }

    /** Called by the create flow, inside its transaction. */
    ApprovalRequest open(CloudResource resource, UUID requester, List<String> reasons, ProvisioningPolicy policy) {
        ApprovalRequest request = approvals.saveAndFlush(
            new ApprovalRequest(resource, requester, String.join("\n", reasons), Duration.ofHours(policy.ttlHours())));
        audit.success(requester, resource.getOrganizationId(), "approval.request", "approval", request.getId());
        return request;
    }

    ApprovalRequest pendingFor(UUID resourceId) {
        return approvals.findFirstByResourceIdAndState(resourceId, ApprovalState.PENDING).orElse(null);
    }

    Map<UUID, ApprovalRequest> pendingByResource(UUID organizationId, UUID projectId) {
        return approvals.findByOrganizationIdAndProjectIdAndState(organizationId, projectId, ApprovalState.PENDING).stream()
            .collect(Collectors.toMap(ApprovalRequest::getResourceId, Function.identity(), (a, b) -> a));
    }

    @Transactional(readOnly = true)
    public List<ApprovalView> list(AppUser user, UUID organizationId, ApprovalState state) {
        access.require(user, organizationId, Role.VIEWER, "approval.list");
        List<ApprovalRequest> found = state == null
            ? approvals.findByOrganizationIdOrderByCreatedAtDesc(organizationId)
            : approvals.findByOrganizationIdAndStateOrderByCreatedAtDesc(organizationId, state);
        Map<UUID, CloudResource> byId = resources.findAllById(found.stream().map(ApprovalRequest::getResourceId).toList())
            .stream().collect(Collectors.toMap(CloudResource::getId, Function.identity()));
        return found.stream().map(a -> ApprovalView.of(a, byId.get(a.getResourceId()))).toList();
    }

    @Transactional(readOnly = true)
    public ApprovalView get(AppUser user, UUID organizationId, UUID approvalId) {
        access.require(user, organizationId, Role.VIEWER, "approval.read");
        ApprovalRequest a = approvals.findByIdAndOrganizationId(approvalId, organizationId)
            .orElseThrow(() -> new ApiExceptions.NotFound("Approval request not found"));
        return ApprovalView.of(a, resources.findById(a.getResourceId()).orElse(null));
    }

    @Transactional
    public ApprovalView approve(AppUser user, UUID organizationId, UUID approvalId, String comment) {
        access.require(user, organizationId, Role.ADMIN, "approval.approve");
        access.requireHuman(user, organizationId, "approval.approve");
        ApprovalRequest a = lockPending(organizationId, approvalId);
        if (a.getRequestedBy().equals(user.getId())) {
            audit.denied(user.getId(), organizationId, "approval.approve", "approval", a.getId(), "own request");
            throw new ApiExceptions.Forbidden("You cannot approve your own request; another ADMIN or OWNER must decide");
        }
        CloudResource resource = resources.findById(a.getResourceId()).orElseThrow();
        List<String> violations = policies.policyOf(organizationId)
            .violations(resource.getType(), ProvisioningService.specOf(resource));
        if (!violations.isEmpty()) {
            throw new ApiExceptions.Conflict("The current policy no longer allows this request: " + String.join("; ", violations)
                + ". Reject it instead.");
        }
        a.decide(ApprovalState.APPROVED, user.getId(), blankToNull(comment));
        resource.moveTo(ResourceState.REQUESTED);
        operations.saveAndFlush(new ResourceOperation(resource, OperationKind.CREATE, settings.maxAttempts, settings.deadline, user.getId()));
        audit.success(user.getId(), organizationId, "approval.approve", "approval", a.getId());
        return ApprovalView.of(a, resource);
    }

    @Transactional
    public ApprovalView reject(AppUser user, UUID organizationId, UUID approvalId, String comment) {
        access.require(user, organizationId, Role.ADMIN, "approval.reject");
        access.requireHuman(user, organizationId, "approval.reject");
        ApprovalRequest a = lockPending(organizationId, approvalId);
        CloudResource resource = resources.findById(a.getResourceId()).orElseThrow();
        a.decide(ApprovalState.REJECTED, user.getId(), comment);
        resource.markFailed("Rejected: " + comment);
        audit.success(user.getId(), organizationId, "approval.reject", "approval", a.getId());
        return ApprovalView.of(a, resource);
    }

    @Transactional
    public ApprovalView withdraw(AppUser user, UUID organizationId, UUID approvalId) {
        var membership = access.require(user, organizationId, Role.MEMBER, "approval.withdraw");
        ApprovalRequest a = lockPending(organizationId, approvalId);
        if (!a.getRequestedBy().equals(user.getId()) && !membership.getRole().atLeast(Role.ADMIN)) {
            audit.denied(user.getId(), organizationId, "approval.withdraw", "approval", a.getId(), "not the requester");
            throw new ApiExceptions.Forbidden("Only the requester or an ADMIN can withdraw this request");
        }
        CloudResource resource = resources.findById(a.getResourceId()).orElseThrow();
        a.decide(ApprovalState.WITHDRAWN, user.getId(), null);
        resource.markFailed("Approval request withdrawn");
        audit.success(user.getId(), organizationId, "approval.withdraw", "approval", a.getId());
        return ApprovalView.of(a, resource);
    }

    /** Deleting a resource that awaits approval withdraws its request first (caller holds the transaction). */
    void withdrawForDelete(CloudResource resource, UUID userId) {
        approvals.lockPendingByResourceId(resource.getId()).ifPresent(a -> {
            a.decide(ApprovalState.WITHDRAWN, userId, "Resource deleted");
            audit.success(userId, resource.getOrganizationId(), "approval.withdraw", "approval", a.getId());
        });
        resource.markFailed("Approval request withdrawn");
    }

    /** Expires undecided requests past their deadline. */
    @Scheduled(fixedDelayString = "${asaa.cloud.provisioning.approvals.expiry-sweep:PT1M}")
    void expireOverdue() {
        try {
            tx.executeWithoutResult(status -> {
                List<ApprovalRequest> overdue = rowSecurity.platform(PlatformPath.APPROVAL_EXPIRY, () ->
                    approvals.findTop50ByStateAndExpiresAtBeforeOrderByExpiresAt(ApprovalState.PENDING, Instant.now()));
                for (ApprovalRequest a : overdue) {
                    rowSecurity.enter(a.getOrganizationId());
                    ApprovalRequest locked = approvals.lockByIdAndOrganizationId(a.getId(), a.getOrganizationId()).orElse(null);
                    if (locked == null || locked.getState() != ApprovalState.PENDING) {
                        continue;
                    }
                    locked.decide(ApprovalState.EXPIRED, null, "No decision before " + locked.getExpiresAt());
                    resources.findById(locked.getResourceId()).ifPresent(r -> {
                        if (r.getState() == ResourceState.AWAITING_APPROVAL) {
                            r.markFailed("Approval request expired");
                        }
                    });
                    audit.success(null, locked.getOrganizationId(), "approval.expire", "approval", locked.getId());
                }
            });
        } catch (RuntimeException e) {
            log.error("Approval expiry sweep failed", e);
        }
    }

    private ApprovalRequest lockPending(UUID organizationId, UUID approvalId) {
        ApprovalRequest a = approvals.lockByIdAndOrganizationId(approvalId, organizationId)
            .orElseThrow(() -> new ApiExceptions.NotFound("Approval request not found"));
        if (a.getState() != ApprovalState.PENDING) {
            throw new ApiExceptions.Conflict("This request was already decided (" + a.getState() + ")");
        }
        if (Instant.now().isAfter(a.getExpiresAt())) {
            throw new ApiExceptions.Conflict("This request expired at " + a.getExpiresAt());
        }
        return a;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
