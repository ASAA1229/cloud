# Pending Work Register — cloud — ASAA Cloud Platform

**Review date:** 2026-12-14  
**Reporting window:** 2026-12-13 Asia/Kolkata  
**Evidence head:** new / bebbe9bb9ae80d0e7d47bedfe53a7a8d6a8721b3

| ID | Priority | Area | Pending work | State | Evidence / acceptance required |
|---|---|---|---|---|---|
| CLOUD-PW-01 | Critical | Branch governance | Owner/admin to review strict protection for fix, test, new, dev and main; require PR review/status checks and prevent force push/deletion. | BLOCKED | Issue #26 open; all five branch protected flags false; no repository rulesets present. Current heads new/dev/main: 56b7922b/ef96a76d/6767c02e. No settings changed by monitor. |
| CLOUD-PW-02 | Critical | Dependency review | Restore GitHub Dependency Graph/Dependency Review API access and rerun on active PRs. | BLOCKED | PR #38 run 50397366898 and previous-day runs 50360771395/50360775768 fail HTTP 403 Forbidden; this is an API permission failure, not a vulnerability result. |
| CLOUD-PW-03 | High | Security | Obtain human review of the Stage 1 threat model and complete production TLS, secrets, encryption and security review. | PARTIALLY COMPLETE | CodeQL 49092291082 passes; docs/THREAT-MODEL.md remains draft awaiting human review. |
| CLOUD-PW-04 | High | Operations | Implement/verify metrics, tracing, structured logs, alerting, SLOs, backup/restore and incident response. | PARTIALLY COMPLETE | Local health/Compose checks pass; production operations are not evidenced. |
| CLOUD-PW-05 | High | Documentation | Reconcile ARCHITECTURE and IMPLEMENTATION-REPORT with current OIDC/tenant tests and existing dev/main branches. | BLOCKED | IMPLEMENTATION-REPORT says dev does not exist; current dev is ef96a76d and main is 6767c02e. Architecture still labels implemented identity/tenant functions as future. |
| CLOUD-PW-06 | High | Tenancy | Complete department/team hierarchy, resource-layer isolation and custom-role tests. | PARTIALLY COMPLETE | Existing organization/membership/tenant tests pass; remaining requirements open. |
| CLOUD-PW-07 | Future | Resource control plane | Complete resource catalogue, lifecycle state machine, idempotent async jobs and provider adapters only after foundation acceptance. | PARTIALLY COMPLETE | RES catalogue/provisioning requirements are 91.7% (5 tested, 1 in development); provider adapters are 50.0%; lifecycle/provider acceptance remains open and no service is provisioned. |
| CLOUD-PW-08 | Future | Cloud services | Keep compute, object storage, networking, managed database services, application deployment, AI infrastructure and marketplace at NOT STARTED until owner-approved cost/security gates. | NOT STARTED | These service modules remain 0%; billing/metering/quotas have 33.3% requirement credit but no metered service is released. |
| CLOUD-PW-09 | Medium | CI supply chain | Preserve SBOM/CodeQL/Compose evidence and resolve Dependency Review permissions. | PARTIALLY COMPLETE | Main CI/CodeQL/Compose runs 50395278098/50395278056/50395278439 and new runs 50397423050/50397423006/50397423034 pass; PR #38 Dependency Review run 50397366898 fails HTTP 403. |
| CLOUD-PW-10 | Medium | Release | Define release candidate, rollback and owner approval after security/operations gates pass. | NOT STARTED | No GitHub release tag or deployment recorded. |
| CLOUD-PW-11 | Medium | Jenkins | Verify Jenkins execution only when authoritative pipeline evidence is available. | NOT VERIFIED | No connected Jenkins evidence. |
| CLOUD-PW-12 | High | Vercel/Render API integration | Verify the cloud-dashboard production API rewrite and backend health/OIDC configuration. | NOT VERIFIED | Vercel production `dpl_HRzD61ox3mUiL3Ha25G1iw1ue9FD` READY; `/api` rewrites to `asaa-cloud.onrender.com`; Render blueprint says service is not created until owner connects; runtime health not verified. |
| CLOUD-PW-13 | Critical | Promotion control | Enforce owner authorization and required checks on all standard branch promotions. | BLOCKED | All five branches unprotected; no rulesets/Organization-gates workflow; PRs #31/#32/#34/#36 have no owner-authorization label and merged despite Dependency Review HTTP 403. |

## Cost and scope controls

No paid infrastructure, external cloud services or paid subscriptions were activated. The platform remains a local foundation project. Do not treat future infrastructure as an active blocker; do not spend without explicit owner approval.


## Monitoring addendum — 2026-12-15

- **Critical — Dependency Review:** PR #28 run 49158088141, PR #29 run 49339141621 and current-day PR #30 run 49382121395 all fail with GitHub Dependency Review API HTTP 403. Treat this as missing API permission, not a clean or vulnerable dependency result; owner/admin access is required before rerunning.
- **Critical — branch governance:** issue #26 remains open. All five standard branches (`fix`, `test`, `new`, `dev`, `main`) currently report `protected=false`; detailed rules/review enforcement remain NOT VERIFIED. Do not change settings from this monitor.
- PR #28 mobile console change passed CI 49158087742, CodeQL 49158087566 and Compose smoke 49158087645. PR #29 Vercel config passed CI 49339141455, CodeQL 49339141493 and Compose smoke 49339141275. Both remain open.
- Current-day PR #30 free Render blueprint passed CI 49382121380, CodeQL 49382121298 and Compose smoke 49382121412; Dependency Review remains blocked by 403. No service was provisioned and no spend authorized.
- Human threat-model review, production TLS/secrets/observability/recovery, tenant isolation and all future compute/storage/network/database/AI services remain open or NOT STARTED.

