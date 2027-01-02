# cloud — ASAA Cloud Platform — Project Status

**Review date:** 2026-12-14  
**Reporting window:** 2026-12-13 00:00–23:59 Asia/Kolkata  
**Working branch:** new  
**Code evidence head before this documentation update:** bebbe9bb9ae80d0e7d47bedfe53a7a8d6a8721b3

## Testing status — 2026-12-30

This is the current status. Older sections below are kept as history. Results come from the organization-wide test audit of 2026-12-29, the releases of 2026-12-30 and the CI runs named here. Feature counts come from [CAPABILITY-REGISTER.md](CAPABILITY-REGISTER.md); they were not recounted on 2026-12-29.

| Measure | Result |
|---|---|
| Release on `main` | `7196fe27` (2026-12-30); later commits change documentation only |
| Live on | API on Render, console on Vercel |
| Automated tests | In CI on the release: API 69 unit and 103 integration tests passed, command-line client 14 passed; 0 failed, 0 skipped |
| Coverage | Lines 95%, branches 84% (measured on 2026-12-29, before the newest features) |
| CI | CI 52717706803, CodeQL 52717706508, Compose smoke 52717706463, Image scan 52717706479: all passed |
| Features | 21 of 74 capabilities verified: 25 control-plane, 3 simulated, 3 prototype, 43 not built, 0 on real infrastructure |

### Finalised

On `main`, covered by checks, and confirmed working where it runs.

- Release `7196fe27`: the API answers ready and the live console loads without errors at 1280 and 375 px.
- Console pages and computed service statuses on the live site.
- The sign-in button opens the Auth0 login page, and the owner has signed in (2026-12-29).
- API health on the live service.
- Code-scanning alerts: 3 closed as false alarms, none open.
- Branch protection on `new`, `dev` and `main`.

### Implemented and tested

On `main` with passing automated tests. Not yet confirmed by use on the live system.

- Identity, tenancy, policy, audit export and the provisioning engine.
- Inviting people by email with a role. The person accepts or declines after signing in with that verified email; an invitation expires after seven days. The console sends no email itself.
- Renaming organizations and projects, and protection of the last owner when two changes arrive together.
- Console improvements, released 2026-12-30: own projects first, a Usage page without prices, a form for access policies, plain wording, ids and checksums under "Details", and an environment label that says "Hosted preview" on Render. Compute and networking stay marked as simulated. Leaving Compute or Networking before it had loaded could blank the next page; fixed.
- Times shown in the browser's time zone.
- Backup and restore drill in CI, with an encrypted dump and a wrong key (encryption on branch `fix-data-protection`).
- Storage provider: tests stop the placeholder from ever claiming to be ready.
- Base images pinned by digest; image scan passes.

### Implemented, testing pending

- Organizations, projects, roles, invitations and resources while signed in to the hosted console. Invitations also need the identity provider to mark the email as verified, which has not been checked there. The same workflows were walked through locally in a real browser on 2026-12-29 with an Auth0-like test sign-in (`ConsoleFirstRunE2EIT` keeps the first-run part in CI); the workflows have not been repeated on the hosted system.
- Load tests of the hosted system. Locally, 10 parallel clients for 40 seconds (eight reads, one write, rate limit off, PostgreSQL on the same laptop) gave about 1,180 requests per second, p95 17 ms and no server errors. This says nothing about the free hosted tier.
- Human review of the threat model.
- A production rollback and restore.

### Not implemented or not complete

- Real compute, networking and external object storage. Compute and networking are simulated; the S3 provider refuses every request.
- Managed databases, AI infrastructure and most marketplace capabilities.

## Purpose and constraints

cloud is a long-term ASAA platform project. Current work is limited to a local control-plane foundation and security readiness. Do not activate paid infrastructure or services, provision external resources or increase spend. No paid infrastructure was activated in this reporting window.

## Progress

**Current requirements progress: 47%** across 97 registered requirements (41 tested, 5 implemented, 10 in development, 41 planned), from [IMPLEMENTATION-REPORT.md](IMPLEMENTATION-REPORT.md) on 2026-12-30. The calculation and the component table below are from 2026-12-14 and are kept as history.

The existing requirements traceability matrix records 49 planned, 7 in development, 3 implemented and 27 tested. For this report, the common evidence states map as follows: planned → NOT STARTED (0); in development → PARTIALLY COMPLETE (0.50); implemented → IMPLEMENTED BUT NOT VERIFIED (0.75); tested → VERIFIED COMPLETE (1.00).

Calculation: (49 × 0 + 7 × 0.50 + 3 × 0.75 + 27 × 1.00) / 86 = 38.1%. The traceability file's legacy credit mapping remains preserved. No requirement is counted as security-validated, release-ready or production-ready.

