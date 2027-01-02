# ASAA Cloud — Threat Model (Stage 1 control plane)

Status: **draft, awaiting human review.** Written against the code on `new` plus the rate-limit change. It covers what exists today; re-run it whenever a new trust boundary appears (first provider adapter, first non-local deployment, mobile app).

Method: STRIDE per component. Each threat has the mitigation in place, the evidence for it, and what is still open. "Open" items are tracked in [IMPLEMENTATION-REPORT.md](IMPLEMENTATION-REPORT.md) under security gaps.

## 1. What exists

```
 Browser (console, static JS) ──HTTPS later / HTTP on localhost now──► ASAA Cloud API (Spring Boot)
        │                                                                 │  JDBC
        │ authorization code + PKCE                                       ▼
        └───────────────► Keycloak (realm asaa-cloud) ◄── JWKS ──   PostgreSQL (app data, audit)
                                  │
                                  ▼
                           PostgreSQL (Keycloak data)
```

All of it runs in Docker Compose on one developer machine. Ports are published on `127.0.0.1` only; LAN exposure of the app is an explicit opt-in (`ASAA_CLOUD_BIND_ADDRESS=0.0.0.0`), and Keycloak is never exposed beyond localhost.

## 2. Assets

| Asset | Why it matters |
|---|---|
| User credentials and MFA secrets | Held only by Keycloak; the API never sees passwords |
| Access and refresh tokens | Bearer credentials for the API |
| Tenant data (organizations, memberships, projects) | Cross-tenant leakage is the most damaging failure for a cloud provider |
| Audit log | Evidence of who did what; must not be altered or silently skipped |
| Oracle Cloud API key (only when that provider is connected) | Creates and deletes infrastructure in the ASAA compartment of the owner's account |
| The owner's other Oracle workloads | Production machines in the same tenancy that ASAA Cloud must never touch |
| Signing keys (Keycloak realm keys) | Anyone holding them can mint tokens |
| Build pipeline and dependencies | A compromised dependency or workflow runs with repository permissions |

## 3. Trust boundaries

1. Browser ↔ API (untrusted client input, bearer tokens)
2. Browser ↔ Keycloak (login, MFA, redirects)
3. API ↔ Keycloak (key retrieval; the API trusts tokens only from the configured issuer)
4. API ↔ PostgreSQL (application credentials)
5. Host network ↔ Compose services (port publishing)
6. GitHub ↔ repository (CI workflows, third-party actions, dependencies)
7. API worker ↔ Oracle Cloud API (signed HTTPS; only when connected, off by default)
8. Tenant machines at Oracle ↔ internet, and ↔ the rest of the owner's tenancy

## 4. Threats

