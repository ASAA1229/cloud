# ASAA Cloud — Threat Model (Stage 1 control plane)

Status: **draft, awaiting human review.** Written against the code on `new` plus the rate-limit change. It covers what exists today; re-run it whenever a new trust boundary appears (first provider adapter, first non-local deployment, mobile app).

Method: STRIDE per component. Each threat has the mitigation in place, the evidence for it, and what is still open. "Open" items are tracked in [IMPLEMENTATION-REPORT.md](IMPLEMENTATION-REPORT.md) under security gaps.

## 1. What exists

```
 Browser (console, static JS) ──HTTPS later / HTTP on localhost now──► ASAA Cloud API (Spring Boot)
        │                                                                 │  JDBC
        │ authorization code + PKCE                                       ▼
        └───────────────► Keycloak (realm asaa-cloud) ◄── JWKS ──   PostgreSQL (app data, audit)
                                  │
                                  ▼
                           PostgreSQL (Keycloak data)
```

All of it runs in Docker Compose on one developer machine. Ports are published on `127.0.0.1` only; LAN exposure of the app is an explicit opt-in (`ASAA_CLOUD_BIND_ADDRESS=0.0.0.0`), and Keycloak is never exposed beyond localhost.

## 2. Assets

| Asset | Why it matters |
|---|---|
| User credentials and MFA secrets | Held only by Keycloak; the API never sees passwords |
| Access and refresh tokens | Bearer credentials for the API |
| Tenant data (organizations, memberships, projects) | Cross-tenant leakage is the most damaging failure for a cloud provider |
| Audit log | Evidence of who did what; must not be altered or silently skipped |
| Signing keys (Keycloak realm keys) | Anyone holding them can mint tokens |
| Build pipeline and dependencies | A compromised dependency or workflow runs with repository permissions |

## 3. Trust boundaries

1. Browser ↔ API (untrusted client input, bearer tokens)
2. Browser ↔ Keycloak (login, MFA, redirects)
3. API ↔ Keycloak (key retrieval; the API trusts tokens only from the configured issuer)
4. API ↔ PostgreSQL (application credentials)
5. Host network ↔ Compose services (port publishing)
6. GitHub ↔ repository (CI workflows, third-party actions, dependencies)

## 4. Threats

