package com.asaa.cloud.provisioning;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.asaa.cloud.identity.CurrentUserService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;

/** Provisioning policy and approval requests of an organization (RES-06). */
@Tag(name = "Policies and approvals")
@RestController
@RequestMapping("/api/v1/organizations/{organizationId}")
@Validated
public class PolicyController {

    private final CurrentUserService currentUser;
    private final PolicyService policies;
    private final ApprovalService approvals;

    PolicyController(CurrentUserService currentUser, PolicyService policies, ApprovalService approvals) {
        this.currentUser = currentUser;
        this.policies = policies;
        this.approvals = approvals;
    }

    public record CommentRequest(@Size(max = 500) String comment) {
    }

    public record RejectRequest(@NotBlank @Size(max = 500) String comment) {
    }

    @Operation(operationId = "getPolicy", summary = "The organization provisioning policy (VIEWER+)")
    @GetMapping("/policy")
    PolicyService.PolicyView policy(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId) {
        return policies.get(currentUser.resolve(jwt), organizationId);
    }

    /** ADMIN or higher. Replaces the whole policy; unknown settings are rejected. Send {} to restore the default. */
    @Operation(operationId = "putPolicy", summary = "Replace the provisioning policy (ADMIN+); unknown settings are rejected")
    @PutMapping("/policy")
    PolicyService.PolicyView putPolicy(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                       @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                                           schema = @Schema(implementation = ProvisioningPolicy.class)))
                                       @RequestBody Map<String, Object> body) {
        return policies.put(currentUser.resolve(jwt), organizationId, body);
    }

    @Operation(operationId = "listApprovals", summary = "Approval requests, newest first (VIEWER+)")
    @GetMapping("/approvals")
    List<ApprovalService.ApprovalView> approvals(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                                 @RequestParam(required = false) ApprovalState state) {
        return approvals.list(currentUser.resolve(jwt), organizationId, state);
    }

    @Operation(operationId = "getApproval", summary = "One approval request (VIEWER+)")
    @GetMapping("/approvals/{approvalId}")
    ApprovalService.ApprovalView approval(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                          @PathVariable UUID approvalId) {
        return approvals.get(currentUser.resolve(jwt), organizationId, approvalId);
    }

    @Operation(operationId = "approveRequest", summary = "Approve a request (ADMIN+, never your own); queues the CREATE operation")
    @PostMapping("/approvals/{approvalId}/approve")
    ApprovalService.ApprovalView approve(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                         @PathVariable UUID approvalId,
                                         @Valid @RequestBody(required = false) CommentRequest request) {
        return approvals.approve(currentUser.resolve(jwt), organizationId, approvalId,
            request == null ? null : request.comment());
    }

    @Operation(operationId = "rejectRequest", summary = "Reject a request with a reason (ADMIN+)")
    @PostMapping("/approvals/{approvalId}/reject")
    ApprovalService.ApprovalView reject(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                        @PathVariable UUID approvalId, @Valid @RequestBody RejectRequest request) {
        return approvals.reject(currentUser.resolve(jwt), organizationId, approvalId, request.comment().strip());
    }

    @Operation(operationId = "withdrawRequest", summary = "Withdraw a request (the requester or ADMIN+)")
    @PostMapping("/approvals/{approvalId}/withdraw")
    ApprovalService.ApprovalView withdraw(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                          @PathVariable UUID approvalId) {
        return approvals.withdraw(currentUser.resolve(jwt), organizationId, approvalId);
    }
}
