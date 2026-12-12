package com.asaa.cloud.tenancy;

/** Organization roles, lowest to highest. Each role includes every permission of the roles below it. */
public enum Role {
    VIEWER, MEMBER, ADMIN, OWNER;

    public boolean atLeast(Role required) {
        return ordinal() >= required.ordinal();
    }
}