| # | STRIDE | Threat | Mitigation in place | Evidence | Open |
|---|---|---|---|---|---|
| T1 | Spoofing | Forged or tampered access token | Signature, issuer, audience and expiry validated; no issuer configured = every token rejected | `KeycloakIntegrationIT` (tampered token, wrong audience), `CloudApplicationIT` `anyTokenIsRejectedWhenNoIdentityProviderIsConfigured` | - |
| T2 | Spoofing | Token issued for another application replayed against the API | Audience must contain `asaa-cloud-api` | `KeycloakIntegrationIT` `tokenWithoutApiAudienceIsRejected` | - |
| T3 | Spoofing | Authorization code interception or login CSRF in the console | PKCE S256, `state` and `nonce` checked, public client with no password or implicit grant | `ConsoleSignInE2EIT`; realm client settings | - |
| T4 | Spoofing | Password guessing / credential stuffing | Keycloak brute-force lockout, password policy (length 12, history, not username/email), mandatory TOTP | `KeycloakIntegrationIT` `realmImportsWithMandatoryMfaAndHardenedSettings` | Breached-password screening; passkey login |
| T5 | Tampering | Changing another tenant's data by guessing ids | Every lookup scoped by organization and membership; non-members get 404. Second layer: PostgreSQL row-level security; a transaction sees one organization only after its access check, and nothing before ([ROW-LEVEL-SECURITY.md](ROW-LEVEL-SECURITY.md)) | `TenancyIsolationIT` (mutation-checked), `RowSecurityIT`, `RowSecuritySetupIT` | It stops mistakes in the application, not injected SQL or a stolen database password: the application signs in as the owner of the tables and can switch back. Only active where the database lets the application create its role: see the platform status. `app_user` is not covered |
| T6 | Tampering | Privilege escalation inside a tenant (member makes self owner, last owner removed) | Role hierarchy enforced server-side; only OWNER grants OWNER; last owner cannot be demoted (409) | `TenancyIsolationIT` `rolesLimitWhatMembersCanDo` | Custom roles will need the same tests |
| T7 | Tampering | Malformed or oversized input | Bean validation on request bodies, slug patterns enforced in DB checks, RFC 9457 errors without internals | `TenancyIsolationIT` `invalidAndDuplicateInputGetsProblemResponses` | Explicit request size limit at a reverse proxy |
| T8 | Repudiation | User denies a change, or denied attempts go unnoticed | Append-only audit events for changes and denials, recorded even when the request fails. The database refuses UPDATE, DELETE and TRUNCATE on the log, and a SHA-256 chain per organization shows a changed, missing or inserted event | `TenancyIsolationIT` `outsiderCannotSeeOrTouchAnotherTenantAndAttemptsAreAudited`; `AuditIntegrityIT`; `AuditMigrationIT` | **The application's role owns the hosted database, so whoever holds its password can switch the triggers off and recompute a chain.** Only a chain end (`headSequence`, `headHash`) kept outside the database, or an older backup, reveals that; signing in with a database role that does not own the tables would prevent it (the restricted role used for row-level security may not change the log or the chain, but the password still opens the owner). Events from before the chain are protected only from then on. Sign-in events live only in Keycloak; audit retention |
| T9 | Information disclosure | Tokens stolen from browser storage by injected script | Tokens kept in memory only; strict CSP (`script-src 'self'`, no inline script, no eval); `Referrer-Policy: no-referrer` keeps the code out of referrers | `ConsoleSignInE2EIT` (no token in storage, no CSP violations), `ContentSecurityPolicyTest` | Fonts from Google are the one third-party origin; self-host them with the React console |
| T10 | Information disclosure | Existence of other tenants revealed by 403 vs 404 | Outsiders always get 404 | `TenancyIsolationIT` | - |
| T11 | Information disclosure | Actuator or error pages leaking configuration | Only health and info exposed; everything else needs a token and is not exposed (404 with a token) | `CloudApplicationIT` `sensitiveActuatorEndpointsAreNotExposed`; Compose smoke | - |
| T12 | Information disclosure | Traffic sniffed on the network | Services published on localhost only by default | Compose smoke (binding checks) | **TLS before any non-local exposure** (SEC-09) |
| T13 | Information disclosure | Secrets committed to the repository | Only local-development defaults in Compose; production secrets never in the repo | Review of `docker-compose.yml`, `application.yml` | Secret scanning in CI; secrets store (RP-4) |
| T14 | Denial of service | Request flood against the API | Per-identity and per-address token buckets on `/api/**`; bounded memory; 429 with Retry-After | `RateLimitIT` (mutation-checked), `RateLimiterTest` | Limits are per instance; Keycloak endpoints rely on Keycloak's own protections; a reverse proxy should add connection limits |
| T15 | Denial of service | Expensive queries (unbounded lists) | Audit list has a capped `limit` | `TenancyController` | Pagination on all list endpoints as data grows |
| T16 | Elevation of privilege | Unauthenticated access to protected endpoints | Deny by default; only console files, overview, console config and health are public | `CloudApplicationIT` `tenancyApiRequiresBearerToken`, `TenancyIsolationIT` `requestsWithoutTokenAreRejected` | - |
| T17 | Elevation of privilege | Malicious or vulnerable dependency | Versions pinned, Maven Wrapper checksum pinned, SBOM per build, CodeQL, dependency review (high/critical and disallowed licences), Dependabot | `ci.yml`, `codeql.yml`, `dependency-review.yml`, `dependabot.yml` | Make these required checks; image scanning; pin third-party actions by commit SHA |
| T18 | Elevation of privilege | Compromised CI workflow writing to the repository | Workflows run with `contents: read` (CodeQL adds `security-events: write` only) | Workflow files | Branch protection and required reviews on `new`, `dev`, `main` (repository settings, maintainers) |
| T19 | Elevation of privilege | A tenant creates, changes or deletes another tenant's infrastructure through provisioning | Every operation is scoped by organization, project and role before it is queued; parent network and subnet are looked up in the same project only and must belong to the same provider; Oracle objects are matched by ASAA resource id, not by a client-supplied id | `TenancyIsolationIT`, `OciProvisioningIT`, `OciProviderTest` | Independent review |
| T20 | Tampering | ASAA Cloud changes or deletes the owner's other Oracle machines | Tenancy root refused; dedicated compartment; before each change or delete the object is read again and must be in that compartment and carry our tag and this ASAA resource id; deletes use `if-match`; the Oracle policy limits the API user to the compartment | `OciProviderTest` `resourcesWithoutOurTagAreNeverTouched`, `OciSettingsTest` `theTenancyRootIsRefusedAsCompartment` | The policy is set by the owner and cannot be checked from the code |
| T21 | Information disclosure | The Oracle API key leaks through logs, errors, the API or Git | Read from an environment variable or file; kept only as a key object; settings errors name variables, never values; Oracle's own error text is not shown or logged; no key in the repository | `OciSettingsTest` `wrongValuesAreNamedButNeverRepeated`, `OciProviderTest` `capacityLimitAndKeyErrorsHavePlainMessages` | Key rotation is manual; a secrets store (RP-4) |
| T22 | Spoofing | Somebody else answers as the Oracle API, or a request is replayed or altered | HTTPS with JDK certificate checks; host built from a validated region name, with no setting for another address; redirects not followed; requests signed over date, target, host and body hash | `OciProviderTest` (the fake server rejects unsigned or altered requests) | - |
| T23 | Denial of service | Costs, or the owner's free allowance used up | Always Free shapes only; limits per platform that cannot be raised above the free allowance; checked under a database lock when requested and again against Oracle's list before launch; retry token per resource, so a lost reply does not start a second machine | `OciProviderTest`, `OciProvisioningIT` | Machines outside the compartment share the allowance but are not visible; an Oracle quota policy is recommended |
| T24 | Elevation of privilege | Any person who signs in creates an organization and runs their own software on the owner's account | Real resources only for organizations the operator lists (`ASAA_OCI_ALLOWED_ORGANIZATIONS`, required); checked when requested and again by the worker | `OciSettingsTest`, `OracleConsoleE2EIT` | Members of a listed organization are trusted; use the approval policy for more control |
| T25 | Information disclosure | A new machine is open to the internet | Oracle's default incoming SSH rule is removed; nothing comes in without an explicit rule; SSH keys only; the old metadata endpoint is off | `OciProviderTest` `aNetworkHasARouteAGroupAndNoOpenPort` | Rules apply to every machine of a network; patching the machine is the user's job |
| T26 | Denial of service | Oracle is slow, silent or sends huge answers and blocks the worker | Time limit per request and per call, 2 MB response limit, operation deadline, bounded attempts, SKIP LOCKED leases | `OciProviderTest` `aSilentServerAndAnUnreachableOneAreTemporaryFailures`, `OperationWorkerIT` | One operation at a time per instance |
| T27 | Repudiation | Leftovers after a failed create keep running unnoticed | Deleting a failed resource looks for its tag at Oracle; it is reported deleted only when a successful list no longer shows it | `OciProvisioningIT` `aFailedCreateIsCleanedUpAtOracleWhenDeleted`, `OciProviderTest` `losingAccessIsNotMistakenForDeleted` | No drift detection: changes made in the Oracle console are not noticed |
| T28 | Denial of service | Any signed-in person fills the shared database | At most 5 organizations created per person and 256 MiB of objects over all organizations, both checked under a lock; people over a limit keep what they have | `PlatformLimitsIT` | Not limited: accounts, projects per organization, audit and usage records; watch the database size at the provider |
| T29 | Information disclosure | A stolen database dump is read | `scripts/db-backup.sh` refuses to run without a key and encrypts while reading; a wrong key or changed file stops a restore before it starts | CI job `backup-restore-drill` | One passphrase, rotated by hand and kept by the owner |

