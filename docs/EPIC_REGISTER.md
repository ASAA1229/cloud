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
- **Evidence:** Requirements matrix records all resource provisioning, compute, storage, networking, database, app, AI, marketplace and billing modules at 0%.
- **Remaining:** Keep future services behind accepted foundation and owner-approved cost/security gates.

## CLOUD-EPIC-06 — Delivery, supply chain and release

- **Objective:** CI, security scanning, dependency review, SBOM, smoke testing and controlled releases.
- **State:** PARTIALLY COMPLETE
- **Evidence:** CI 49092291085, CodeQL 49092291082 and Compose smoke 49092291143 pass; PR #28's dependency review 49158088141 fails HTTP 403.
- **Remaining:** Restore Dependency Review permission, complete branch protection, human security review and release/production operations.

## Completion rule

The normalized overall score uses the 95-row requirements matrix, not the six-epic average. Preserve the legacy 24% calculation in the traceability file; the normalized score uses the common five-state mapping described in PROJECT_STATUS.md.
