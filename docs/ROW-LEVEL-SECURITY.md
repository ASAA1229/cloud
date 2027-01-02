# Row-level security between organizations

PostgreSQL itself keeps the rows of one organization away from another (requirement TEN-03, capability CLD-ORG-03). It is a **second layer**: the access checks in `TenantAccess` and the organization in every query stay, and so do their 404 and 403 answers and audit entries. The layer is for the day one of them has a mistake: a query without its organization, or a request without its access check, then finds nothing instead of somebody else's data.

## Is it active?

It depends on the database, so look rather than assume:

- `GET /api/v1/platform/overview`, service *Identity & Access*, check **Row-level security between organizations** (also on the console's status page), or
- the log line at startup: `Row-level security is active`, or `Row-level security is NOT active` with the reason before it.

The application does not trust its own setup: it switches to the restricted role and asks PostgreSQL, table by table, whether row-level security applies. If not, it works exactly as before this was added, and says so.

**The hosted database (Neon) has not been checked.** Its owner can read the status after the next release. Until it says active, count on the first layer only there.

## How it works

The application signs in to PostgreSQL with one user (`SPRING_DATASOURCE_USERNAME`), which also runs the migrations and so owns every table. PostgreSQL exempts a table's owner from row-level security. `FORCE ROW LEVEL SECURITY` would lift that exemption, but not for users with `BYPASSRLS`, a right that the first user of a Neon project can have; it would also have broken the previous version, and backups made by a user without that right. So instead:

1. The V12 migration puts a policy on every table with organization data. By itself this changes nothing for the owner.
2. At startup the application creates a role `asaa_cloud_tenant`, if it is missing. The role cannot sign in, owns nothing, and gets the least rights the application needs: it cannot change or remove audit events or usage, or write audit chains, limits or the migration history.
3. Before its first statement, every transaction gives up the owner's rights and becomes that role, with **no organization set**: no rows.
4. `TenantAccess.require` sets the organization, and takes it back when the caller is not a member or has too low a role. So the access check is also what opens the data.

Role and organization are set with `set_config(..., true)`, which is `SET LOCAL`: PostgreSQL forgets both at commit or rollback. Nothing stays on a pooled connection, also behind a pooler that shares connections between transactions. A statement outside a transaction could not be restricted this way, so it is refused with an error.

## What it does not protect against

- **SQL injection, or a stolen database password.** Both can switch back to the owner. Closing this needs a second database user with its own password for the application, and the owner's only for migrations. That is an owner decision (credentials), and is not built.
- **Names and email addresses.** See *Tables left out*.
- **References.** A row can name a project or bucket of another organization if the application lets it; the row stays in its own organization and shows nothing of the other.
- **A wrong organization after a right check.** A person who belongs to two organizations is limited to the one the request names.

## Tables

Behind a policy (18): `organization`, `organization_membership`, `organization_invitation`, `organization_quota`, `project`, `cloud_resource`, `idempotency_record`, `resource_operation`, `provisioning_policy`, `approval_request`, `service_account`, `api_key`, `usage_event`, `storage_bucket`, `storage_object`, `storage_object_content` (through its object), `audit_event`, `audit_chain`.

Left out:

| Table | Reason |
|---|---|
| `app_user` | One row per person, not per organization: a person can belong to several, and is looked up at sign-in before any organization is known. It holds names and email addresses |
| `flyway_schema_history` | Names of the migrations that ran. The restricted role has no access to it |

**Adding a table:** write a policy in its migration and add it to `RowSecurity.GRANTS`, or to `LEFT_OUT` with a reason. `RowSecurityIT` fails otherwise, and so does every use of the table, because the role has no rights on it. Test data for it goes into `Organizations.seed`.

## Paths past one organization

Work that starts without a membership sets its organization itself:

| Where | What it may see |
|---|---|
| A signed-in person's own list (`/me`, `/organizations`, waiting invitations) | Own memberships, invitations for the own verified address, and the organizations of both. Read only, by policy |
| Accepting or declining an invitation | The inviting organization, after the invitation was found for the caller's verified address |
| Creating an organization | The new organization |
| Changing or removing a member, inviting | The organization named, just before the access check: its lock must come first |
| Worker: claim, result, bucket creation and removal | The organization of the operation |
| Writing an audit event | The organization of the event, in the event's own transaction |
| Health checks and platform status | Nothing; they only ask whether the database and the tables answer |

These look across organizations with the owner's rights, each for one query (`PlatformPath`; there is no other way in the code):

| Path | Returns |
|---|---|
| `OPERATION_CLAIM` | The next due operation |
| `APPROVAL_EXPIRY` | Overdue approval requests; each is then expired in its own organization |
| `OPERATION_METRICS` | Number of waiting and running operations |
| `API_KEY_LOOKUP` | One key by its id, to learn its organization |
| `SIGNED_LINK_LOOKUP` | The organization of one object; the link's signature is checked before anything is returned |
| `ORGANIZATION_LIMITS` | How many organizations a person created, and whether a slug is taken |
| `PROVIDER_LIMITS` | Sizes of all live resources of one type at one provider |
| `STORAGE_TOTAL` | Bytes stored by everyone |
| `AUDIT_WITHOUT_ORGANIZATION` | Nothing; writes events that belong to no organization |

Platform operators have no path in the application: they change limits in the database, as the owner. Backups and restores also run as the owner. The trigger that extends the audit chain runs with its owner's rights.

## Settings

| Variable | Meaning |
|---|---|
| `ASAA_CLOUD_ROW_SECURITY` | `auto` (default): use it if the database allows it. `required`: refuse to start without it. `off`: do not use it |
| `ASAA_CLOUD_ROW_SECURITY_ROLE` | Name of the role, default `asaa_cloud_tenant`. Roles belong to the whole server, so a second installation with another owner on the same server needs its own |

If the status says that the database did not let the application set up its role, a user who may create roles runs this once, with the application's user in place of `app_owner`, and the application is restarted. It grants the rest itself.

```sql
CREATE ROLE asaa_cloud_tenant NOLOGIN;
GRANT asaa_cloud_tenant TO app_owner;
```

Once it is active, set `ASAA_CLOUD_ROW_SECURITY=required`, so that a later change of the database cannot switch it off unnoticed. With `required`, a restore to a server that refuses the role does not start.

## Going back

1. **Without a deployment:** set `ASAA_CLOUD_ROW_SECURITY=off` and restart.
2. **To the previous version:** deploy it. Nothing has to be undone in the database: the previous version works as the owner, for whom the policies do not count, and Flyway accepts a database that is ahead of it. `RowSecuritySetupIT` tests both.

The migration reads and rewrites no rows. It needs each table for itself for a moment, and keeps it until the end, so live requests can wait while the migration waits. It therefore gives up after waiting 2 seconds for one table; the deployment then fails, the previous version keeps running, and it can be started again. Do not deploy while a backup or a long audit check is running.

The role is checked when the application starts. After a change of the role or its membership, or a restore into the running database, restart the application: until then every database request fails (nothing is shown to the wrong person), although the health check stays green.

## Cost

One more statement per transaction, sent before the first one, and the organization condition inside each query. A list page uses two transactions (who is asking, then the list), so it makes two more round trips to the database.

Measured on 2027-01-02 on a developer laptop, PostgreSQL 19 on the same machine, 301 organizations with 30,125 resources, 120,500 objects and 60,202 audit events; 400 requests per page with and without row-level security in turn, whole request in milliseconds:

| Page | Median before | Median with | 95th percentile before | 95th percentile with |
|---|---|---|---|---|
| Organizations | 6.4 | 8.1 | 8.9 | 11.0 |
| Members | 5.7 | 6.6 | 7.0 | 8.3 |
| Projects | 4.4 | 5.2 | 6.5 | 8.1 |
| Resources | 7.7 | 8.8 | 10.7 | 12.2 |
| Buckets (25) | 5.3 | 7.5 | 7.3 | 10.1 |
| Approvals | 6.8 | 8.0 | 10.0 | 11.3 |
| Audit events | 7.6 | 8.5 | 10.7 | 11.6 |
| Usage | 4.3 | 4.8 | 6.0 | 6.7 |

So 0.5 to 2.2 ms here. With a database on another machine, add two network round trips. The first measurement showed 6.4 against 10.0 ms for buckets; their query now counts and adds up objects in one pass instead of two, which makes it faster without row-level security too. The hosted database was not measured.

Repeat it: `ASAA_MEASURE_ROW_SECURITY=true mvnw verify -Dit.test=RowSecurityCostIT`.
