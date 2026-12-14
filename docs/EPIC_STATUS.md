# Epic Status — cloud — ASAA Cloud Platform

**Review date:** 2026-12-14  
**Reporting window:** 2026-12-13 Asia/Kolkata  
**Evidence head:** new / bebbe9bb9ae80d0e7d47bedfe53a7a8d6a8721b3

| Epic | State | Evidence / next acceptance |
|---|---|---|
| CLOUD-EPIC-01 — Local platform foundation | VERIFIED COMPLETE | CI 49092291085, CodeQL 49092291082 and Compose smoke 49092291143 pass on new. |
| CLOUD-EPIC-02 — Identity and access management | PARTIALLY COMPLETE | OIDC/PKCE/TOTP/JWT test evidence exists; passkey, SSO, recovery and session management remain. |
| CLOUD-EPIC-03 — Organization and tenancy control plane | PARTIALLY COMPLETE | Organization/membership/tenant isolation tests exist; hierarchy and resource-layer isolation remain. |
| CLOUD-EPIC-04 — Audit, security and platform operations | PARTIALLY COMPLETE | Rate-limit hardening and CodeQL pass; threat model is draft, Dependency Review 403 and production operations open. |
| CLOUD-EPIC-05 — Cloud service expansion | NOT STARTED | Compute, storage, networking, managed databases, AI services, marketplace and billing remain at 0%. |
| CLOUD-EPIC-06 — Delivery, supply chain and release | PARTIALLY COMPLETE | CI/CodeQL/Compose pass; current PR #28 Dependency Review run 49158088141 fails HTTP 403; no release. |

## Normalized requirement progress

The overall 26.6% is computed from 95 requirement rows: 66 NOT STARTED, 6 PARTIALLY COMPLETE, 3 IMPLEMENTED BUT NOT VERIFIED and 20 VERIFIED COMPLETE. The old traceability figure 24% uses a different legacy credit mapping and remains preserved in that source file.
