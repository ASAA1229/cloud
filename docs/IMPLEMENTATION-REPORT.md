# ASAA Cloud — Live Implementation Report

Last updated: 2026-12-13, with the Stage 1 security-hardening change (branch `fix-stage1-security-hardening`).
This report is the authoritative record of progress. Percentages come from [REQUIREMENTS-TRACEABILITY.md](REQUIREMENTS-TRACEABILITY.md), which credits only work that exists in code and, for full credit, is proven by an automated test in CI. Planned work earns nothing.

## 1. Headline

| Measure | Value |
|---|---|
| Overall, all 95 requirements | **24%** |
| Control-plane foundation (identity, tenancy, authorization, security, delivery) | **38%** |
| Cloud services and business (provisioning, compute, storage, network, databases, AI, marketplace, billing) | **0%** |
| Current stage | Stage 1, secure control-plane foundation: in development |
| Release readiness | **Not release ready.** No `dev` branch, so no release candidate exists. |
| Production readiness | **Not production ready.** No production environment, TLS, backups or operations. |

ASAA Cloud today is a secured control-plane foundation: sign-in, organizations, projects, roles, audit and the local lab. It provisions nothing yet, and no simulated service is presented as real.

## 2. Status ladder

| Stage of a requirement | Count |
|---|---|
| Planned | 66 |
| In development | 6 |
| Implemented (code, no automated proof) | 3 |
| Tested (automated proof in CI) | 20 |
| Security validated (independent review) | 0 |
| Release ready | 0 |
| Production ready | 0 |

## 3. Module completion

| Module | Progress | State |
|---|---|---|
| Identity and access management | 41% | OIDC + PKCE sign-in, mandatory TOTP, hardened realm, token validation tested. Passkey login, SSO, recovery, sessions, service accounts open |
| Customer and organization management | 50% | Organizations and memberships tested. Customer categories, profile, rename/close open |
| Tenant, hierarchy and project management | 56% | Organization > Project with tested API-layer isolation. Department and team levels, resource-layer isolation open |
| Authorization (RBAC) | 33% | Four predefined roles, deny by default, tested. Custom roles and fine-grained permissions open |
| Security and audit | 52% | Audit, rate limits, validation, headers, SBOM tested; CodeQL and dependency review configured; threat model drafted. TLS, encryption at rest, secrets store, image scanning, DAST open |
| Monitoring and operations | 21% | Health probes tested, request ids implemented. Metrics, tracing, logging, alerting, SLOs open |
| Developer platform and clients | 16% | REST API v1 with RFC 9457 errors tested; vanilla-JS console. OpenAPI, React console, CLI, SDKs, IaC, mobile open |
| Platform engineering and resilience | 32% | CI, Compose lab, migrations tested. `dev` branch, load tests, deployment, DR, backups open |
| Resource provisioning, provider adapters | 0% | Stage 2 |
| Compute, storage, networking, databases, apps, AI | 0% | Stages 3-4 and later |
| Marketplace, billing and metering | 0% | Stage 6 and later |

## 4. CI status

| Workflow | Latest on `new` | Notes |
|---|---|---|
| ASAA Cloud CI (build, unit, integration, SBOM) | Passed on `c4f98cc` | Includes Keycloak and real-browser tests |
| Compose smoke | **Failed on `c4f98cc`** | The smoke script still expected `/actuator/env` to return 404; deny-by-default security correctly returns 401 without a token. Fixed in `fix-stage1-security-hardening` |
| CodeQL, dependency review | Not yet run | Added in `fix-stage1-security-hardening` |

Tests in the security-hardening change, run locally on 2026-12-13 (Windows, PostgreSQL 19 instead of Docker):

| Result | Count | Detail |
|---|---|---|
| Unit tests passed | 13 of 13 | |
| Integration tests passed | 16 of 21 | |
| Integration tests skipped | 5 of 21 | `KeycloakIntegrationIT` (4) and `ConsoleSignInE2EIT` (1) need Docker, which does not start containers on this machine. They run in CI |
| Failed | 0 | |
| Mutation check | Passed | Unwiring the rate-limit filter makes `RateLimitIT` fail (2 of 3 tests) |

The CI results for that change are recorded in its pull request.

## 5. Completed and verified

