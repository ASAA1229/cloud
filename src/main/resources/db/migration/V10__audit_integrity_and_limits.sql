-- GOV-04: the database refuses to change or remove audit events, and a hash chain shows when it happened anyway.
-- Everything runs in the database, so an application version from before this migration keeps writing valid events.
--
-- One chain per organization (events without an organization share one). Each event stores its position and
-- SHA-256(previous hash, position, all columns); audit_chain stores each chain's end, so a missing last event shows too.
--
-- Limit: whoever owns these tables can disable the triggers and recompute a whole chain. Only a copy of the chain's
-- end kept outside this database (an API response, a backup) reveals that. See docs/THREAT-MODEL.md, T8.

ALTER TABLE audit_event ADD COLUMN chain_seq BIGINT;
ALTER TABLE audit_event ADD COLUMN entry_hash BYTEA;

CREATE TABLE audit_chain (
    chain_id  UUID PRIMARY KEY,             -- the organization, or the nil UUID for events without one
    last_seq  BIGINT NOT NULL DEFAULT 0,
    last_hash BYTEA  NOT NULL DEFAULT '',
    adopted   BIGINT NOT NULL DEFAULT 0     -- events older than the chain: hashed as this migration found them
);

CREATE FUNCTION audit_chain_id(organization UUID) RETURNS UUID LANGUAGE sql IMMUTABLE
    AS $$ SELECT coalesce(organization, '00000000-0000-0000-0000-000000000000'::uuid) $$;

-- A JSON array keeps the columns apart and null different from ''. Time is in microseconds, so neither the
-- session's time zone nor its date style changes the hash.
CREATE FUNCTION audit_entry_hash(previous BYTEA, e audit_event) RETURNS BYTEA LANGUAGE sql STABLE AS $$
    SELECT sha256(convert_to(jsonb_build_array(encode(previous, 'hex'), e.chain_seq, e.id,
        (extract(epoch FROM e.occurred_at) * 1000000)::bigint, e.actor_user_id, e.organization_id, e.action,
        e.target_type, e.target_id, e.outcome, e.request_id, e.detail)::text, 'UTF8'))
$$;

-- Events that already exist, oldest first.
DO $$
DECLARE
    e        audit_event;
    previous BYTEA := '';
    position BIGINT := 0;
    chain    UUID;
BEGIN
    FOR e IN SELECT * FROM audit_event ORDER BY audit_chain_id(organization_id), id LOOP
        IF chain IS DISTINCT FROM audit_chain_id(e.organization_id) THEN
            chain := audit_chain_id(e.organization_id);
            previous := '';
            position := 0;
        END IF;
        position := position + 1;
        e.chain_seq := position;
        previous := audit_entry_hash(previous, e);
        UPDATE audit_event SET chain_seq = position, entry_hash = previous WHERE id = e.id;
    END LOOP;
END $$;
INSERT INTO audit_chain (chain_id, last_seq, last_hash, adopted)
    SELECT DISTINCT ON (audit_chain_id(organization_id)) audit_chain_id(organization_id), chain_seq, entry_hash, chain_seq
    FROM audit_event ORDER BY audit_chain_id(organization_id), chain_seq DESC;

ALTER TABLE audit_event ALTER COLUMN chain_seq SET NOT NULL;
ALTER TABLE audit_event ALTER COLUMN entry_hash SET NOT NULL;
CREATE UNIQUE INDEX uq_audit_chain_seq ON audit_event (audit_chain_id(organization_id), chain_seq);

-- The row lock on the chain's end lets one writer per chain through at a time, until its transaction ends.
CREATE FUNCTION audit_event_append() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    chain UUID := audit_chain_id(NEW.organization_id);
    head  audit_chain;
BEGIN
    INSERT INTO audit_chain (chain_id) VALUES (chain) ON CONFLICT DO NOTHING;
    SELECT * INTO STRICT head FROM audit_chain WHERE chain_id = chain FOR UPDATE;
    NEW.chain_seq := head.last_seq + 1;
    NEW.entry_hash := audit_entry_hash(head.last_hash, NEW);
    UPDATE audit_chain SET last_seq = NEW.chain_seq, last_hash = NEW.entry_hash WHERE chain_id = chain;
    RETURN NEW;
