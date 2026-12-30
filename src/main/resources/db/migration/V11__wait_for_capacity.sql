-- PRV-04: a create may wait for free capacity at the provider for hours. Purely additive; the default lets the
-- previous release keep writing rows while both versions run.
ALTER TABLE resource_operation
    ADD COLUMN waiting_for_capacity BOOLEAN NOT NULL DEFAULT false,
    -- Set when the operation first meets no capacity and never moved, so the wait as a whole is limited.
    ADD COLUMN capacity_wait_until  TIMESTAMPTZ,
    -- The first real failure, kept so that later "too many requests" answers cannot hide it.
    ADD COLUMN first_error          TEXT;