## Component status

| Module | Progress | State |
|---|---:|---|
| Identity and access management | 45.5% | PARTIALLY COMPLETE |
| Customer and organization management | 50.0% | PARTIALLY COMPLETE |
| Tenant, hierarchy and project management | 62.5% | PARTIALLY COMPLETE |
| Authorization / RBAC | 33.3% | PARTIALLY COMPLETE |
| Resource catalogue and provisioning | 91.7% | PARTIALLY COMPLETE |
| Infrastructure provider adapters | 50.0% | PARTIALLY COMPLETE |
| Compute | 0.0% | NOT STARTED |
| Storage | 0.0% | NOT STARTED |
| Networking | 0.0% | NOT STARTED |
| Database services | 0.0% | NOT STARTED |
| Application deployment | 0.0% | NOT STARTED |
| AI infrastructure | 0.0% | NOT STARTED |
| Developer platform and clients | 18.8% | PARTIALLY COMPLETE |
| Marketplace | 0.0% | NOT STARTED |
| Billing, metering and quotas | 33.3% | PARTIALLY COMPLETE |
| Monitoring, observability and operations | 25.0% | PARTIALLY COMPLETE |
| Security and audit | 57.1% | PARTIALLY COMPLETE |
| Platform engineering, delivery and resilience | 35.0% | PARTIALLY COMPLETE |

## Epic rollup

- CLOUD-EPIC-01 Local platform foundation: VERIFIED COMPLETE for the local foundation CI scope.
- CLOUD-EPIC-02 Identity/access management: PARTIALLY COMPLETE.
- CLOUD-EPIC-03 Organization/tenancy control plane: PARTIALLY COMPLETE.
- CLOUD-EPIC-04 Audit/security/platform operations: PARTIALLY COMPLETE.
- CLOUD-EPIC-05 Cloud service expansion: NOT STARTED.
- CLOUD-EPIC-06 Delivery/supply chain/release: PARTIALLY COMPLETE.

## Previous-day activity — 13 December

