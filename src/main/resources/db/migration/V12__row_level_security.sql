-- TEN-03: PostgreSQL itself keeps the rows of one organization away from another, as a second layer behind the
-- application's own checks. See docs/ROW-LEVEL-SECURITY.md.
--
-- Additive, and no row is read or rewritten. Row-level security is enabled but NOT forced: the owner of the tables (the
-- user that runs these migrations) is exempt, so the previous application version, backups and restores keep working
-- unchanged. The policies take effect for the restricted role the application switches to in every transaction
-- (com.asaa.cloud.rowsecurity.RowSecurity creates it at startup, because a database may refuse that and the application
-- must then still start). Until it does, nothing is protected by this file.
--
-- A new table with organization data needs a policy here and an entry in RowSecurity.GRANTS; RowSecurityIT fails without.

-- Each ALTER needs the table for itself for a moment, and keeps it until the end. Waiting for one table therefore holds up
-- live requests for the tables before it, so the wait for each is short: the deployment then fails, the previous version
-- keeps running, and it can be started again. Do not deploy while a backup or a long audit check is running.
SET LOCAL lock_timeout = '2s';

-- Set for one transaction only. Not set, or reset to '' after an earlier transaction on the same connection: null, which
-- equals nothing, so no row is visible.
CREATE FUNCTION row_security_organization() RETURNS UUID LANGUAGE sql STABLE PARALLEL SAFE
    AS $$ SELECT nullif(current_setting('asaa.organization_id', true), '')::uuid $$;
CREATE FUNCTION row_security_person() RETURNS UUID LANGUAGE sql STABLE PARALLEL SAFE
    AS $$ SELECT nullif(current_setting('asaa.person_id', true), '')::uuid $$;

-- (SELECT ...) lets PostgreSQL compute the value once per query, not once per row.
DO $$
DECLARE
    t TEXT;
BEGIN
    FOREACH t IN ARRAY ARRAY['organization_membership', 'organization_invitation', 'organization_quota', 'project',
        'cloud_resource', 'idempotency_record', 'resource_operation', 'provisioning_policy', 'approval_request',
        'service_account', 'api_key', 'usage_event', 'storage_bucket', 'storage_object', 'audit_event'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY organization_rows ON %I '
            'USING (organization_id = (SELECT row_security_organization()))', t);
    END LOOP;
END $$;

ALTER TABLE organization ENABLE ROW LEVEL SECURITY;
CREATE POLICY organization_rows ON organization USING (id = (SELECT row_security_organization()));

ALTER TABLE audit_chain ENABLE ROW LEVEL SECURITY;
CREATE POLICY organization_rows ON audit_chain USING (chain_id = (SELECT row_security_organization()));

-- Has no organization of its own: it follows the object it belongs to.
ALTER TABLE storage_object_content ENABLE ROW LEVEL SECURITY;
CREATE POLICY organization_rows ON storage_object_content USING (EXISTS (
    SELECT 1 FROM storage_object o
     WHERE o.id = object_id AND o.organization_id = (SELECT row_security_organization())));

-- A signed-in person, before any organization is chosen, may read: their own memberships, invitations waiting for their
-- verified address, and the organizations of both.
CREATE POLICY own_memberships ON organization_membership FOR SELECT USING (user_id = (SELECT row_security_person()));
CREATE POLICY own_invitations ON organization_invitation FOR SELECT USING (
    email = (SELECT u.verified_email FROM app_user u WHERE u.id = (SELECT row_security_person())));
CREATE POLICY own_organizations ON organization FOR SELECT USING (
    id IN (SELECT m.organization_id FROM organization_membership m WHERE m.user_id = (SELECT row_security_person()))
    OR id IN (SELECT i.organization_id FROM organization_invitation i WHERE i.state = 'PENDING' AND i.email =
        (SELECT u.verified_email FROM app_user u WHERE u.id = (SELECT row_security_person()))));

-- The trigger that extends the audit chain runs with its owner's rights, so the restricted role can add events without
-- any right to write audit_chain. It calls functions by name, hence the fixed search path.
DO $$
BEGIN
    EXECUTE format('ALTER FUNCTION audit_event_append() SECURITY DEFINER SET search_path = %I, pg_temp', current_schema());
END $$;