| # | STRIDE | Threat | Mitigation in place | Evidence | Open |
|---|---|---|---|---|---|
| T1 | Spoofing | Forged or tampered access token | Signature, issuer, audience and expiry validated; no issuer configured = every token rejected | `KeycloakIntegrationIT` (tampered token, wrong audience), `CloudApplicationIT` `anyTokenIsRejectedWhenNoIdentityProviderIsConfigured` | - |
| T2 | Spoofing | Token issued for another application replayed against the API | Audience must contain `asaa-cloud-api` | `KeycloakIntegrationIT` `tokenWithoutApiAudienceIsRejected` | - |
| T3 | Spoofing | Authorization code interception or login CSRF in the console | PKCE S256, `state` and `nonce` checked, public client with no password or implicit grant | `ConsoleSignInE2EIT`; realm client settings | - |
| T4 | Spoofing | Password guessing / credential stuffing | Keycloak brute-force lockout, password policy (length 12, history, not username/email), mandatory TOTP | `KeycloakIntegrationIT` `realmImportsWithMandatoryMfaAndHardenedSettings` | Breached-password screening; passkey login |
| T5 | Tampering | Changing another tenant's data by guessing ids | Every lookup scoped by organization and membership; non-members get 404 | `TenancyIsolationIT` (mutation-checked) | Row-level security in PostgreSQL as a second barrier |
| T6 | Tampering | Privilege escalation inside a tenant (member makes self owner, last owner removed) | Role hierarchy enforced server-side; only OWNER grants OWNER; last owner cannot be demoted (409) | `TenancyIsolationIT` `rolesLimitWhatMembersCanDo` | Custom roles will need the same tests |
| T7 | Tampering | Malformed or oversized input | Bean validation on request bodies, slug patterns enforced in DB checks, RFC 9457 errors without internals | `TenancyIsolationIT` `invalidAndDuplicateInputGetsProblemResponses` | Explicit request size limit at a reverse proxy |
| T8 | Repudiation | User denies a change, or denied attempts go unnoticed | Append-only audit events for changes and denials, written in their own transaction so a failed request is still recorded | `TenancyIsolationIT` `outsiderCannotSeeOrTouchAnotherTenantAndAttemptsAreAudited` | Sign-in events live only in Keycloak; audit retention and tamper evidence (hash chain) |
| T9 | Information disclosure | Tokens stolen from browser storage by injected script | Tokens kept in memory only; strict CSP (`script-src 'self'`, no inline script, no eval); `Referrer-Policy: no-referrer` keeps the code out of referrers | `ConsoleSignInE2EIT` (no token in storage, no CSP violations), `ContentSecurityPolicyTest` | Fonts from Google are the one third-party origin; self-host them with the React console |
| T10 | Information disclosure | Existence of other tenants revealed by 403 vs 404 | Outsiders always get 404 | `TenancyIsolationIT` | - |
| T11 | Information disclosure | Actuator or error pages leaking configuration | Only health and info exposed; everything else needs a token and is not exposed (404 with a token) | `CloudApplicationIT` `sensitiveActuatorEndpointsAreNotExposed`; Compose smoke | - |
| T12 | Information disclosure | Traffic sniffed on the network | Services published on localhost only by default | Compose smoke (binding checks) | **TLS before any non-local exposure** (SEC-09) |
| T13 | Information disclosure | Secrets committed to the repository | Only local-development defaults in Compose; production secrets never in the repo | Review of `docker-compose.yml`, `application.yml` | Secret scanning in CI; secrets store (RP-4) |
| T14 | Denial of service | Request flood against the API | Per-identity and per-address token buckets on `/api/**`; bounded memory; 429 with Retry-After | `RateLimitIT` (mutation-checked), `RateLimiterTest` | Limits are per instance; Keycloak endpoints rely on Keycloak's own protections; a reverse proxy should add connection limits |
| T15 | Denial of service | Expensive queries (unbounded lists) | Audit list has a capped `limit` | `TenancyController` | Pagination on all list endpoints as data grows |
| T16 | Elevation of privilege | Unauthenticated access to protected endpoints | Deny by default; only console files, overview, console config and health are public | `CloudApplicationIT` `tenancyApiRequiresBearerToken`, `TenancyIsolationIT` `requestsWithoutTokenAreRejected` | - |
| T17 | Elevation of privilege | Malicious or vulnerable dependency | Versions pinned, Maven Wrapper checksum pinned, SBOM per build, CodeQL, dependency review (high/critical and disallowed licences), Dependabot | `ci.yml`, `codeql.yml`, `dependency-review.yml`, `dependabot.yml` | Make these required checks; image scanning; pin third-party actions by commit SHA |
| T18 | Elevation of privilege | Compromised CI workflow writing to the repository | Workflows run with `contents: read` (CodeQL adds `security-events: write` only) | Workflow files | Branch protection and required reviews on `new`, `dev`, `main` (repository settings, maintainers) |

## 5. Not yet in scope

These have no attack surface yet, because the features do not exist: real provider adapters and hypervisor access, customer workloads, object storage, tenant networks, billing data, mobile devices, and multi-instance deployment. Each will add boundaries and must extend this document before it ships.

Added since this draft and **not yet modelled here** (2026-12-19): the provisioning API with its background operation worker and the simulated local provider (PRs #35, #37), and the free-tier hosted preview of `main` (Render API with Neon PostgreSQL, Vercel console proxying `/api`, Auth0 development tenant). They need their own rows before a real provider adapter ships.

## 6. Review

| Date | Reviewer | Result |
|---|---|---|
| 2026-12-13 | Drafted by the implementation team | Awaiting review by a maintainer not involved in writing the code |
