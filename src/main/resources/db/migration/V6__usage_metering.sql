-- BIL-01 usage metering: an append-only ledger of resource lifetimes.
-- START is written when a resource becomes ACTIVE, STOP when it becomes DELETED (only if it had started).
-- Usage for a period is derived from these events, so it can always be recomputed and reconciled.
-- Rows carry the provider and its simulated flag: simulated usage is measured but is never billable.

CREATE TABLE usage_event (
    id              BIGSERIAL PRIMARY KEY,
    organization_id UUID        NOT NULL REFERENCES organization (id) ON DELETE CASCADE,
    project_id      UUID        NOT NULL REFERENCES project (id) ON DELETE CASCADE,
    resource_id     UUID        NOT NULL REFERENCES cloud_resource (id) ON DELETE CASCADE,
    resource_type   TEXT        NOT NULL,
    provider_id     TEXT        NOT NULL,
    simulated       BOOLEAN     NOT NULL,
    event           TEXT        NOT NULL,
    occurred_at     TIMESTAMPTZ NOT NULL,
    recorded_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_usage_event CHECK (event IN ('START', 'STOP')),
    -- One START and at most one STOP per resource: a retried worker cannot double-count.
    CONSTRAINT uq_usage_event UNIQUE (resource_id, event)
);
CREATE INDEX ix_usage_org_time ON usage_event (organization_id, occurred_at);

-- The ledger is append-only: corrections are new events, never edits.
CREATE FUNCTION usage_event_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'usage_event is append-only';
END
$$;
CREATE TRIGGER tr_usage_event_append_only BEFORE UPDATE ON usage_event
    FOR EACH ROW EXECUTE FUNCTION usage_event_append_only();

-- Backfill resources that are running now. ACTIVE rows changed state last when they became ACTIVE, so updated_at is
-- their exact start. Resources that reached the provider and are now DELETING or FAILED have an unknown start; their
-- creation time is used, which can only over-state (never hide) usage.
INSERT INTO usage_event (organization_id, project_id, resource_id, resource_type, provider_id, simulated, event, occurred_at)
SELECT organization_id, project_id, id, type, provider_id, simulated, 'START',
       CASE WHEN state = 'ACTIVE' THEN updated_at ELSE created_at END
FROM cloud_resource
WHERE state = 'ACTIVE' OR (state IN ('DELETING', 'FAILED') AND provider_resource_id IS NOT NULL);
