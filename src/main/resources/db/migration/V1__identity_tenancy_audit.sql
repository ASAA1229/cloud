-- Stage 1 foundation: users (from the OIDC provider), organizations, memberships with roles, projects, audit log.
-- Every tenant-owned row carries organization_id so access can always be scoped to one tenant.

CREATE TABLE app_user (
    id           UUID PRIMARY KEY,
    issuer       TEXT        NOT NULL,
    subject      TEXT        NOT NULL,
    email        TEXT,
    display_name TEXT,
    created_at   TIMESTAMPTZ NOT NULL,
    last_seen_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_app_user_identity UNIQUE (issuer, subject)
);

CREATE TABLE organization (
    id         UUID PRIMARY KEY,
    slug       TEXT        NOT NULL,
    name       TEXT        NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    created_by UUID        NOT NULL REFERENCES app_user (id),
    CONSTRAINT uq_organization_slug UNIQUE (slug),
    CONSTRAINT ck_organization_slug CHECK (slug ~ '^[a-z0-9][a-z0-9-]{1,38}[a-z0-9]$')
);

CREATE TABLE organization_membership (
    organization_id UUID        NOT NULL REFERENCES organization (id) ON DELETE CASCADE,
    user_id         UUID        NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    role            TEXT        NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (organization_id, user_id),
    CONSTRAINT ck_membership_role CHECK (role IN ('OWNER', 'ADMIN', 'MEMBER', 'VIEWER'))
);
CREATE INDEX ix_membership_user ON organization_membership (user_id);

CREATE TABLE project (
    id              UUID PRIMARY KEY,
    organization_id UUID        NOT NULL REFERENCES organization (id) ON DELETE CASCADE,
    slug            TEXT        NOT NULL,
    name            TEXT        NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    created_by      UUID        NOT NULL REFERENCES app_user (id),
    CONSTRAINT uq_project_slug UNIQUE (organization_id, slug),
    CONSTRAINT ck_project_slug CHECK (slug ~ '^[a-z0-9][a-z0-9-]{1,38}[a-z0-9]$')
);

-- Append-only: the application never updates or deletes audit rows.
CREATE TABLE audit_event (
    id              BIGSERIAL PRIMARY KEY,
    occurred_at     TIMESTAMPTZ NOT NULL,
    actor_user_id   UUID,
    organization_id UUID,
    action          TEXT        NOT NULL,
    target_type     TEXT,
    target_id       TEXT,
    outcome         TEXT        NOT NULL,
    request_id      TEXT,
    detail          TEXT,
    CONSTRAINT ck_audit_outcome CHECK (outcome IN ('SUCCESS', 'DENIED'))
);
CREATE INDEX ix_audit_org_time ON audit_event (organization_id, occurred_at DESC);
