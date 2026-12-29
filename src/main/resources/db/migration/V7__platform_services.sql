-- Platform services: object storage on PostgreSQL, and compute power actions. Additive only: no existing row is
-- removed or rewritten, except that running VMs get their (new) power state.

-- Compute power actions (start/stop/restart) run as operations like create and delete.
ALTER TABLE resource_operation DROP CONSTRAINT ck_operation_kind;
ALTER TABLE resource_operation ADD CONSTRAINT ck_operation_kind
    CHECK (kind IN ('CREATE', 'DELETE', 'START', 'STOP', 'RESTART'));

-- Power state of compute resources; NULL for types that have none.
ALTER TABLE cloud_resource ADD COLUMN power_state TEXT;
ALTER TABLE cloud_resource ADD CONSTRAINT ck_resource_power_state
    CHECK (power_state IS NULL OR power_state IN ('RUNNING', 'STOPPED'));
UPDATE cloud_resource SET power_state = 'RUNNING' WHERE type = 'compute.vm' AND state = 'ACTIVE';

-- Object storage. A bucket is a cloud_resource of type storage.bucket created by the object-store provider; its
-- access rule (minimum organization role to read and to write objects) is fixed when it is created.
CREATE TABLE storage_bucket (
    resource_id     UUID PRIMARY KEY REFERENCES cloud_resource (id) ON DELETE CASCADE,
    organization_id UUID        NOT NULL REFERENCES organization (id) ON DELETE CASCADE,
    project_id      UUID        NOT NULL REFERENCES project (id) ON DELETE CASCADE,
    name            TEXT        NOT NULL,
    read_role       TEXT        NOT NULL,
    write_role      TEXT        NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    CONSTRAINT ck_bucket_read_role CHECK (read_role IN ('VIEWER', 'MEMBER', 'ADMIN', 'OWNER')),
    CONSTRAINT ck_bucket_write_role CHECK (write_role IN ('MEMBER', 'ADMIN', 'OWNER'))
);
CREATE INDEX ix_bucket_project ON storage_bucket (organization_id, project_id);

-- Object metadata; the bytes live in storage_object_content so listings never read them.
CREATE TABLE storage_object (
    id              UUID PRIMARY KEY,
    bucket_id       UUID        NOT NULL REFERENCES storage_bucket (resource_id) ON DELETE CASCADE,
    organization_id UUID        NOT NULL REFERENCES organization (id) ON DELETE CASCADE,
    object_key      TEXT        NOT NULL,
    size_bytes      BIGINT      NOT NULL,
    content_type    TEXT        NOT NULL,
    sha256          TEXT        NOT NULL,
    created_by      UUID        NOT NULL REFERENCES app_user (id),
    created_at      TIMESTAMPTZ NOT NULL,
    updated_by      UUID        NOT NULL REFERENCES app_user (id),
    updated_at      TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_object_key UNIQUE (bucket_id, object_key),
    CONSTRAINT ck_object_size CHECK (size_bytes >= 0),
    CONSTRAINT ck_object_key CHECK (length(object_key) BETWEEN 1 AND 512)
);
CREATE INDEX ix_object_org ON storage_object (organization_id);

CREATE TABLE storage_object_content (
    object_id UUID PRIMARY KEY REFERENCES storage_object (id) ON DELETE CASCADE,
    content   BYTEA NOT NULL
);
