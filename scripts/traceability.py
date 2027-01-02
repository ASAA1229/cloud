"""Generates docs/REQUIREMENTS-TRACEABILITY.md from one table, so module and overall percentages are computed, not typed.

Status ladder (directive section 12): Planned < In development < Implemented < Tested < Security validated
< Release ready < Production ready. Credit counts verified work only:
  Planned 0, In development 0.25 (code exists for part of it), Implemented 0.5 (code exists, no automated test
  proves it), Tested 1.0 (an automated test in CI proves the stated scope).
Security validated / Release ready / Production ready need an independent review, a release candidate on `dev`,
and a production environment respectively; nothing qualifies yet, so no row is above Tested.
"""
import sys

CREDIT = {"Planned": 0.0, "In development": 0.25, "Implemented": 0.5, "Tested": 1.0}

# module key -> title
MODULES = [
    ("IAM", "Identity and access management"),
    ("ORG", "Customer and organization management"),
    ("TEN", "Tenant, hierarchy and project management"),
    ("RBAC", "Authorization (RBAC)"),
    ("RES", "Resource catalogue and provisioning"),
    ("PRV", "Infrastructure provider adapters"),
    ("CMP", "Compute"),
    ("STO", "Storage"),
    ("NET", "Networking"),
    ("DB", "Database services"),
    ("APP", "Application deployment"),
    ("AI", "AI infrastructure"),
    ("DEV", "Developer platform and clients"),
    ("MKT", "Marketplace"),
    ("BIL", "Billing, metering and quotas"),
    ("OBS", "Monitoring, observability and operations"),
    ("SEC", "Security and audit"),
    ("PLT", "Platform engineering, delivery and resilience"),
]

GROUPS = [
    ("Control-plane foundation (IAM, ORG, TEN, RBAC, SEC, OBS, DEV, PLT)",
     {"IAM", "ORG", "TEN", "RBAC", "SEC", "OBS", "DEV", "PLT"}),
    ("Cloud services and business (RES, PRV, CMP, STO, NET, DB, APP, AI, MKT, BIL)",
     {"RES", "PRV", "CMP", "STO", "NET", "DB", "APP", "AI", "MKT", "BIL"}),
]

