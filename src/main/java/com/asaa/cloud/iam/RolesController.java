package com.asaa.cloud.iam;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/** The role and permission model (RBAC) as enforced by the API; the same for every organization. */
@Tag(name = "Identity and access")
@RestController
@RequestMapping("/api/v1/iam")
public class RolesController {

    public record RoleModel(List<PermissionCatalogue.RoleView> roles, List<PermissionCatalogue.Permission> permissions) {
    }

    @Operation(operationId = "getRoleModel", summary = "Organization roles and the lowest role each action needs (any signed-in user)")
    @GetMapping("/roles")
    RoleModel roles() {
        return new RoleModel(PermissionCatalogue.ROLES, PermissionCatalogue.PERMISSIONS);
    }
}