## Monitoring addendum — 2026-12-16

- **Critical — Dependency Review access:** PR #30 run 49382121395 failed with GitHub Dependency Review API HTTP 403 at 01:43 IST. CI 49382121380, CodeQL 49382121298 and Compose smoke 49382121412 passed. This is an API permission failure, not a dependency vulnerability verdict; owner/admin access is required before rerunning.
- **Critical — branch governance:** issue #26 remains open. All five standard branches (`fix`, `test`, `new`, `dev`, `main`) still report `protected=false`; detailed review/status-check rules are NOT VERIFIED. Do not change settings from this monitor.
- **PR #30 free-tier blueprint:** remains open. The blueprint is configuration only; no Render service was provisioned and no spend was authorized.
- Documentation-head CI 49450225471, CodeQL 49450225525 and Compose smoke 49450225462 passed. Human threat-model review, production TLS/secrets/encryption, observability, backup/DR, tenant isolation and all future compute/storage/network/database/AI services remain open or NOT STARTED.


## Monitoring addendum — 2026-12-19 (reporting window 2026-12-18)

- **CLOUD-PW-01 — Branch governance remains BLOCKED:** issue #26 open; `fix`, `test`, `new`, `dev`, `main` all report `protected=false`; no repository rulesets are present. Current new/dev/main heads are `56b7922b`/`ef96a76d`/`6767c02e`. No settings were changed.
- **CLOUD-PW-02 — Dependency Review remains BLOCKED:** PR #38 run 50397366898 and previous-day runs 50360771395/50360775768 return HTTP 403 Forbidden. This is an API permission failure, not a vulnerability verdict.
- **CLOUD-PW-05 — Documentation remains BLOCKED:** `dev` exists at `ef96a76d` and `main` at `6767c02e`; the implementation report still says dev does not exist and architecture still labels implemented identity/tenant work as future.
- **CLOUD-PW-07 — Resource control plane is PARTIALLY COMPLETE at requirement level:** RES catalogue/provisioning is 91.7% (5 tested, 1 in development); provider adapters are 50.0%. Lifecycle/provider acceptance is still open; no service is provisioned.
- **CLOUD-PW-08 — Cloud services remain NOT STARTED:** compute, object storage, networking, managed database services, application deployment, AI infrastructure and marketplace remain 0%; billing/metering/quotas have 33.3% requirement credit but no metered service is released. Keep all implementation behind explicit cost/security gates.
- **CLOUD-PW-09 — CI supply chain:** current main CI #90/run 50395278098, CodeQL #74/run 50395278056 and Compose #79/run 50395278439 pass; current new CI #93/run 50397423050, CodeQL #77/run 50397423006 and Compose #82/run 50397423034 pass. PR #38 Dependency Review #32/run 50397366898 still fails HTTP 403.
- **CLOUD-PW-12 — Vercel/Render API integration (High, NOT VERIFIED):** cloud-dashboard production `dpl_HRzD61ox3mUiL3Ha25G1iw1ue9FD` READY; source `vercel.json` rewrites `/api` to `asaa-cloud.onrender.com`, but `render.yaml` says the service is not created until the owner connects the repo. Verify backend health/OIDC configuration; do not provision it from this monitor.
- **CLOUD-PW-13 — Promotion control (Critical, BLOCKED):** all five branches are unprotected, cloud has no Organization-gates workflow/rulesets, and PRs #31/#32/#34/#36 currently have no owner-authorization label. Dependency Review failures did not prevent merges. Require owner/admin enforcement and review before future promotions.


## Documentation sync — 2026-12-19

- **CLOUD-PW-05 (Documentation):** addressed by branch `fix-docs-sync`. IMPLEMENTATION-REPORT no longer says `dev` is missing, ARCHITECTURE describes the identity, tenancy and provisioning packages that exist, and the requirements matrix was regenerated. It closes when that PR merges.
- **CLOUD-PW-07 (Resource control plane):** catalogue, lifecycle, async operations, idempotency and quotas are on `new` (PRs #35, #37), with the simulated provider only. Policy checks and approvals are PR #38 (open). None of it is on `dev` or `main` yet.
- **CLOUD-PW-12 (Vercel/Render API integration):** the Render service does exist. The hosted API at `asaa-cloud.onrender.com` exists: `/actuator/health` returned `UP` and `/api/v1/platform/overview` returned 200 at 2026-12-18 22:30 UTC, and `/api/v1/platform/console-config` names an Auth0 development tenant as issuer. It runs `main`, which does not contain the provisioning work. Later checks at 2026-12-19 07:45-07:50 UTC got 502 and then timed out, so it is not reliably available (free-tier instances sleep, and nothing has been diagnosed). No automated check watches it.
- **Progress figure:** The generated matrix (`scripts/traceability.py`) has **95** rows, not 86. After this sync it records 54 planned, 8 in development, 5 implemented and 28 tested. With the common mapping (Planned=0, In development=0.50, Implemented=0.75, Tested=1.00): (54 × 0 + 8 × 0.50 + 5 × 0.75 + 28 × 1.00) / 95 = **37.6%**. Before this sync the matrix gave 57/7/3/28, which is 35.5% normalized, so the 38.1%/86-row figure in the 2026-12-19 monitoring addenda came from a miscount. The matrix's own credit mapping gives 34% overall.
