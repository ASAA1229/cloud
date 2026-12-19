# ASAA Cloud — Live Implementation Report

Last updated: 2026-12-19, documentation sync against `new` at `c02d01e` (after PRs #35 and #37; PR #38 is open and not counted).
This report is the authoritative record of progress. Percentages come from [REQUIREMENTS-TRACEABILITY.md](REQUIREMENTS-TRACEABILITY.md), which credits only work that exists in code and, for full credit, is proven by an automated test in CI. Planned work earns nothing.

## 1. Headline

| Measure | Value |
|---|---|
| Overall, all 95 requirements | **34%** |
| Control-plane foundation (identity, tenancy, authorization, security, delivery) | **40%** |
| Cloud services and business (provisioning, compute, storage, network, databases, AI, marketplace, billing) | **24%** (resource control plane and quotas only; no real service) |
| Current stage | Stage 1 remainder open; Stage 2 resource control plane in development |
| Release readiness | **Not release ready.** `dev` and `main` exist, but no release candidate has been validated and branch protection is not enforced. |
| Production readiness | **Not production ready.** A free-tier hosted preview of `main` exists (Render + Neon, Vercel console, Auth0 development tenant), with no backups, monitoring or operations. |

ASAA Cloud today is a secured control-plane foundation plus a resource control plane: sign-in, organizations, projects, roles, audit, rate limits, and resources with asynchronous, idempotent, quota-limited operations. The only provider is a local simulator that creates no infrastructure; every simulated resource is labelled `simulated: true`. No compute, storage or network service exists.

## 2. Status ladder

| Stage of a requirement | Count |
|---|---|
| Planned | 54 |
| In development | 8 |
| Implemented (code, no automated proof) | 5 |
| Tested (automated proof in CI) | 28 |
| Security validated (independent review) | 0 |
| Release ready | 0 |
| Production ready | 0 |

## 3. Module completion

| Module | Progress | State |
|---|---|---|
| Identity and access management | 41% | OIDC + PKCE sign-in, mandatory TOTP, hardened realm, token validation tested; OIDC endpoints configurable for non-Keycloak providers. Service accounts and API keys with console UI (IAM-10). Passkey login, SSO, recovery, sessions open |
| Customer and organization management | 50% | Organizations and memberships tested. Customer categories, profile, rename/close open |
| Tenant, hierarchy and project management | 56% | Organization > Project > Resource with tested API-layer isolation. Department and team levels, resource-layer isolation open |
| Authorization (RBAC) | 33% | Four predefined roles, deny by default, tested. Custom roles and fine-grained permissions open |
| Resource catalogue and provisioning | 88% | Catalogue, lifecycle, async operations (retries, timeouts, cancellation), idempotency, validation and audit tested. Policy checks and approvals in open PR #38 |
| Infrastructure provider adapters | 50% | Adapter interface with discovery and the simulated local provider tested. No real (KVM/libvirt or third-party) adapter |
| Billing, metering and quotas | 33% | Quotas tested. Metering and billing not started |
| Security and audit | 54% | Audit, rate limits, validation, headers, SBOM tested; CodeQL green; dependency review blocked (HTTP 403); hosted preview on platform-terminated HTTPS; threat model drafted. Encryption at rest, secrets store, image scanning, DAST open |
| Monitoring and operations | 21% | Health probes tested, request ids implemented. Metrics, tracing, logging, alerting, SLOs open |
| Developer platform and clients | 16% | REST API v1 with RFC 9457 errors tested; vanilla-JS console with projects and resources. OpenAPI, React console, CLI, SDKs, IaC, mobile open |
| Platform engineering and resilience | 42% | CI, Compose lab, migrations tested; `new` > `dev` > `main` promotion and a free-tier hosted preview exist but are not enforced or monitored. Load tests, DR, backups open |
| Compute, storage, networking, databases, apps, AI | 0% | Stages 3-4 and later |
| Marketplace | 0% | Later |

## 4. CI status

| Workflow | Latest on `new` | Notes |
|---|---|---|
| ASAA Cloud CI (build, unit, integration, SBOM) | Passing | Includes Keycloak and real-browser tests, and the provisioning ITs |
| Compose smoke | Passing | |
| CodeQL | Passing | |
| Dependency review | **Failing on every PR (HTTP 403)** | The repository's Dependency Graph is not enabled; this is a permission failure, not a vulnerability result (issue #26) |

Branches `new`, `dev` and `main` are all unprotected; no check is required before merge. Per-run evidence is recorded in [PROJECT_STATUS.md](PROJECT_STATUS.md).

## 5. Completed and verified

- Spring Boot 4.2 / Java 21 modular monolith, Maven Wrapper with pinned checksum, CycloneDX SBOM.
- PostgreSQL with Flyway migrations V1 (identity, tenancy, audit), V2 (provisioning), V3 (operations, quotas) and schema validation.
- OIDC resource server: signature, issuer, audience and expiry checks; closed when no provider is configured; endpoints configurable for providers such as Auth0.
- Keycloak realm as code: registration, mandatory TOTP, password policy, brute-force lockout, 5-minute tokens, PKCE-only console client.
- Console sign-in (authorization code + PKCE), tokens in memory only, silent resume, end-session sign-out; projects and resources workspace.
- Organizations, projects, memberships, four roles, last-owner protection, tenant isolation (outsiders get 404).
- Append-only audit log including denied attempts.
- RFC 9457 errors, request ids, input validation.
- Security headers: CSP without inline script, no referrer, frame denial, nosniff.
- API rate limiting per identity / per address, with 429 and Retry-After.
- Local lab in Docker Compose with automated health, binding, restart and persistence checks.
- Resource catalogue, provider adapter interface with discovery, simulated local provider (labelled), lifecycle state machine, `Idempotency-Key` on create (PR #35).
- Asynchronous operations: background worker with `SKIP LOCKED` claims, leases, per-call timeout, overall deadline, retry backoff, cancellation and reclaim; per-organization quotas safe under concurrent creates (PR #37).

## 6. Pending work

### Development
1. Policy checks and approvals for provisioning (RES-06): PR #38, open.
2. Departments and teams under organizations; role scope per level (TEN-01, RBAC-03).
3. Permission catalogue and custom roles (RBAC-02).
4. OpenAPI contract published by the API, with contract tests (DEV-02).
5. Operator UI for quota overrides and an operator dashboard for jobs and resources.
6. First real provider adapter (PRV-03, Stage 3; needs an approved host).
7. Password recovery (needs SMTP), session/device management, passkey login, enterprise SSO.
8. React + TypeScript + Vite console replacing the vanilla-JS one.
9. Platform overview endpoint still returns a static service list (identity shown as `planned`); make it reflect what exists.

### Testing
1. Contract tests from the OpenAPI document.
2. Migration upgrade-path test with data from an older schema (every IT today migrates an empty database).
3. Request-id-in-logs test (OBS-02).
4. Load test baseline for the API now that Stage 2 endpoints exist.
5. Automated check of the hosted preview (health and sign-in configuration).

### DevOps
1. Branch protection on `new`, `dev`, `main` with required checks: CI, Compose smoke, CodeQL, dependency review (issue #26, maintainers).
2. Enable the Dependency Graph so dependency review can run (issue #26).
3. Promote the Stage 2 work from `new` to `dev` and `main` through the normal gates.
4. Container image scanning in CI.
5. Pin third-party GitHub Actions to commit SHAs.
6. Oracle Cloud edge for JARVIS and Configuration: the kit is in `ops/oracle/` (Caddy with Let's Encrypt on sslip.io host names, bootstrap, deploy scripts; CI job `edge-smoke`). Waiting for the owner to create the Always Free VM (`ops/oracle/README.md`); it has not run on Oracle yet.

## 7. Security gaps

| Gap | Severity now | Why it is acceptable today | Must close before |
|---|---|---|---|
| No ASAA-owned TLS (SEC-09) | Medium | The local lab is bound to localhost; the hosted preview uses HTTPS terminated by Render and Vercel | Any environment ASAA operates itself |
| No encryption at rest under ASAA control (SEC-10) | Medium | Development and preview data only | Any real customer data |
| No secrets store (SEC-11) | Medium | Local-development credentials in Compose; hosted secrets live in the Render dashboard, not in the repository | Before more than one operator manages the hosted environment |
| No image scanning (SEC-08) | Medium | Base images are pinned official images | Release candidate |
| Scans not required checks; dependency review blocked (SEC-06) | Medium | CodeQL is green; dependency review fails with HTTP 403 | Next promotion to `dev` |
| Threat model not independently reviewed (SEC-12) | Medium | Draft exists | Stage 1 completion |
| Rate limits per instance (SEC-02) | Low | Single instance | Running more than one API instance |
| Unenforced promotion (PLT-04) | Medium | Promotions so far went through PRs with green CI | Before the next promotion |
| Threat model does not cover provisioning or the hosted preview | Medium | The only provider is simulated | Before a real provider adapter |
| No DAST or penetration test (SEC-13) | Medium | Only a free-tier preview is exposed, with no customer data | Public release |

## 8. Blockers and risks

| Item | Type | Impact | Action |
|---|---|---|---|
| Branch protection and Dependency Graph (issue #26) | Blocker for release readiness | Merges are not gated; dependency review cannot run | Maintainers enable both |
| No infrastructure host | Blocker for Stage 3 | Real compute and storage cannot be built or tested | Approve a Linux host with KVM (no purchase made) |
| SMTP server | Blocker for password recovery | Users who lose a password need admin help | Approve a mail service or a self-hosted relay |
| Docker on the lead developer's Windows machine does not start containers | Risk | Keycloak and browser tests run only in CI; other ITs run locally against a throwaway PostgreSQL via `ASAA_TEST_DATABASE_URL` | Restart Docker Desktop; CI remains the gate |
| Free-tier hosted preview | Risk | Sleeps after 15 idle minutes; no backups or monitoring | Treat as a preview only |
| `./mvnw` in Git Bash on Windows fails the checksum | Risk | Without `unzip`, the wrapper downloads the `.tar.gz`, whose hash differs from the pinned `.zip` hash | Use `mvnw.cmd`, or install `unzip` for Git Bash |
| Occasional Maven download failure in CI | Risk | Spurious red builds | Re-run; cache is enabled |
| Scope vs capacity | Risk | The full vision is many years of work | Keep stages small, verified and honest |

## 9. Next implementation priorities

In order, each a separate pull request into `new`:

1. **Finish Stage 2:** land policy checks and approvals (PR #38), then an operator view of operations and quota overrides.
2. **Stage 1 increment 5: hierarchy and permissions.** Departments and teams, permission-based roles, custom roles per organization, role assignment at organization, department, team or project scope, with isolation and escalation tests and a migration upgrade test.
3. **OpenAPI contract.** Generated document checked into CI, with contract tests; the base for the CLI and SDKs.
4. Extend the threat model to provisioning and the hosted preview.
5. Close the Stage 1 remainder: password recovery once SMTP is approved, session management, passkey login.