- Spring Boot 4.2 / Java 21 modular monolith, Maven Wrapper with pinned checksum, CycloneDX SBOM.
- PostgreSQL with Flyway migrations and schema validation.
- OIDC resource server: signature, issuer, audience and expiry checks; closed when no provider is configured.
- Keycloak realm as code: registration, mandatory TOTP, password policy, brute-force lockout, 5-minute tokens, PKCE-only console client.
- Console sign-in (authorization code + PKCE), tokens in memory only, silent resume, end-session sign-out.
- Organizations, projects, memberships, four roles, last-owner protection, tenant isolation (outsiders get 404).
- Append-only audit log including denied attempts.
- RFC 9457 errors, request ids, input validation.
- Security headers: CSP without inline script, no referrer, frame denial, nosniff.
- API rate limiting per identity / per address, with 429 and Retry-After (this change).
- Local lab in Docker Compose with automated health, binding, restart and persistence checks.

## 6. Pending work

### Development
1. Departments and teams under organizations; role scope per level (TEN-01, RBAC-03).
2. Permission catalogue and custom roles (RBAC-02).
3. OpenAPI contract published by the API, with contract tests (DEV-02).
4. Stage 2 resource control plane: resource model, lifecycle state machine, asynchronous operations with idempotency keys, retries, cancellation, quotas, audit (RES-01..06).
5. Provider adapter interface and a local development adapter labelled as simulated (PRV-01, PRV-02).
6. Password recovery (needs SMTP), session/device management, passkey login, enterprise SSO.
7. React + TypeScript + Vite console replacing the vanilla-JS one.

### Testing
1. Contract tests from the OpenAPI document.
2. Migration upgrade-path test once a second migration exists.
3. Provisioning lifecycle, failure and recovery tests (Stage 2).
4. Load test baseline for the API once Stage 2 endpoints exist.
5. Request-id propagation test (OBS-02).

### DevOps
1. Create the `dev` branch from `main` so `new` → `dev` → `main` promotion is possible (maintainers).
2. Branch protection on `new`, `dev`, `main` with required checks: CI, Compose smoke, CodeQL, dependency review.
3. Container image scanning in CI.
4. Pin third-party GitHub Actions to commit SHAs.

## 7. Security gaps

| Gap | Severity now | Why it is acceptable today | Must close before |
|---|---|---|---|
| No TLS (SEC-09) | High once exposed | Everything is bound to localhost | Any non-local exposure |
| No encryption at rest (SEC-10) | Medium | Development data only | Any real customer data |
| No secrets store (SEC-11) | Medium | Only local-development credentials exist | First shared environment |
| No image scanning (SEC-08) | Medium | Base images are pinned official images | Release candidate |
| Scans not required checks (SEC-06) | Medium | They are new; first runs must be green | Next promotion to `dev` |
| Threat model not independently reviewed (SEC-12) | Medium | Draft exists | Stage 1 completion |
| Rate limits per instance (SEC-02) | Low | Single instance | Running more than one API instance |
| No DAST or penetration test (SEC-13) | Medium | No exposed environment | Public release |

## 8. Blockers and risks

| Item | Type | Impact | Action |
|---|---|---|---|
| `dev` branch missing | Blocker | Nothing can be promoted; release readiness cannot be reached | Maintainers create `dev` from `main` |
| No infrastructure host | Blocker for Stage 3 | Real compute and storage cannot be built or tested | Approve a Linux host with KVM (no purchase made) |
| SMTP server | Blocker for password recovery | Users who lose a password need admin help | Approve a mail service or a self-hosted relay |
| Docker on the lead developer's Windows machine does not start containers | Risk | Keycloak and browser tests run only in CI | Restart Docker Desktop; CI remains the gate |
| `./mvnw` in Git Bash on Windows fails the checksum | Risk | Without `unzip`, the wrapper downloads the `.tar.gz`, whose hash differs from the pinned `.zip` hash | Use `mvnw.cmd`, or install `unzip` for Git Bash |
| Occasional Maven download failure in CI | Risk | Spurious red builds | Re-run; cache is enabled |
| Scope vs capacity | Risk | The full vision is many years of work | Keep stages small, verified and honest |

## 9. Next implementation priorities

In order, each a separate pull request into `new`:

1. **Stage 1 increment 5: hierarchy and permissions.** Departments and teams, permission-based roles (predefined roles become permission sets, custom roles per organization), role assignment at organization, department, team or project scope. Acceptance: isolation and escalation tests for every level; audit for every change; migration V2 with an upgrade test.
2. **OpenAPI contract.** Generated document checked into CI, with contract tests; this is the base for the CLI and SDKs.
3. **Stage 2: resource control plane.** Resource records, lifecycle states (`PENDING → PROVISIONING → ACTIVE → UPDATING → DELETING → DELETED`, plus `FAILED`), operations as asynchronous jobs with idempotency keys, retries, timeouts and cancellation, a provider adapter interface, and a local development adapter whose resources are clearly marked as simulated.
4. Close the Stage 1 remainder: password recovery once SMTP is approved, session management, passkey login.
