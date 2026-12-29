-- IAM-11: invite a person by email. Purely additive: one nullable column and one new table.

-- Set only from a validated token whose email_verified claim is true (lower case). Invitations are matched against
-- this column, never against app_user.email, which may be unverified.
ALTER TABLE app_user ADD COLUMN verified_email TEXT;

CREATE TABLE organization_invitation (
    id              UUID PRIMARY KEY,
    organization_id UUID        NOT NULL REFERENCES organization (id) ON DELETE CASCADE,
    email           TEXT        NOT NULL,
    role            TEXT        NOT NULL,
    state           TEXT        NOT NULL,
    invited_by      UUID        NOT NULL REFERENCES app_user (id),
    created_at      TIMESTAMPTZ NOT NULL,
    expires_at      TIMESTAMPTZ NOT NULL,
    decided_at      TIMESTAMPTZ,
    CONSTRAINT ck_invitation_role CHECK (role IN ('OWNER', 'ADMIN', 'MEMBER', 'VIEWER')),
    CONSTRAINT ck_invitation_state CHECK (state IN ('PENDING', 'ACCEPTED', 'DECLINED', 'WITHDRAWN', 'EXPIRED')),
    CONSTRAINT ck_invitation_email CHECK (email = lower(email)),
    CONSTRAINT ck_invitation_expiry CHECK (expires_at > created_at)
);
CREATE UNIQUE INDEX uq_invitation_pending ON organization_invitation (organization_id, email) WHERE state = 'PENDING';
CREATE INDEX ix_invitation_email ON organization_invitation (email) WHERE state = 'PENDING';
CREATE INDEX ix_invitation_org ON organization_invitation (organization_id, created_at DESC);
