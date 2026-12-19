-- IAM-10: service accounts and API keys for the CLI, SDKs and automation.
-- A service account belongs to exactly one organization. It acts through its own app_user row (issuer
-- 'urn:asaa-cloud:service-account') and an ordinary organization membership, so every existing tenant-access
-- check applies to it unchanged. Its role lives in that membership; the service never grants OWNER.
-- API keys are stored only as SHA-256 hashes of a 256-bit random secret; the secret is shown once at creation.

CREATE TABLE service_account (
    id              UUID PRIMARY KEY,
    organization_id UUID        NOT NULL REFERENCES organization (id) ON DELETE CASCADE,
    user_id         UUID        NOT NULL REFERENCES app_user (id),
    name            TEXT        NOT NULL,
    description     TEXT,
    created_by      UUID        NOT NULL REFERENCES app_user (id),
    created_at      TIMESTAMPTZ NOT NULL,
    disabled_at     TIMESTAMPTZ,
    disabled_by     UUID REFERENCES app_user (id),
    CONSTRAINT uq_service_account_user UNIQUE (user_id),
    CONSTRAINT uq_service_account_name UNIQUE (organization_id, name),
    CONSTRAINT ck_service_account_name CHECK (name ~ '^[a-z0-9][a-z0-9-]{1,38}[a-z0-9]$')
);

CREATE TABLE api_key (
    id                 UUID PRIMARY KEY,
    service_account_id UUID        NOT NULL REFERENCES service_account (id) ON DELETE CASCADE,
    organization_id    UUID        NOT NULL REFERENCES organization (id) ON DELETE CASCADE,
    name               TEXT        NOT NULL,
    secret_hash        BYTEA       NOT NULL,
    created_by         UUID        NOT NULL REFERENCES app_user (id),
    created_at         TIMESTAMPTZ NOT NULL,
    expires_at         TIMESTAMPTZ NOT NULL,
    last_used_at       TIMESTAMPTZ,
    revoked_at         TIMESTAMPTZ,
    revoked_by         UUID REFERENCES app_user (id),
    CONSTRAINT ck_api_key_expiry CHECK (expires_at > created_at),
    CONSTRAINT ck_api_key_hash CHECK (octet_length(secret_hash) = 32)
);
CREATE INDEX ix_api_key_account ON api_key (service_account_id);