END $$;

CREATE FUNCTION audit_refuse_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% on % is refused: the audit log is append-only', TG_OP, TG_TABLE_NAME
        USING ERRCODE = 'insufficient_privilege';
END $$;

CREATE TRIGGER audit_event_append BEFORE INSERT ON audit_event
    FOR EACH ROW EXECUTE FUNCTION audit_event_append();
CREATE TRIGGER audit_event_no_change BEFORE UPDATE OR DELETE OR TRUNCATE ON audit_event
    FOR EACH STATEMENT EXECUTE FUNCTION audit_refuse_change();
-- The chain's end may only move from inside audit_event_append (trigger depth 1; a direct statement has depth 0).
CREATE TRIGGER audit_chain_no_write BEFORE INSERT OR UPDATE ON audit_chain
    FOR EACH STATEMENT WHEN (pg_trigger_depth() = 0) EXECUTE FUNCTION audit_refuse_change();
CREATE TRIGGER audit_chain_no_delete BEFORE DELETE OR TRUNCATE ON audit_chain
    FOR EACH STATEMENT EXECUTE FUNCTION audit_refuse_change();
-- ALWAYS: also fires when session_replication_role is 'replica'.
ALTER TABLE audit_event ENABLE ALWAYS TRIGGER audit_event_append;
ALTER TABLE audit_event ENABLE ALWAYS TRIGGER audit_event_no_change;
ALTER TABLE audit_chain ENABLE ALWAYS TRIGGER audit_chain_no_write;
ALTER TABLE audit_chain ENABLE ALWAYS TRIGGER audit_chain_no_delete;

-- Checks one chain in a single statement, so events written meanwhile cannot cause a false alarm. problem is null when
-- the chain is intact; otherwise broken_seq is the first position that does not fit. Reads the whole chain.
CREATE FUNCTION audit_chain_verify(chain UUID)
    RETURNS TABLE (events BIGINT, adopted BIGINT, last_seq BIGINT, last_hash TEXT, broken_seq BIGINT, problem TEXT)
    LANGUAGE sql STABLE AS $$
    WITH head AS (
        SELECT * FROM audit_chain c WHERE c.chain_id = chain
    ), entry AS (
        SELECT e.chain_seq, e.entry_hash, lag(e.chain_seq, 1, 0::bigint) OVER w AS previous_seq,
               audit_entry_hash(lag(e.entry_hash, 1, ''::bytea) OVER w, e) AS expected_hash
        FROM audit_event e WHERE audit_chain_id(e.organization_id) = chain
        WINDOW w AS (ORDER BY e.chain_seq)
    ), finding AS (
        SELECT previous_seq + 1 AS seq, 'MISSING' AS problem FROM entry WHERE chain_seq <> previous_seq + 1
        UNION ALL
        SELECT chain_seq, 'CHANGED' FROM entry WHERE chain_seq = previous_seq + 1 AND entry_hash <> expected_hash
        UNION ALL
        SELECT t.seq + 1, CASE WHEN t.seq < coalesce(h.last_seq, 0) THEN 'MISSING' ELSE 'CHANGED' END
        FROM (SELECT coalesce(max(chain_seq), 0) AS seq FROM entry) t LEFT JOIN head h ON true
        WHERE t.seq <> coalesce(h.last_seq, 0)
        UNION ALL
        SELECT h.last_seq, 'CHANGED' FROM head h JOIN entry ON entry.chain_seq = h.last_seq
        WHERE entry.entry_hash <> h.last_hash
    ), first_finding AS (
        SELECT f.seq, f.problem FROM finding f ORDER BY f.seq LIMIT 1
    )
    SELECT (SELECT count(*) FROM entry), coalesce(h.adopted, 0), coalesce(h.last_seq, 0),
           encode(coalesce(h.last_hash, ''), 'hex'), f.seq, f.problem
    FROM (SELECT 1) one LEFT JOIN head h ON true LEFT JOIN first_finding f ON true
$$;

-- STO-06: the limit on organizations per person counts by creator.
CREATE INDEX ix_organization_created_by ON organization (created_by);
