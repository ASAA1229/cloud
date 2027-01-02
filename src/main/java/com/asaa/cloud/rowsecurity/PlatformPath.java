package com.asaa.cloud.rowsecurity;

/**
 * Every place that may look at rows of more than one organization. Each runs with the rights of the tables' owner, for
 * the given statements only, and hands back what is described here. Everything else sees one organization, one person's
 * own memberships and invitations, or nothing. Add a value only with a reason, and list it in docs/ROW-LEVEL-SECURITY.md.
 */
public enum PlatformPath {
    /** The worker claims the next due operation; the rest of that transaction sees the operation's organization only. */
    OPERATION_CLAIM,
    /** The sweep lists overdue approval requests; each is then expired in its own organization. */
    APPROVAL_EXPIRY,
    /** Gauges for /actuator/prometheus and the monitoring page: how many operations wait or run. A number only. */
    OPERATION_METRICS,
    /** An API key is looked up by its id to find out which organization it belongs to. */
    API_KEY_LOOKUP,
    /** A signed download link names an object only; its signature is checked before anything is returned. */
    SIGNED_LINK_LOOKUP,
    /** Sign-up: how many organizations this person created, and whether a slug is taken anywhere. */
    ORGANIZATION_LIMITS,
    /** Specs of all live resources of one type at one provider, for the limit over all organizations. */
    PROVIDER_LIMITS,
    /** Bytes stored by all organizations together. A number only. */
    STORAGE_TOTAL,
    /** Audit events that belong to no organization, such as a refused sign-up. Written, never read. */
    AUDIT_WITHOUT_ORGANIZATION
}
