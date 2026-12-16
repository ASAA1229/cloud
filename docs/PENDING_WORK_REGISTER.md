# Pending Work Register — cloud — ASAA Cloud Platform

**Review date:** 2026-12-14  
**Reporting window:** 2026-12-13 Asia/Kolkata  
**Evidence head:** new / bebbe9bb9ae80d0e7d47bedfe53a7a8d6a8721b3

| ID | Priority | Area | Pending work | State | Evidence / acceptance required |
|---|---|---|---|---|---|
| CLOUD-PW-01 | Critical | Branch governance | Owner/admin to review strict protection for fix, test, new, dev and main; require PR review/status checks and prevent force push/deletion. | BLOCKED | Issue #26 open; all five branch protected flags false. No settings changed by monitor. |
| CLOUD-PW-02 | Critical | Dependency review | Restore GitHub Dependency Graph/Dependency Review API access and rerun on PR #28. | BLOCKED | PR #28 run 49158088141 fails HTTP 403 Forbidden; this is an API permission failure, not a vulnerability result. |
| CLOUD-PW-03 | High | Security | Obtain human review of the Stage 1 threat model and complete production TLS, secrets, encryption and security review. | PARTIALLY COMPLETE | CodeQL 49092291082 passes; docs/THREAT-MODEL.md remains draft awaiting human review. |
| CLOUD-PW-04 | High | Operations | Implement/verify metrics, tracing, structured logs, alerting, SLOs, backup/restore and incident response. | PARTIALLY COMPLETE | Local health/Compose checks pass; production operations are not evidenced. |
| CLOUD-PW-05 | High | Documentation | Reconcile ARCHITECTURE and IMPLEMENTATION-REPORT with current OIDC/tenant tests and existing dev branch. | BLOCKED | IMPLEMENTATION-REPORT says dev does not exist; current dev is c18f87c277f8ec4dacbeac698ae25170520a7b31. Architecture still labels implemented identity/tenant functions as future. |
| CLOUD-PW-06 | High | Tenancy | Complete department/team hierarchy, resource-layer isolation and custom-role tests. | PARTIALLY COMPLETE | Existing organization/membership/tenant tests pass; remaining requirements open. |
| CLOUD-PW-07 | Future | Resource control plane | Define and implement resource catalogue, lifecycle state machine, idempotent async jobs and provider adapters only after foundation acceptance. | NOT STARTED | Stage 2 roadmap work. |
| CLOUD-PW-08 | Future | Cloud services | Keep compute, object storage, network, database services, AI infrastructure, marketplace and billing at NOT STARTED until owner-approved cost/security gates. | NOT STARTED | Requirements matrix currently records these modules at 0%. |
| CLOUD-PW-09 | Medium | CI supply chain | Preserve SBOM/CodeQL/Compose evidence and resolve Dependency Review permissions. | PARTIALLY COMPLETE | Runs 49092291085, 49092291082, 49092291143 pass; PR #28 dependency review fails. |
| CLOUD-PW-10 | Medium | Release | Define release candidate, rollback and owner approval after security/operations gates pass. | NOT STARTED | No GitHub release tag or deployment recorded. |
| CLOUD-PW-11 | Medium | Jenkins | Verify Jenkins execution only when authoritative pipeline evidence is available. | NOT VERIFIED | No connected Jenkins evidence. |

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
