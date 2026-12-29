-- Stage 2: asynchronous provisioning operations (RES-03) and per-organization quota overrides (RES-06).

CREATE TABLE resource_operation (
    id               UUID PRIMARY KEY,
    organization_id  UUID        NOT NULL REFERENCES organization (id) ON DELETE CASCADE,
    project_id       UUID        NOT NULL REFERENCES project (id) ON DELETE CASCADE,
    resource_id      UUID        NOT NULL REFERENCES cloud_resource (id) ON DELETE CASCADE,
    provider_id      TEXT        NOT NULL,
    kind             TEXT        NOT NULL,
    state            TEXT        NOT NULL,
    attempts         INTEGER     NOT NULL,
    max_attempts     INTEGER     NOT NULL,
    next_attempt_at  TIMESTAMPTZ NOT NULL,
    lease_until      TIMESTAMPTZ,
    deadline_at      TIMESTAMPTZ NOT NULL,
    cancel_requested BOOLEAN     NOT NULL,
    last_error       TEXT,
    created_by       UUID REFERENCES app_user (id),
    created_at       TIMESTAMPTZ NOT NULL,
    updated_at       TIMESTAMPTZ NOT NULL,
    started_at       TIMESTAMPTZ,
    finished_at      TIMESTAMPTZ,
    CONSTRAINT ck_operation_kind CHECK (kind IN ('CREATE', 'DELETE')),
    CONSTRAINT ck_operation_state CHECK (state IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    CONSTRAINT ck_operation_attempts CHECK (attempts >= 0 AND max_attempts >= 1)
);
-- At most one active operation per resource.
CREATE UNIQUE INDEX uq_operation_active ON resource_operation (resource_id) WHERE state IN ('PENDING', 'RUNNING');
-- The worker's claim query.
CREATE INDEX ix_operation_claim ON resource_operation (provider_id, next_attempt_at) WHERE state IN ('PENDING', 'RUNNING');
CREATE INDEX ix_operation_resource ON resource_operation (resource_id, created_at);

-- Platform-operator overrides of the configured default quotas; no row means the default applies.
CREATE TABLE organization_quota (
    organization_id UUID   NOT NULL REFERENCES organization (id) ON DELETE CASCADE,
    metric          TEXT   NOT NULL,
    limit_value     BIGINT NOT NULL,
    PRIMARY KEY (organization_id, metric),
    CONSTRAINT ck_quota_limit CHECK (limit_value >= 0)
);
