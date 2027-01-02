# Epic Register — cloud — ASAA Cloud Platform

**Evidence review:** 2026-12-14  
**Reporting window:** 2026-12-13 Asia/Kolkata  
**Evidence branch/head:** new / bebbe9bb9ae80d0e7d47bedfe53a7a8d6a8721b3

## CLOUD-EPIC-01 — Local platform foundation

- **Objective:** Local development foundation, browser console, Spring Boot API, PostgreSQL and reproducible Compose environment.
- **State:** VERIFIED COMPLETE for the registered local-foundation acceptance scope.
- **Evidence:** CI run 49092291085, CodeQL 49092291082 and Compose smoke 49092291143 passed on the new code head.
- **Remaining:** This does not represent a production cloud service or deployed environment.

## CLOUD-EPIC-02 — Identity and access management

- **Objective:** Keycloak OIDC, authenticator-based sign-in, token audience validation, roles and membership boundaries.
- **State:** PARTIALLY COMPLETE
- **Evidence:** Implementation report and requirements matrix record tested OIDC/PKCE, Keycloak, mandatory TOTP and backend JWT validation.
- **Remaining:** Passkey login, SSO, recovery, session/device management and independent security review.

## CLOUD-EPIC-03 — Organization and tenancy control plane

- **Objective:** Organization, membership, project and role management with tenant isolation.
- **State:** PARTIALLY COMPLETE
- **Evidence:** Requirements matrix records tested organization/membership/tenant isolation modules; current CI passed.
- **Remaining:** Department/team hierarchy, resource-layer isolation, custom roles and complete owner acceptance.

## CLOUD-EPIC-04 — Audit, security and platform operations

- **Objective:** Auditability, rate limits, secure defaults, observability, backup and recovery.
- **State:** PARTIALLY COMPLETE
- **Evidence:** Rate-limit hardening PR #24, CodeQL run 49092291082 and CI/Compose smoke pass. Threat model remains draft.
- **Remaining:** Human threat-model review, production TLS, secrets store, encryption at rest, metrics/tracing/alerts and recovery operations. Dependency Review is blocked by HTTP 403.

## CLOUD-EPIC-05 — Cloud service expansion

- **Objective:** Future compute, storage, networking, platform and managed-service capabilities.
- **State:** NOT STARTED
- **Evidence:** Resource catalogue/provisioning requirements are 91.7% (5 tested, 1 in development); provider adapters are 50.0%; billing/metering/quotas are 33.3% at requirement level, but no metered service is released. Compute, storage, networking, database services, application deployment, AI infrastructure and marketplace remain 0%, so cloud service expansion remains NOT STARTED.
- **Remaining:** Keep future services behind accepted foundation and owner-approved cost/security gates.

## CLOUD-EPIC-06 — Delivery, supply chain and release

- **Objective:** CI, security scanning, dependency review, SBOM, smoke testing and controlled releases.
- **State:** PARTIALLY COMPLETE
- **Evidence:** CI 49092291085, CodeQL 49092291082 and Compose smoke 49092291143 pass; PR #28's dependency review 49158088141 fails HTTP 403.
- **Remaining:** Restore Dependency Review permission, complete branch protection, human security review and release/production operations.

## Completion rule

The normalized overall score uses the 86-row requirements matrix, not the six-epic average. Preserve the legacy credit mapping in the traceability file; the normalized score uses the common five-state mapping described in PROJECT_STATUS.md.

## Monitoring addendum — 2026-12-19 (reporting window 2026-12-18)

- Requirement matrix rollup is 86 rows / **38.1%** normalized progress (49 planned, 7 in development, 3 implemented, 27 tested). Resource catalogue/provisioning is 91.7% (5 tested, 1 in development); provider adapters are 50.0%; billing/metering/quotas are 33.3% at requirement level, but no metered cloud service is released. Compute, storage, networking, database services, application deployment, AI infrastructure and marketplace remain 0%; CLOUD-EPIC-05 stays NOT STARTED at service-release scope.
- Current main/new CI, CodeQL and Compose evidence passes; Dependency Review HTTP 403, branch governance and Render API runtime remain open.

## Documentation sync — 2026-12-19

The matrix has 95 rows; normalized progress is 37.6% (see EPIC_STATUS.md). The Render backend of the hosted preview exists and runs `main`; see PROJECT_STATUS.md.

## Organization-wide scope and evidence sync — 2027-01-02

Latest main evidence head observed: e6bb2f69. PRs #108, #109, #110 and #111 were merged into `new` later that day; issue #77 remains open for dependency approval/policy findings. Provider production readiness is not inferred.

Review date: 2027-01-02. Open pull requests remain proposed work until merged and verified. Epic state, completion and release readiness remain evidence-gated.
