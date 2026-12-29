-- Stage 2 foundation: project-scoped cloud resources with a uniform lifecycle, and idempotency keys.

CREATE TABLE cloud_resource (
    id                   UUID PRIMARY KEY,
    organization_id      UUID        NOT NULL REFERENCES organization (id) ON DELETE CASCADE,
    project_id           UUID        NOT NULL REFERENCES project (id) ON DELETE CASCADE,
    type                 TEXT        NOT NULL,
    name                 TEXT        NOT NULL,
    provider_id          TEXT        NOT NULL,
    simulated            BOOLEAN     NOT NULL,
    state                TEXT        NOT NULL,
    spec                 TEXT        NOT NULL,
    provider_resource_id TEXT,
    failure_reason       TEXT,
    created_at           TIMESTAMPTZ NOT NULL,
    created_by           UUID        NOT NULL REFERENCES app_user (id),
    updated_at           TIMESTAMPTZ NOT NULL,
    CONSTRAINT ck_resource_state CHECK (state IN ('REQUESTED', 'PROVISIONING', 'ACTIVE', 'FAILED', 'DELETING', 'DELETED')),
    CONSTRAINT ck_resource_name CHECK (name ~ '^[a-z0-9][a-z0-9-]{1,38}[a-z0-9]$')
);
CREATE INDEX ix_resource_project ON cloud_resource (organization_id, project_id, created_at);
-- A name can be reused only after the earlier resource with that name is DELETED.
CREATE UNIQUE INDEX uq_resource_live_name ON cloud_resource (project_id, name) WHERE state <> 'DELETED';

CREATE TABLE idempotency_record (
    organization_id UUID        NOT NULL REFERENCES organization (id) ON DELETE CASCADE,
    idempotency_key TEXT        NOT NULL,
    request_hash    TEXT        NOT NULL,
    resource_id     UUID        NOT NULL REFERENCES cloud_resource (id) ON DELETE CASCADE,
    created_by      UUID        NOT NULL REFERENCES app_user (id),
    created_at      TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (organization_id, idempotency_key)
);
