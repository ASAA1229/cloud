-- Stage 2: provisioning policies and approval requests (RES-06).

ALTER TABLE cloud_resource DROP CONSTRAINT ck_resource_state;
ALTER TABLE cloud_resource ADD CONSTRAINT ck_resource_state
    CHECK (state IN ('AWAITING_APPROVAL', 'REQUESTED', 'PROVISIONING', 'ACTIVE', 'FAILED', 'DELETING', 'DELETED'));

CREATE TABLE provisioning_policy (
    organization_id UUID PRIMARY KEY REFERENCES organization (id) ON DELETE CASCADE,
    document        TEXT        NOT NULL,
    updated_by      UUID        NOT NULL REFERENCES app_user (id),
    updated_at      TIMESTAMPTZ NOT NULL
);

CREATE TABLE approval_request (
    id               UUID PRIMARY KEY,
    organization_id  UUID        NOT NULL REFERENCES organization (id) ON DELETE CASCADE,
    project_id       UUID        NOT NULL REFERENCES project (id) ON DELETE CASCADE,
    resource_id      UUID        NOT NULL REFERENCES cloud_resource (id) ON DELETE CASCADE,
    requested_by     UUID        NOT NULL REFERENCES app_user (id),
    reasons          TEXT        NOT NULL,
    state            TEXT        NOT NULL,
    decided_by       UUID REFERENCES app_user (id),
    decided_at       TIMESTAMPTZ,
    decision_comment TEXT,
    expires_at       TIMESTAMPTZ NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL,
    CONSTRAINT ck_approval_state CHECK (state IN ('PENDING', 'APPROVED', 'REJECTED', 'WITHDRAWN', 'EXPIRED')),
    -- Separation of duties, enforced by the database as well as the service.
    CONSTRAINT ck_approval_not_self CHECK (state <> 'APPROVED' OR decided_by <> requested_by)
);
CREATE UNIQUE INDEX uq_approval_pending ON approval_request (resource_id) WHERE state = 'PENDING';
CREATE INDEX ix_approval_org_state ON approval_request (organization_id, state, created_at);
CREATE INDEX ix_approval_expiry ON approval_request (expires_at) WHERE state = 'PENDING';