- GitHub activity: 36 commits on new; 22 merged PRs (#4–#7, #9–#25 and #27).
- PR #24 merged rate-limit hardening that stops echoing request paths in 429 problem details; merge commit 0d87d77058775bdbc01b7b66ce4f88a5dabf4418.
- PR #25 advanced the branch through the owner-controlled promotion path; no action was taken by this monitor.
- PR #27 merged ecosystem registry/service-manifest integration; merge commit bebbe9bb9ae80d0e7d47bedfe53a7a8d6a8721b3 at 14:52:46 IST.
- Seven dependency-update PRs #15–#21 were merged in the reporting window.
- Open issue #26 was created at 13:38 IST to request strict branch protection and Dependency Graph/Dependency Review access.
- Current PR #28 was opened after the reporting window at 01:42 IST on 14 December and remains open.

## CI and security evidence

On the new code head bebbe9bb9ae80d0e7d47bedfe53a7a8d6a8721b3:
- ASAA Cloud CI run 49092291085 — PASS; tests, package and SBOM artifact.
- CodeQL run 49092291082 — PASS for Java/Kotlin and JavaScript/TypeScript.
- Compose smoke run 49092291143 — PASS.

Current open PR #28:
- CI run 49158087742 — PASS.
- CodeQL run 49158087566 — PASS.
- Compose smoke run 49158087645 — PASS.
- Dependency Review run 49158088141 — FAIL with HTTP 403 Forbidden from GitHub's Dependency Review API. This is an API/permission failure; it is not evidence of a vulnerable dependency result.

Reporting-window Actions query returned 138 runs across two pages: 114 success and 24 failure. Failures include repeated Dependency Review 403s and earlier Compose-smoke baseline failures. The current new-head CI/CodeQL/Compose jobs pass.

## Current-state snapshot

- Repository: public, unarchived; default branch main.
- Standard branches present: fix, test, new, dev, main.
- Branch heads at code-evidence snapshot before this documentation-only update: main dbad9a6ccf66b8ec756dfa5ce3a5aee7bf9e6b88; dev c18f87c277f8ec4dacbeac698ae25170520a7b31; new bebbe9bb9ae80d0e7d47bedfe53a7a8d6a8721b3; fix and test both 96a11b0994d8080bcf32925d898f9de2ec0cd4d5.
- All five standard branch protected flags are false. Strict branch protection, required reviews and status-check rules are NOT VERIFIED; issue #26 remains open.
- Open issue: #26. Open PR: #28. GitHub releases: none.
- Threat model remains draft awaiting human review.
- Dependency Review dashboard/action access is blocked by HTTP 403; no conclusion about vulnerability counts can be drawn from that failure.
- Jenkins execution: NOT VERIFIED; no connected Jenkins evidence.
- No deployment, production infrastructure or release recorded.

## Documentation consistency risks

- docs/IMPLEMENTATION-REPORT.md says no dev branch exists, but dev currently exists at c18f87c277f8ec4dacbeac698ae25170520a7b31.
- docs/ARCHITECTURE.md describes identity and tenant management as future, while the implementation report and CI evidence describe tested OIDC/Keycloak and tenant-control-plane functionality.
- Reconcile these documents against current code and acceptance evidence without overstating cloud-service availability.

## Highest-impact remaining work

1. Owner/admin action for issue #26: strict branch protection/rules and Dependency Graph/Dependency Review permission; do not change settings from this monitor.
2. Resolve Dependency Review 403 and obtain a successful PR security review.
3. Obtain human review of the threat model; complete production TLS, secrets, backup/restore, metrics, tracing, alerting and incident response.
4. Reconcile implementation/architecture/branch documentation.
5. Keep Stage 2 resource control plane and all compute/storage/network/database/AI services NOT STARTED until the foundation is accepted.

No paid infrastructure or service was activated. Owner-controlled branch promotion is not a blocker. No merge, promotion, deployment, setting change or implementation change was performed by this monitoring update.

## Monitoring addendum — 2026-12-15

**Previous-day window:** 2026-12-14 00:00–23:59 Asia/Kolkata. PR #28 (`fix-console-mobile-ui` → `new`) added the mobile-first console overview in commit `a8fac173c4a2d1fb2ce0a236a1912a3de3909d9b` at 01:42 IST. CI 49158087742, CodeQL 49158087566 and Compose smoke 49158087645 passed; Dependency Review 49158088141 failed with GitHub API HTTP 403. PR #29 (`fix-vercel-config` → `new`) added static dashboard security headers in commit `11520c43cd7a8a674ab307af1de9bedf744b8f48` at 22:16 IST. CI 49339141455, CodeQL 49339141493 and Compose smoke 49339141275 passed; Dependency Review 49339141621 again failed HTTP 403. No merge or issue closure occurred; issue #26 remains open.

**Current-state snapshot (2026-12-15 08:17 IST):** PR #30 (`fix-render-blueprint` → `new`) is a current-day free-tier blueprint change, head `d3b892ae7bdaa5ed600227cc7ff6130e93d3ae06`; CI 49382121380, CodeQL 49382121298 and Compose smoke 49382121412 passed, while Dependency Review 49382121395 failed HTTP 403. No paid infrastructure was provisioned. Overall normalized requirements progress remains 26.6% (95 requirements); no service expansion is marked complete.

## Monitoring addendum — 2026-12-16

**Reporting window:** 2026-12-15 00:00–23:59 Asia/Kolkata. PR #30 was opened at 01:43 IST from `fix-render-blueprint`, commit `d3b892ae7bdaa5ed600227cc7ff6130e93d3ae06`, adding a free-tier Render blueprint for the API/console. CI run 49382121380, CodeQL 49382121298 and Compose smoke 49382121412 passed between 01:43 and 01:45 IST. Dependency Review run 49382121395 failed with GitHub API HTTP 403; this is a permission failure, not a clean or vulnerable dependency result. No service was provisioned.

Four documentation-only commits advanced `new` to `58c89b1eaef9e6ab201988fc5c4b6d9d8903ff8f`; comparison confirms only the four authoritative Markdown tracking files changed. Documentation-head CI 49450225471, CodeQL 49450225525 and Compose smoke 49450225462 passed at 08:21–08:24 IST. No issue update or merge occurred. Issue #26 remains open; all five standard branches still report `protected=false`. The normalized 26.6% progress and six cloud-epic states remain unchanged.

**Current-state snapshot (2026-12-16 08:50 IST):** PRs #28, #29 and #30 remain open; issue #26 remains open. No GitHub release or deployment is recorded. No paid infrastructure or external service was activated; cloud-service expansion remains NOT STARTED.

## Monitoring addendum — 2026-12-19 (reporting window 2026-12-18)

- Previous-day activity: PR #31 (`new → dev`) and #32 (`dev → main`) opened at 23:58 IST; no commit, merge, issue change or release occurred within 2026-12-18. CI #76/#77 (runs 50360771430/50360776052), CodeQL #60/#61 (runs 50360771433/50360775808) and Compose smoke #65/#66 (runs 50360771405/50360776007) passed on the new/dev heads. Dependency Review #23/#24 (runs 50360771395/50360775768) failed HTTP 403; these results finalized after midnight. PRs #31/#32 merged at 00:46 IST on 2026-12-19, outside the window, without owner-authorization labels.
- Current snapshot: main head `6767c02e` CI #90 / run 50395278098, CodeQL #74 / run 50395278056 and Compose smoke #79 / run 50395278439 passed at 03:18–03:20 IST. New head `56b7922b` (multi-cloud benchmark/capability backlog documentation, 03:31 IST) CI #93 / run 50397423050, CodeQL #77 / run 50397423006 and Compose smoke #82 / run 50397423034 passed. PR #38 remains open: CI #92 / run 50397366985, CodeQL #76 / run 50397366919 and Compose #81 / run 50397366886 passed, but Dependency Review #32 / run 50397366898 failed HTTP 403. Issues #26 (branch governance) and #39 remain open; #39 was created after the reporting window.
- Vercel cloud-dashboard production deployment `dpl_HRzD61ox3mUiL3Ha25G1iw1ue9FD` is READY on main at 03:18 IST; preview `dpl_6UXWyskBzRDMKF3f3CHbYQgsBEqY` is READY on new at 03:31 IST. The static console rewrites `/api` to `asaa-cloud.onrender.com`; the Render blueprint says no service is created until the owner connects it, so API/runtime health is NOT VERIFIED.
- The authoritative matrix has 86 requirements and normalized progress is recalculated to **38.1%** (49 NOT STARTED, 7 PARTIALLY COMPLETE, 3 IMPLEMENTED BUT NOT VERIFIED, 27 VERIFIED COMPLETE). All five standard branches remain unprotected; promotion PRs #31/#32/#34/#36 have empty labels, and cloud has no Organization-gates workflow/rulesets. No paid infrastructure/service was activated.

## Documentation sync — 2026-12-19

Branch `fix-docs-sync`. The documentation was checked against the code on `new` at `c02d01e`.

- The generated matrix (`scripts/traceability.py`) has **95** rows, not 86. After this sync it records 54 planned, 8 in development, 5 implemented and 28 tested. With the common mapping (Planned=0, In development=0.50, Implemented=0.75, Tested=1.00): (54 × 0 + 8 × 0.50 + 5 × 0.75 + 28 × 1.00) / 95 = **37.6%**. Before this sync the matrix gave 57/7/3/28, which is 35.5% normalized, so the 38.1%/86-row figure in the 2026-12-19 monitoring addenda came from a miscount. The matrix's own credit mapping gives 34% overall.
- Module figures from the matrix: IAM 41%, ORG 50%, TEN 56%, RBAC 33%, RES 88%, PRV 50%, BIL 33%, DEV 16%, OBS 21%, SEC 54%, PLT 42%; compute, storage, networking, databases, apps, AI and marketplace 0%.
- Changed rows: PLT-04 promotion flow (Planned → Implemented: `dev`/`main` exist, PRs #31/#32/#34/#36, not enforced); PLT-07 non-local deployment (Planned → Implemented: Render/Vercel free-tier preview, no automated check); SEC-09 TLS (Planned → In development: HTTPS terminated by Render/Vercel only). Evidence or gaps were updated for TEN-01, RES-06, DEV-03, OBS-02, SEC-06 and PLT-03.
- The hosted API at `asaa-cloud.onrender.com` exists: `/actuator/health` returned `UP` and `/api/v1/platform/overview` returned 200 at 2026-12-18 22:30 UTC, and `/api/v1/platform/console-config` names an Auth0 development tenant as issuer. It runs `main`, which does not contain the provisioning work. Later checks at 2026-12-19 07:45-07:50 UTC got 502 and then timed out, so it is not reliably available (free-tier instances sleep, and nothing has been diagnosed). No automated check watches it.
- README, ARCHITECTURE, ROADMAP, TECHNOLOGY-STACK, IMPLEMENTATION-REPORT, THREAT-MODEL (unmodelled items listed) and MASTER-BASELINE (dated superseded notes; RP-3 closed) were brought in line with the code. PR #38 (policies and approvals) is open and is not counted.

## Organization-wide documentation sync — 2027-01-02
**Repository:** `ASAA1229/cloud`  
**Default branch:** `main`  
**Latest observed main commit:** `e6bb2f69` (latest commit date 2026-12-30).  
**Review basis:** GitHub default-branch commit history, open pull requests and open issues queried 2027-01-02.

- PR #109 — Maven minor/patch dependency updates; merged into `new` on 2027-01-02, after this review.
- PR #108 — Oracle capacity retry and false-alarm fixes; merged into `new` on 2027-01-02, after this review. So were #110 and #111.
- Issue #77 — dependency approval and policy-gate findings remain open. Keep unapproved dependencies and unresolved policy findings as blockers; do not infer production provider readiness from the Oracle adapter work.

**Status interpretation:** Open pull requests are proposed work, not merged implementation. No epic state, completion score or release state is upgraded by this sync alone. Preserve existing feature and test evidence; re-evaluate each epic only when its acceptance criteria have new merged and verified evidence.