## 5. Not yet in scope

These have no attack surface yet, because the features do not exist: hypervisor access, billing data, mobile devices, and multi-instance deployment. Each will add boundaries and must extend this document before it ships.

Provisioning and the Oracle Cloud provider were added as T19 to T27 on 2026-12-30. The provider is off by default and has not been verified against a real tenancy. **Not yet modelled here:** object storage in PostgreSQL, and the free-tier hosted preview of `main` (Render API with Neon PostgreSQL, Vercel console proxying `/api`, Auth0 development tenant). They need their own rows.

### Personal data and erasure requests

**There is no built or tested procedure for erasing a person's data**, neither in the API or console nor as a script. This section states what a request meets today; how it is answered is the owner's decision.

- Name and email address are in `app_user`, and the addresses of invited people in `organization_invitation`. Removing somebody from an organization deletes the membership only.
- An `app_user` row cannot simply be deleted: organizations, resources, approvals and other records refer to it. Signing in again fills in the name and address again.
- Audit events hold no name or email address of their own. They identify a person by the internal user id (`actor_user_id`, and `target_id` for membership changes), which leads to a person only through `app_user`. Free text chosen by a user, such as an idempotency key, can appear in an event.
- Since V10 the database refuses to change or delete audit events. Switching the triggers off and editing a row would break the organization's hash chain, and the verification would report it. Audit events therefore stay as they are when a request is handled.
- The identity provider has its own copy of the account, backups keep earlier data until they are deleted, and uploaded files may contain anything.

Open before people outside the project use the service: decide with legal advice whether keeping the internal id in the audit log is acceptable and for how long, then build and test the erasure of `app_user` and invitation data.

## 6. Review

| Date | Reviewer | Result |
|---|---|---|
| 2026-12-13 | Drafted by the implementation team | Awaiting review by a maintainer not involved in writing the code |
