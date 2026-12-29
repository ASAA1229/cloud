# ASAA Cloud — Full Platform Roadmap

This roadmap describes the intended destination and the sequence for building it. A roadmap item is not complete merely because it is documented. Mark implementation complete only after code, tests, and operational evidence exist.

## Stage 0 — Application foundation
- [x] Repository-specific working branch and initial console shell
- [x] Spring Boot application and versioned read-only overview endpoint
- [x] PostgreSQL Compose service definition
- [x] Initial API test and GitHub Actions workflow definition
- [x] Initial architecture and local lab documentation
- [x] Run Maven verification and resolve any failures (`./mvnw verify` in `ci.yml` on every PR and push)
- [x] Validate Compose startup, health, restart and persistence (`scripts/compose-smoke.sh`, run by the Compose smoke workflow on every PR and push)
- [ ] Verify laptop LAN access safely
  - [x] Automated: localhost-only by default, not reachable on the host's network address; reachable only with `ASAA_CLOUD_BIND_ADDRESS=0.0.0.0`; returns to localhost afterwards (Compose smoke workflow)
  - [ ] Manual: phone on the same private Wi-Fi opens the console; firewall rule limited to the Private profile; override removed afterwards

## Stage 1 — Secure control-plane foundation
- Identity provider / OIDC integration and secure sessions
- User registration/invitation, login, logout, password recovery
- MFA support, recovery flows, session/device management
- Organizations, tenants, projects and membership
- RBAC with deny-by-default authorization
- Tenant-scoped data access and isolation tests
- Audit log for privileged and security-sensitive actions
- Flyway migrations, validation, API error model, rate limits
- Security tests and threat model review

Progress (increment 1: tenancy foundation; tests listed are in `src/test`):
- Done: API is an OIDC resource server (any standard provider; deny by default; issuer, signature, expiry and audience checked; no provider configured = all tokens rejected)
- Done: organizations, projects, memberships with OWNER/ADMIN/MEMBER/VIEWER roles; server-side tenant scoping (outsiders get 404, insufficient role 403); isolation tests (`TenancyIsolationIT`)
- Done: append-only audit log of changes and denied attempts, readable by ADMIN+
- Done: Flyway migrations, request validation, RFC 9457 problem-detail error model, request ids
- Done (increment 2): Keycloak 26.8.2 chosen (RP-3) and added to the Compose lab with its own database; realm `asaa-cloud` as code with self-registration, mandatory TOTP setup for every new user, optional WebAuthn/passkeys, password policy, brute-force lockout, 5-minute access tokens; console client is public with PKCE S256 and no password grant; tokens carry the `asaa-cloud-api` audience. Verified against a real Keycloak (`KeycloakIntegrationIT`)
- Done (increment 3): console sign-in with authorization code + PKCE (state and nonce checked, tokens only in memory, refresh before expiry, silent resume after reload, end-session sign-out); signed-in users see and create organizations; Content Security Policy and `Referrer-Policy: no-referrer` on all responses. Verified in a real browser against real Keycloak (`ConsoleSignInE2EIT`)
- Done (increment 4): API rate limits per signed-in identity and per address, 429 with Retry-After (`RateLimitIT`); CodeQL, dependency review and Dependabot in CI; threat model drafted (`docs/THREAT-MODEL.md`); requirements traceability matrix and live implementation report (`docs/REQUIREMENTS-TRACEABILITY.md`, `docs/IMPLEMENTATION-REPORT.md`)
- Next (increment 5): departments and teams (Organization > Department > Team > Project), permission-based and custom roles scoped to each level
- Open: password recovery (needs an SMTP server), session/device management UI, passkey login, enterprise SSO, independent review of the threat model; the console moves to React + TypeScript later per TECHNOLOGY-STACK.md, keeping the same flow

## Stage 2 — Resource control plane
- Resource catalogue and typed resource metadata
- Create/read/update/delete lifecycle state machine
- Asynchronous jobs, idempotency keys, retries and cancellation
- Quotas, policy checks, approvals and activity history
- Provider/driver interfaces and capability discovery
- Operator dashboard for job and resource status

Progress (on `new`; tests listed are in `src/test`):
- Done (PR #35): resource catalogue with typed settings, provider adapter interface with capability discovery (`GET /api/v1/providers`, `GET /api/v1/resource-types`), a local provider that is **simulated** (creates no infrastructure; resources show `simulated: true`), lifecycle state machine, `Idempotency-Key` on create, role checks, tenant isolation and audit (`ProvisioningIT`, `ResourceStateTest`, `ResourceCatalogTest`); console projects and resources workspace
- Done (PR #37): asynchronous operations run by a background worker with retries and backoff, per-call timeout, overall deadline, cancellation and reclaim of operations whose worker died (`OperationWorkerIT`, `RetryPolicyTest`); per-organization quotas, safe under concurrent creates (`ProvisioningIT`)
- In review (PR #38, not merged): policy checks and approvals
- Open: operator dashboard, operator UI for quota overrides, activity history beyond per-resource operations, a real provider adapter (Stage 3)
- Not yet promoted: Stage 2 work is on `new` only; `dev` and `main` do not have it

## Stage 3 — First usable cloud services
- Compute prototype using a local Linux/KVM-capable host or an approved adapter
- Instance images, lifecycle, console access, network attachment
- Object storage with bucket/object APIs and S3 compatibility evaluation
- Snapshots and backup/restore for supported resources
- Resource usage and quota reporting
- Integration and failure-recovery tests

## Stage 4 — Network and platform services
- Virtual networks, subnets, routing and firewall policy
- DNS and load-balancing integrations
- Container/application deployment service
- Developer APIs, SDK foundations, CLI and infrastructure templates
- Secrets and configuration service
- Central metrics, logs, traces and alerting

## Stage 5 — Mobile and project integrations
- React Native Android client and debug APK
- Secure device login, MFA, notifications and resource status
- Configurable development API endpoint and remote HTTPS endpoint
- Read-only integration with ASAA project repositories and CI
- Project dashboards without source-code copying or unapproved writes

## Stage 6 — Operations and service maturity
- Usage metering and cost allocation
- Subscription/billing model only after service usage is measurable
- Multi-node scheduling and capacity management
- High availability, disaster recovery, backup verification
- Vulnerability management, incident response, security review
- Load, soak, chaos and restore testing
- Production deployment and release gates

## Long-term service catalogue

Compute, object/block/file storage, networking, DNS, identity, container/application hosting, managed databases, backup/disaster recovery, monitoring, developer tools, CDN/edge, AI/ML/GPU services, security services, and SaaS integrations.

## Promotion and release discipline

Cloud changes follow the repository's staged branch flow: `new` → `dev` → `main` (all three branches exist; promotions so far: PRs #31/#32 and #34/#36). Do not skip promotion stages. Branch protection and required checks are not enforced yet (issue #26). Run required CI and review the changes at each stage. No release is production-ready without passing security, functional, reliability, backup/restore, and operational checks.