T = "src/test/java/com/asaa/cloud/"
# (id, module, requirement, status, evidence, gap / next step)
ROWS = [
    ("IAM-01", "IAM", "Console sign-in via OIDC authorization code + PKCE; state and nonce checked", "Tested",
     f"`{T}console/ConsoleSignInE2EIT.java` (real browser, real Keycloak)", "React console migration keeps the same flow"),
    ("IAM-02", "IAM", "Password login with password policy and brute-force lockout (Keycloak)", "Tested",
     f"`{T}security/KeycloakIntegrationIT.java` `realmImportsWithMandatoryMfaAndHardenedSettings`", "Breached-password check"),
    ("IAM-03", "IAM", "MFA: TOTP mandatory for every new user", "Tested",
     "Realm `CONFIGURE_TOTP` default action, asserted in `KeycloakIntegrationIT`", "Recovery codes; MFA reset flow"),
    ("IAM-04", "IAM", "Passkeys / WebAuthn", "In development",
     "WebAuthn registration actions enabled in `identity/keycloak/realm/asaa-cloud-realm.json`",
     "Passkey login not wired into the browser flow; no test"),
    ("IAM-05", "IAM", "Biometric authentication", "Planned", "-", "Comes with passkeys (platform authenticators) and the mobile app"),
    ("IAM-06", "IAM", "Enterprise SSO (customer SAML / OIDC identity providers)", "Planned", "-",
     "Keycloak identity brokering per organization"),
    ("IAM-07", "IAM", "Password recovery", "Planned", "-", "Needs an SMTP server (approval: no paid service yet)"),
    ("IAM-08", "IAM", "Session and device management", "Planned", "-", "List/revoke sessions via Keycloak admin API"),
    ("IAM-09", "IAM", "Secure session handling: tokens only in memory, 5-minute access tokens, refresh, end-session logout", "Tested",
     "`ConsoleSignInE2EIT` checks no token in browser storage, reload resume, sign-out", "-"),
    ("IAM-10", "IAM", "Service accounts / API credentials for CLI, SDK and automation", "Tested",
     "`src/main/java/com/asaa/cloud/iam/` (org-scoped accounts, role capped at ADMIN, hashed expiring keys, max 2 active, revoke/disable); V5 migration; `ServiceAccountIT`, `ApiKeySecretTest`; console UI (admins create/disable accounts, create/revoke keys, secret shown once and never stored) tested in a real browser by `ServiceAccountConsoleE2EIT`",
     "Accounts cannot manage IAM, create orgs or decide approvals; no key rotation helper or usage history beyond last-used time"),
    ("IAM-11", "IAM", "User invitation", "Tested",
     "Invite by email with a role, list, withdraw, accept or decline with the verified email, 7-day expiry, audited; V8 migration; `InvitationIT`, console flow in `ConsoleFirstRunE2EIT`. `PUT /api/v1/organizations/{id}/members/{userId}` still adds an existing user by id (`TenancyIsolationIT`)", "No email is sent; the inviter tells the person to sign in"),

    ("ORG-01", "ORG", "Organizations: create, list, view, rename", "Tested", f"`{T}tenancy/TenancyIsolationIT.java`; console UI in `ConsoleFirstRunE2EIT`", "Delete/close, transfer"),
    ("ORG-02", "ORG", "Customer account categories: personal, developer, startup, SME, enterprise, government, education", "Planned", "-",
     "Account type on organization, verification and limits per type"),
    ("ORG-03", "ORG", "Membership management with last-owner protection", "Tested", "`TenancyIsolationIT` `rolesLimitWhatMembersCanDo`, `removedMemberLosesAccessAndOwnersAreProtected` and a test of two owners demoting each other at the same time; console UI in `ConsoleFirstRunE2EIT`", "-"),
    ("ORG-04", "ORG", "Customer profile, contacts, verification", "Planned", "-", "-"),

    ("TEN-01", "TEN", "Hierarchy Organization > Department > Team > Project > Resource", "In development",
     "Organization > Project (`V1__identity_tenancy_audit.sql`) > Resource (`V2__provisioning.sql`)", "Departments and teams"),
    ("TEN-02", "TEN", "Projects: create, list, view, rename within an organization", "Tested", "`TenancyIsolationIT`; console UI in `ConsoleFirstRunE2EIT`", "Delete"),
    ("TEN-03", "TEN", "Tenant isolation at the API and database-query layer", "Tested",
     "`TenancyIsolationIT` `outsiderCannotSeeOrTouchAnotherTenant...`, `projectIdFromAnotherOrganizationNeverResolves` (mutation-checked). Second layer: PostgreSQL row-level security (V12 migration, `rowsecurity` package, `docs/ROW-LEVEL-SECURITY.md`): `RowSecurityIT` tries reading and writing another organization's rows in SQL for every table, without an organization, over a reused connection and with two organizations at once; `RowSecuritySetupIT` covers an owner with Neon's rights, a database that refuses the role, and the upgrade with data",
     "Row-level security guards against mistakes in the application, not against somebody with the database password or able to run SQL of their own; names and email addresses (`app_user`) are not behind it. Whether it is active on the hosted database shows in its platform status"),
    ("TEN-04", "TEN", "Tenant isolation at the resource and infrastructure layer", "Planned", "-", "Comes with the provider adapters"),

    ("RBAC-01", "RBAC", "Predefined roles OWNER/ADMIN/MEMBER/VIEWER, deny by default (non-member 404, low role 403)", "Tested",
     "`TenancyIsolationIT`, `CloudApplicationIT` `tenancyApiRequiresBearerToken`", "-"),
    ("RBAC-02", "RBAC", "Custom roles with fine-grained permissions", "In development",
     "Read-only permission catalogue `GET /api/v1/iam/roles` (`PermissionCatalogue`: every action with its minimum role, people-only flag and scope; `PermissionCatalogueTest` checks it against the code); per-bucket read/write roles", "Custom roles; roles become permission sets"),
    ("RBAC-03", "RBAC", "Role scope per department/team/project; conditional policies", "Planned", "-", "Depends on TEN-01"),

    ("RES-01", "RES", "Resource catalogue with typed metadata", "Tested", "`src/main/java/com/asaa/cloud/provisioning/ResourceCatalog.java`; `ResourceCatalogTest`; `ProvisioningIT` `discoveryListsTheSimulatedProviderAndItsTypes`", "More types arrive with real adapters"),
    ("RES-02", "RES", "Uniform resource lifecycle state machine", "Tested", "`src/main/java/com/asaa/cloud/provisioning/ResourceState.java`; `ResourceStateTest`; `ProvisioningIT` `lifecycleCreateReadListDeleteIsAudited`", "-"),
    ("RES-03", "RES", "Asynchronous operations with retries, timeouts and cancellation", "Tested", "`src/main/java/com/asaa/cloud/provisioning/OperationWorker.java` (SKIP LOCKED claims, leases, call timeout, deadline, backoff); `OperationWorkerIT`; `RetryPolicyTest`", "Operations run one at a time per instance"),
    ("RES-04", "RES", "Idempotency keys on every mutating provisioning call", "Tested", "`Idempotency-Key` required on create; `ProvisioningIT` `idempotencyKeyReplaysAndRefusesADifferentRequest`; delete is idempotent", "-"),
    ("RES-05", "RES", "Validation, authorization and audit on every provisioning operation", "Tested", "`ProvisioningIT` `rolesAndTenantIsolationApplyToResources`, `invalidTypesAndSettingsGetProblemResponses`", "-"),
    ("RES-06", "RES", "Quotas, policy checks and approvals", "Tested", "Quotas (BIL-02); `src/main/java/com/asaa/cloud/provisioning/ProvisioningPolicy.java`, `ApprovalService.java`; `PolicyApprovalIT`, `ProvisioningPolicyTest`", "Approvals need a second ADMIN (separation of duties)"),

    ("PRV-01", "PRV", "Provider adapter interface with capability discovery", "Tested", "`src/main/java/com/asaa/cloud/provisioning/ProviderAdapter.java`; `GET /api/v1/providers`, `GET /api/v1/resource-types`", "-"),
    ("PRV-02", "PRV", "Local development adapter, clearly labelled as simulated", "Tested", "`src/main/java/com/asaa/cloud/provisioning/LocalSimulatedProvider.java`: creates no infrastructure; every resource shows `simulated: true`", "Disable with ASAA_CLOUD_LOCAL_SIMULATOR_ENABLED=false"),
    ("PRV-03", "PRV", "ASAA-owned infrastructure adapter (Linux + KVM/libvirt)", "Planned", "-", "Stage 3; needs a host"),
    ("PRV-04", "PRV", "Third-party infrastructure adapters (hybrid/private cloud)", "In development",
     "Oracle Cloud adapter `src/main/java/com/asaa/cloud/provisioning/oci/` (machines, networks, subnets, incoming rules): off by default, one compartment, Always Free limits, listed organizations only, tag check before every change; a machine without free capacity waits up to 24 hours and is tried again about every 10 minutes, each time checking role, policy and quotas again, and is looked for at Oracle before it is reported as failed (`CapacityWaitIT`); tested only against a local fake Oracle server (`OciProviderTest`, `OciProvisioningIT`), never against a real tenancy; `OracleConsoleE2EIT`",
     "Not verified: needs one run in the owner's tenancy (docs/ORACLE-PROVIDER.md). No drift detection; other clouds missing"),

    ("CMP-01", "CMP", "Virtual machines", "In development",
     "`compute.vm` create/delete plus start/stop/restart operations (`POST .../resources/{id}/actions/{action}`, power state in V7 migration, MEMBER+, audited) run through `LocalSimulatedProvider`, which creates nothing, unless the operator connects Oracle Cloud (PRV-04, not verified live); Compute status is computed as Configuration Required while only the simulator exists; `PlatformServicesIT`",
     "A run against a real provider (PRV-04 needs the owner's Oracle settings); no images, consoles or resizing"),
    ("CMP-02", "CMP", "Dedicated servers", "Planned", "-", "-"),
    ("CMP-03", "CMP", "Containers", "Planned", "-", "Stage 4"),
    ("CMP-04", "CMP", "Serverless functions", "Planned", "-", "-"),
    ("CMP-05", "CMP", "GPU compute", "Planned", "-", "Needs hardware approval"),

    ("STO-01", "STO", "Object storage", "Tested",
     "`src/main/java/com/asaa/cloud/storage/`: buckets provisioned by the real `object-store` provider (not simulated); objects stored persistently in PostgreSQL behind a `StorageBackend` interface (V7 migration); upload with size, key and content-type checks, download, list, delete; per-bucket read/write roles; organization byte limit; HMAC-signed expiring download links; usage per organization; console Object Storage pages (upload, share link, delete tested in a real browser by `ServiceAccountConsoleE2EIT`); `ObjectStorageIT` (bucket isolation, ACL, limits, link expiry and tampering), `StorageValidationTest`",
     "Small objects only (5 MiB default, 100 MiB per organization) because the hosted database is Neon free tier; S3-compatible backend is a stub that reports Configuration Required; no versioning, multipart or lifecycle rules"),
    ("STO-02", "STO", "Block storage", "Planned", "-", "-"),
    ("STO-03", "STO", "File storage", "Planned", "-", "-"),
    ("STO-04", "STO", "Backup and archival storage", "Planned", "-", "-"),

    ("NET-01", "NET", "Virtual networks, subnets, routing", "In development",
     "`network.vpc`, `network.subnet`, `network.public-ip` types with CIDR validation (canonical blocks, subnet inside its network, parent must be ACTIVE, network with dependents cannot be deleted; `NetworkRules`); provisioned by `LocalSimulatedProvider`, which creates nothing, or by the Oracle Cloud adapter as a VCN with gateway and route (PRV-04, not verified live; no reserved public IPs); `NetworkRulesTest`, `PlatformServicesIT`",
     "A run against a real provider; no routing tables of one's own"),
    ("NET-02", "NET", "Firewall / security groups", "In development",
     "`network.firewall-rule` (direction, protocol, port range, source CIDR, action) validated and stored; the simulator enforces nothing; the Oracle Cloud adapter turns incoming allow rules into security group rules and refuses deny and outgoing rules (PRV-04, not verified live); `PlatformServicesIT`",
     "Enforcement seen at a real provider"),
    ("NET-03", "NET", "DNS and load balancing", "Planned", "-", "Stage 4"),
    ("NET-04", "NET", "Edge locations / CDN", "Planned", "-", "-"),

    ("DB-01", "DB", "Managed relational databases", "Planned", "-", "-"),
    ("DB-02", "DB", "NoSQL and distributed databases", "Planned", "-", "-"),
    ("DB-03", "DB", "Caching service", "Planned", "-", "-"),

    ("APP-01", "APP", "Managed application deployment", "Planned", "-", "Stage 4"),
    ("AI-01", "AI", "Model hosting and inference", "Planned", "-", "-"),
    ("AI-02", "AI", "Training and fine-tuning", "Planned", "-", "-"),
    ("AI-03", "AI", "AI agents", "Planned", "-", "-"),

    ("DEV-01", "DEV", "Versioned REST API with one error model (RFC 9457) and request ids", "Tested",
     "`TenancyIsolationIT` `invalidAndDuplicateInputGetsProblemResponses`, `CloudApplicationIT`", "Grows with each service"),
    ("DEV-02", "DEV", "OpenAPI contract and contract tests", "Tested",
     "OpenAPI 3.1 at `/v3/api-docs` (off by default, so not published in production; `CloudApplicationIT`), committed as `contracts/asaa-cloud-api/v1/openapi.json`; `OpenApiContractIT` "
     "(drift and lint), every API IT validates responses via `ContractValidation`, `ApiContractTest`",
     "Request-body validation"),
    ("DEV-03", "DEV", "Web console", "In development",
     "Vanilla-JS console (`src/main/resources/static`) with hash-routed pages: Overview, Identity & Access (overview, users, roles & permissions, service accounts, API keys, access policies, audit logs), Compute, Object Storage (buckets, object browser, usage), Networking, Monitoring, Usage, Settings; access policies are edited in a form (JSON still available); the environment label comes from the server (\"hosted preview\" on Render)",
     "Browser tests (`ConsoleSignInE2EIT`, `ConsoleFirstRunE2EIT`, `ServiceAccountConsoleE2EIT`, `ConsolePagesE2EIT`, `ConsoleSmoothE2EIT`) cover every page, including users, access policies, approvals, usage, audit, compute power and networking, for an owner, an admin, a viewer and a person without an organization, page width at 320, 375 and 1280 px, updates in place, cleared answers, keyboard focus and reduced motion; move to React + TypeScript + Vite"),
    ("DEV-04", "DEV", "Mobile app (React Native)", "Planned", "-", "Stage 5"),
    ("DEV-05", "DEV", "CLI", "Tested",
     "`cli/` (Java 21, no dependencies; API-key auth, https-only except localhost, slug resolution, --wait, json/table output); `MainTest`, `JsonTest`, `CliEndToEndIT`",
     "Covers orgs/projects/resources/operations/approvals/audit/usage; no service-account or policy commands yet; no installer"),
    ("DEV-06", "DEV", "SDKs", "Tested",
     "Java and TypeScript SDKs generated from the committed contract (`sdk/`); `SdkClientIT` drives the running "
     "service through both", "Publish to package registries; more languages on demand"),
    ("DEV-07", "DEV", "Infrastructure as code provider and templates", "Planned", "-", "-"),
    ("DEV-08", "DEV", "Browser IDE, Git integrations, CI/CD service, artifact registry", "Planned", "-", "-"),

    ("MKT-01", "MKT", "Marketplace (official, third-party, community, paid, free, private)", "Planned", "-", "-"),

    ("BIL-01", "BIL", "Usage metering", "Tested",
     "`src/main/java/com/asaa/cloud/metering/` append-only ledger (V6 migration: START at ACTIVE, STOP at DELETED, written in the worker's transaction; unique per resource; UPDATE refused by a trigger); `GET /api/v1/organizations/{id}/usage` (ADMIN+, window clipping, simulated lines never billable); CLI `usage get`; console Usage page (`ConsolePagesE2EIT`); `UsageMeteringIT` (mutation-checked), `MainTest`",
     "Measures resource lifetime only; size dimensions (vCPU-hours, GB-months) need real adapters; no prices (BIL-03)"),
    ("BIL-02", "BIL", "Quotas", "Tested", "`src/main/java/com/asaa/cloud/provisioning/QuotaService.java`; `ProvisioningIT` `quotasLimitWhatAnOrganizationCanCreateAndAreFreedByDeletion`, `concurrentCreatesCannotOvershootAQuota`; platform limits on organizations per person (default 5) and on stored object bytes over all organizations (default 256 MiB): `PlatformLimitsIT` (24 concurrent requests)", "Overrides are set in the database; no operator UI yet; no limit on the number of accounts, projects or audit events"),
    ("BIL-03", "BIL", "Billing and subscriptions", "Planned", "-", "Only after usage is measurable"),

    ("OBS-01", "OBS", "Health and readiness probes", "Tested", "`CloudApplicationIT` `healthIsUp`; Compose smoke workflow", "-"),
    ("OBS-02", "OBS", "Request correlation ids in responses and logs", "Implemented",
     "`src/main/java/com/asaa/cloud/web/RequestIdFilter.java`; `X-Request-Id` response header asserted in `CloudApplicationIT`; log pattern in `application.yml`", "Test that the id reaches the logs; propagate to traces"),
    ("OBS-03", "OBS", "Metrics (Prometheus) and dashboards (Grafana)", "Tested",
     "`src/main/java/com/asaa/cloud/observability/` (token-protected /actuator/prometheus, provisioning + API-key metrics); `ops/` Compose profile with Prometheus, alert rules, Grafana dashboard; `MetricsIT`, `MetricsSecurityTest`, CI `observability-smoke`; docs/OBSERVABILITY.md",
     "Local Compose stack only; alerts evaluated but not delivered (OBS-05)"),
    ("OBS-08", "OBS", "Platform service status computed from live checks, with a monitoring API", "Tested",
     "`src/main/java/com/asaa/cloud/platform/` `ServiceStatus` (Operational / Degraded / Unavailable / Configuration Required / Planned; Operational only when every check passes), `ServiceStatusService` (database, identity provider reachability, provider kind, storage backend and signing key checks), `GET /api/v1/platform/monitoring` (request counts, error rates and latency from Micrometer; operation, runtime and storage figures; unrecorded values are null); console Monitoring page and per-service status in the navigation; `ServiceStatusTest`, `PlatformServicesIT`, `PlatformOverviewControllerTest`",
     "Single instance view; no history, alerting (OBS-05) or SLOs (OBS-07)"),
    ("OBS-04", "OBS", "Distributed tracing (OpenTelemetry)", "Planned", "-", "-"),
    ("OBS-05", "OBS", "Centralized logging and alerting", "Planned", "-", "-"),
    ("OBS-06", "OBS", "Support and administration (operator console)", "Planned", "-", "-"),
    ("OBS-07", "OBS", "Service-specific SLOs", "Planned", "-", "Need a running service to measure"),

    ("SEC-01", "SEC", "Append-only audit trail of changes and denied attempts", "Tested",
     "`TenancyIsolationIT` `outsiderCannotSeeOrTouchAnotherTenantAndAttemptsAreAudited`; V10 migration: triggers refuse UPDATE, DELETE and TRUNCATE, and a SHA-256 hash chain per organization shows a changed or missing event; `GET /api/v1/organizations/{id}/audit-events/verification` (ADMIN+); `AuditIntegrityIT` (every column, first/middle/last event missing, 16 concurrent writers), `AuditMigrationIT` (upgrade from V8 with data)",
     "Audit for sign-in events (from Keycloak); the application's database role owns the tables, so the database owner can still switch the triggers off and recompute a chain, which only a chain end noted outside the database reveals"),
    ("SEC-02", "SEC", "Rate limiting per identity / per address on the API", "Tested",
     f"`{T}security/RateLimitIT.java` (mutation-checked), `RateLimiterTest`", "Shared store when the API scales out"),
    ("SEC-03", "SEC", "Input validation", "Tested", "`TenancyIsolationIT` `invalidAndDuplicateInputGetsProblemResponses`", "Per new endpoint"),
    ("SEC-04", "SEC", "Security headers (CSP, Referrer-Policy, frame denial, nosniff)", "Tested",
     "`CloudApplicationIT` `consoleIsPublicAndServedWithSecurityHeaders`, `ContentSecurityPolicyTest`", "HSTS once TLS exists"),
    ("SEC-05", "SEC", "Token validation: signature, issuer, audience, expiry; closed when unconfigured", "Tested",
     "`KeycloakIntegrationIT` (wrong audience, tampered token), `CloudApplicationIT` `anyTokenIsRejected...`", "-"),
    ("SEC-06", "SEC", "Static analysis (CodeQL) and dependency review in CI", "Implemented",
     "`.github/workflows/codeql.yml`, `.github/workflows/dependency-review.yml`, `.github/dependabot.yml`",
     "CodeQL passes on every run; dependency review fails with HTTP 403 (Dependency Graph not enabled, issue #26); neither is a required check"),
    ("SEC-07", "SEC", "Software bill of materials", "Tested", "CycloneDX SBOM built and uploaded by `ci.yml`", "-"),
    ("SEC-08", "SEC", "Container image vulnerability scanning", "Tested",
     "`.github/workflows/image-scan.yml`: Trivy scans the built image on every PR, push and weekly; fails on fixable CRITICAL/HIGH (`.trivyignore` for reviewed exceptions); report uploaded as an artifact",
     "ASAA's own image only; customer registries/images do not exist yet"),
    ("SEC-09", "SEC", "Encryption in transit (TLS)", "In development", "Hosted instance is served over HTTPS terminated by Render and Vercel; local lab is HTTP on localhost only", "TLS owned by ASAA (no platform-terminated TLS) and database TLS checks; no test"),
    ("SEC-10", "SEC", "Encryption at rest", "In development", "Database dumps are encrypted with AES-256 (`scripts/backup-crypt.sh`); the CI drill restores one and refuses a wrong key", "Envelope encryption of stored objects, platform and customer keys, disk/volume encryption; the hosted database relies on its provider's encryption"),
    ("SEC-11", "SEC", "Secrets management", "In development",
     "No secrets in code; local-only defaults via environment", "Secrets store (OpenBao, RP-4)"),
    ("SEC-12", "SEC", "Threat model", "Implemented", "`docs/THREAT-MODEL.md` (draft)", "Needs a human review to count as validated"),
    ("SEC-13", "SEC", "Security testing (DAST, penetration test)", "Planned", "-", "-"),
    ("SEC-15", "SEC", "Audit log export for SIEM ingestion and external retention", "Tested",
     "`GET /api/v1/organizations/{id}/audit-events/export` (`src/main/java/com/asaa/cloud/tenancy/AuditExportController.java`): CSV or NDJSON, oldest first, resumable `afterId` cursor with `X-Next-After-Id`, window up to 366 days, ADMIN+, CSV formula neutralisation, every export audited; `AuditExportIT` (pagination mutation-checked), `AuditExportCsvTest`",
     "Pull only: no push to a SIEM, the export does not carry the chain's hashes, no retention policy or archive (STO-04)"),
    ("SEC-14", "SEC", "Zero-trust service-to-service authentication (mTLS)", "Planned", "-", "When there is more than one service"),

    ("PLT-01", "PLT", "CI: build, unit and integration tests on every PR and push", "Tested", "`.github/workflows/ci.yml`", "-"),
    ("PLT-02", "PLT", "Local lab: app + PostgreSQL + Keycloak in Docker Compose; health, restart, persistence, safe binding", "Tested",
     "`scripts/compose-smoke.sh` via `.github/workflows/compose-smoke.yml`", "Phone LAN test (manual)"),
    ("PLT-03", "PLT", "Database migrations (Flyway) applied and validated", "Tested",
     "Every `*IT` applies all migrations (V1..V11) to an empty database; JPA `ddl-auto: validate`", "Upgrade-path test with data from an older schema"),
    ("PLT-04", "PLT", "Promotion flow new > dev > main", "Implemented", "`dev` and `main` exist; promotions via PRs #31/#32 and #34/#36; CI runs on all three branches", "Not enforced: branches unprotected, no required checks or owner-authorization gate (issue #26)"),
    ("PLT-05", "PLT", "Performance and load testing", "Planned", "-", "-"),
    ("PLT-06", "PLT", "Failure and recovery testing", "In development",
     "Compose smoke: container restart and data persistence", "Fault injection in provisioning"),
    ("PLT-07", "PLT", "Deployment to a non-local environment", "Implemented", "`render.yaml` (Render free tier, Neon free PostgreSQL, deploys `main`) and Vercel console (`src/main/resources/static/vercel.json`, `/api` proxied to Render); health and overview answered 200 when checked by hand at 2026-12-18 22:30 UTC; `ops/oracle/` edge kit (Caddy + Let's Encrypt on an Oracle Always Free VM for JARVIS and Configuration, validated by `scripts/edge-smoke.sh`)", "Oracle VM not created yet (owner step), so the edge kit has not run on Oracle; no automated deployment check; later manual checks got 502 and timeouts (free tier sleeps; not diagnosed); provisioning (`new` only) not yet promoted to `main`"),
    ("PLT-08", "PLT", "Regions, availability zones, disaster recovery", "Planned", "-", "-"),
    ("PLT-09", "PLT", "Backups with tested restore", "Tested",
     "`scripts/db-backup.sh` (encrypted custom-format dump + SHA-256 + manifest of schema version and row counts), `scripts/db-restore.sh` (checksum and full decryption check before anything is restored, refuses a non-empty target, manifest comparison, audit chain check); CI job `backup-restore-drill` (`scripts/backup-restore-drill.sh`): seed, encrypted backup, destroy the volume, restore, application starts on restored data; wrong key, tampered dump and restore-over-data refused; runbook `docs/BACKUP-AND-RESTORE.md`",
     "No schedule in this repository (the hosted database is covered by a separate daily task on the owner's laptop, not tested here); no off-site copy; restoring the hosted database to a point in time is documented but was never run"),
    ("PLT-10", "PLT", "Read-only integration with other ASAA projects", "Planned", "-", "Stage 5; no source copying"),
]

