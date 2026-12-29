package com.asaa.cloud.tenancy;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.asaa.cloud.identity.CurrentUserService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;

/** Invite people by email and answer invitations (IAM-11). */
@Tag(name = "Invitations")
@RestController
@RequestMapping("/api/v1")
public class InvitationController {

    private final CurrentUserService currentUser;
    private final InvitationService invitations;

    InvitationController(CurrentUserService currentUser, InvitationService invitations) {
        this.currentUser = currentUser;
        this.invitations = invitations;
    }

    public record InviteRequest(@NotBlank @Email @Size(max = 254) String email, @NotNull Role role) {
    }

    @Operation(operationId = "createInvitation",
        summary = "Invite a person by email for 7 days (a person with ADMIN+; only an OWNER invites an OWNER). No email is sent, "
            + "and the answer does not say whether an account exists")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Created; Location points at the new item")
    })
    @PostMapping("/organizations/{organizationId}/invitations")
    ResponseEntity<InvitationService.InvitationView> invite(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                                            @Valid @RequestBody InviteRequest request) {
        var created = invitations.invite(currentUser.resolve(jwt), organizationId, request.email(), request.role());
        return ResponseEntity.created(URI.create("/api/v1/organizations/" + organizationId + "/invitations/" + created.id())).body(created);
    }

    @Operation(operationId = "listInvitations", summary = "Invitations of an organization, newest first (ADMIN+)")
    @GetMapping("/organizations/{organizationId}/invitations")
    List<InvitationService.InvitationView> list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId) {
        return invitations.list(currentUser.resolve(jwt), organizationId);
    }

    @Operation(operationId = "withdrawInvitation", summary = "Withdraw a waiting invitation (a person with ADMIN+)")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "Withdrawn; it can no longer be accepted")
    })
    @DeleteMapping("/organizations/{organizationId}/invitations/{invitationId}")
    ResponseEntity<Void> withdraw(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId, @PathVariable UUID invitationId) {
        invitations.withdraw(currentUser.resolve(jwt), organizationId, invitationId);
        return ResponseEntity.noContent().build();
    }

    @Operation(operationId = "listMyInvitations", summary = "Waiting invitations for the caller's verified email")
    @GetMapping("/me/invitations")
    List<InvitationService.MyInvitationView> mine(@AuthenticationPrincipal Jwt jwt) {
        return invitations.mine(currentUser.resolve(jwt));
    }

    @Operation(operationId = "acceptInvitation", summary = "Accept an invitation sent to the caller's verified email")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "Not found, expired, already answered or addressed to someone else (indistinguishable)",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(ref = "#/components/schemas/Problem")))
    })
    @PostMapping("/me/invitations/{invitationId}/accept")
    TenancyService.OrganizationView accept(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID invitationId) {
        return invitations.accept(currentUser.resolve(jwt), invitationId);
    }

    @Operation(operationId = "declineInvitation", summary = "Decline an invitation sent to the caller's verified email")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "Declined"),
        @ApiResponse(responseCode = "404", description = "Not found, expired, already answered or addressed to someone else (indistinguishable)",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(ref = "#/components/schemas/Problem")))
    })
    @PostMapping("/me/invitations/{invitationId}/decline")
    ResponseEntity<Void> decline(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID invitationId) {
        invitations.decline(currentUser.resolve(jwt), invitationId);
        return ResponseEntity.noContent().build();
    }
}