def pct(x):
    return f"{round(x * 100)}%"

def main(out):
    ids = [r[0] for r in ROWS]
    assert len(ids) == len(set(ids)), "duplicate ids"
    for r in ROWS:
        assert r[3] in CREDIT, r
    by_mod = {k: [r for r in ROWS if r[1] == k] for k, _ in MODULES}
    lines = []
    w = lines.append
    w("# ASAA Cloud — Requirements Traceability Matrix")
    w("")
    w("Every requirement from the master requirements directive, traced to code and tests on `new`. "
      "Generated by `scripts/traceability.py` from one table, so the percentages are computed, not typed: "
      "edit the table there and run `python scripts/traceability.py docs/REQUIREMENTS-TRACEABILITY.md`.")
    w("")
    w("## How status and progress are counted")
    w("")
    w("| Status | Meaning | Credit |")
    w("|---|---|---|")
    w("| Planned | Documented only | 0 |")
    w("| In development | Code exists for part of the requirement | 0.25 |")
    w("| Implemented | Code exists, but no automated test proves it | 0.5 |")
    w("| Tested | An automated test in CI proves the stated scope | 1 |")
    w("| Security validated | Tested, plus an independent security review | not reached by any row |")
    w("| Release ready | Validated on `dev` as part of a release candidate | not reached (no release candidate yet) |")
    w("| Production ready | Running in production with operations in place | not reached |")
    w("")
    w("A module's percentage is the average credit of its rows; the overall figure is the average over all rows. "
      "Each row counts equally, so a large service (for example virtual machines) weighs the same as a small one: "
      "the overall figure is a coverage indicator, not an effort estimate.")
    w("")
    total = sum(CREDIT[r[3]] for r in ROWS) / len(ROWS)
    counts = {s: sum(1 for r in ROWS if r[3] == s) for s in CREDIT}
    w("## Summary")
    w("")
    w(f"**Overall: {pct(total)}** of {len(ROWS)} requirements "
      + "(" + ", ".join(f"{n} {s.lower()}" for s, n in counts.items()) + ").")
    w("")
    for name, keys in GROUPS:
        rows = [r for r in ROWS if r[1] in keys]
        w(f"- {name}: **{pct(sum(CREDIT[r[3]] for r in rows) / len(rows))}** ({len(rows)} requirements)")
    w("")
    w("The overall figure is mostly control-plane foundation. The only customer-facing data service is small-object "
      "storage kept in the control-plane PostgreSQL; compute and networking run only in the simulator, and databases "
      "and AI do not exist yet, which is what the second figure shows.")
    w("")
    w("| Module | Requirements | Tested | Progress |")
    w("|---|---|---|---|")
    for k, title in MODULES:
        rows = by_mod[k]
        tested = sum(1 for r in rows if r[3] == "Tested")
        w(f"| {title} ({k}) | {len(rows)} | {tested} | {pct(sum(CREDIT[r[3]] for r in rows) / len(rows))} |")
    w("")
    w("## Matrix")
    for k, title in MODULES:
        w("")
        w(f"### {title} ({k})")
        w("")
        w("| ID | Requirement | Status | Evidence | Gap / next step |")
        w("|---|---|---|---|---|")
        for r in by_mod[k]:
            w(f"| {r[0]} | {r[2]} | {r[3]} | {r[4]} | {r[5]} |")
    w("")
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines))
    print(f"overall {pct(total)}", counts)
    for name, keys in GROUPS:
        rows = [r for r in ROWS if r[1] in keys]
        print(name[:30], pct(sum(CREDIT[r[3]] for r in rows) / len(rows)))
    for k, title in MODULES:
        rows = by_mod[k]
        print(k, pct(sum(CREDIT[r[3]] for r in rows) / len(rows)))

if __name__ == "__main__":
    main(sys.argv[1])
