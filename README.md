# ASAA Cloud

ASAA Cloud is an independently developed cloud platform intended to grow from a local control-plane foundation into a multi-service cloud. This repository is its single source of truth.

## Current application

A responsive browser console and a Java 21 / Spring Boot 4.2 API (modular monolith). It covers Stage 1 (sign-in, organizations, projects, roles, audit, rate limits) and the first part of Stage 2: a resource catalogue, a resource lifecycle with asynchronous operations (retries, timeouts, cancellation), idempotency keys and quotas. By default compute and networking run on a **local simulator that creates no real infrastructure**; every resource it owns is marked `simulated: true`. An Oracle Cloud provider for real, Always Free machines and networks is included but switched off, and has not been verified against a real Oracle account yet ([setup guide](docs/ORACLE-PROVIDER.md)). PostgreSQL (Flyway migrations V1..V11) and Docker Compose provide the local development foundation.

A free-tier hosted copy of `main` is deployed on Render (API, with a free Neon PostgreSQL) behind a Vercel-hosted console, signing in through a free Auth0 development tenant. It is a preview, not a production service: free-tier instances sleep when idle and availability is not monitored.

### Run on the laptop

Requirements: JDK 21+ and Docker Engine with Compose. Maven is not needed: use the Maven Wrapper (`./mvnw`, or `mvnw.cmd` on Windows), pinned to Maven 3.9.16 with a verified checksum.

```bash
cp .env.example .env
# Set POSTGRES_PASSWORD, KEYCLOAK_DB_PASSWORD and KEYCLOAK_ADMIN_PASSWORD
# to three unique local-only values before starting the stack.
docker compose up --build
```

On Windows PowerShell, copy the template with `Copy-Item .env.example .env`, then set the same three values in `.env`. The `.env` file is ignored by Git. No shared/default database or administrator password is provided.

Open http://localhost:8080. API: `/api/v1/platform/overview`. Health: `/actuator/health`.

### Validate the Compose stack

```bash
bash scripts/compose-smoke.sh
```

Checks startup, health, restart, persistence and port binding (localhost by default, LAN only on opt-in). It uses its own Compose project and port 18080, never touches your normal stack or its data, and cleans up after itself. CI runs it on every PR.

### Sign-in (Keycloak, local lab)

`docker compose up --build` also starts Keycloak 26.8.2 at http://localhost:8081 (always localhost-only) with the `asaa-cloud` realm from `identity/keycloak/realm/`. The API trusts only tokens from that realm with the `asaa-cloud-api` audience.

- Admin console: http://localhost:8081/admin (user `admin` by default; set `KEYCLOAK_ADMIN_USER` / `KEYCLOAK_ADMIN_PASSWORD` in your local `.env`, which Git ignores. A non-empty unique administrator password is required; no default password is supplied).
- Self-registration is on. Every new user must set up an authenticator app (TOTP) at first login; passkeys (WebAuthn) can be added. Password reset by email needs an SMTP server and is off for now.
- The realm file is imported only when the realm does not exist yet. To re-import after changing it, remove the `keycloak-postgres-data` volume.
- In the console (http://localhost:8080) choose **Sign in**, register or log in on the Keycloak page (first login asks you to set up an authenticator app), and you return signed in with your organizations listed. Tokens are kept only in the page's memory; a reload resumes your Keycloak session without a password.
- Phone/LAN preview: sign-in only works on the laptop itself, because tokens name `localhost` as issuer, Keycloak stays localhost-only, and browsers allow the PKCE crypto API only on `localhost` or HTTPS.

### API (Stages 1-2, in progress)

Public: the console, `GET /api/v1/platform/overview`, `GET /api/v1/platform/console-config`, `GET /.well-known/asaa-service`, `/actuator/health`, `/actuator/info`. The generated OpenAPI document (`/v3/api-docs`) is off by default, so the hosted preview does not publish it; the reviewed contract is `contracts/asaa-cloud-api/v1/openapi.json`, and `ASAA_CLOUD_API_DOCS_ENABLED=true` serves it locally. There is no Swagger UI. The app listens on `PORT` when set (Render), otherwise 8080. Everything else needs a bearer token from the OIDC provider set in `ASAA_CLOUD_OIDC_ISSUER_URI` (audience `ASAA_CLOUD_OIDC_AUDIENCE`, default `asaa-cloud-api`). With no provider configured, every token is rejected. For providers that do not use the Keycloak URL layout (for example Auth0), set `ASAA_CLOUD_OIDC_AUTHORIZATION_ENDPOINT`, `ASAA_CLOUD_OIDC_TOKEN_ENDPOINT` and `ASAA_CLOUD_OIDC_END_SESSION_ENDPOINT`; `ASAA_CLOUD_CONSOLE_CLIENT_ID` sets the console's public client.

| Endpoint | Minimum role |
|---|---|
| `GET /api/v1/me`, `GET/POST /api/v1/organizations` | signed in |
| `GET /api/v1/organizations/{id}`, `.../members`, `.../projects`, `.../projects/{projectId}` | VIEWER |
| `POST /api/v1/organizations/{id}/projects`, `PUT .../projects/{projectId}` (rename) | MEMBER |
| `PUT /api/v1/organizations/{id}` (rename), `GET/POST .../invitations`, `DELETE .../invitations/{invitationId}` (OWNER invitations need OWNER) | ADMIN |
| `GET /api/v1/me/invitations`, `POST /api/v1/me/invitations/{id}/accept`, `.../decline` | signed in with the invited, verified email |
| `PUT /api/v1/organizations/{id}/members/{userId}` (OWNER changes need OWNER) | ADMIN |
| `GET /api/v1/organizations/{id}/audit-events`, `.../audit-events/verification` (hash chain check) | ADMIN |
| `GET /api/v1/providers`, `GET /api/v1/resource-types` | signed in |
| `GET .../projects/{projectId}/resources`, `.../resources/{resourceId}`, `.../resources/{resourceId}/operations` | VIEWER |
| `GET /api/v1/organizations/{id}/operations/{operationId}`, `GET /api/v1/organizations/{id}/quotas` | VIEWER |
| `POST .../projects/{projectId}/resources` (needs an `Idempotency-Key` header) | MEMBER |
| `DELETE .../projects/{projectId}/resources/{resourceId}`, `POST /api/v1/organizations/{id}/operations/{operationId}/cancel` | MEMBER |

Non-members get 404 for everything in an organization; errors use RFC 9457 problem details. The schema is managed by Flyway (`src/main/resources/db/migration`: V1 identity, tenancy and audit; V2 provisioning; V3 operations and quotas; V4 policies and approvals; V5 service accounts; V6 usage metering; V7 platform services; V8 invitations; V9 resource address; V10 audit integrity and platform limits; V11 waiting for capacity; V12 row-level security between organizations, see [docs/ROW-LEVEL-SECURITY.md](docs/ROW-LEVEL-SECURITY.md)).

Create and delete return 202 with a queued operation; a background worker runs it against the provider (`ASAA_CLOUD_OPERATIONS_WORKER_ENABLED`, default on; attempts, call timeout, deadline and backoff are in `application.yml`). Default quotas per organization are in `application.yml` (`asaa.cloud.quotas`); an operator can override one organization in the `organization_quota` table (no UI yet). `ASAA_CLOUD_LOCAL_SIMULATOR_ENABLED=false` turns the simulated provider off. `GET /api/v1/organizations/{id}/resource-types` and `.../providers` (VIEWER) show what one organization can create and where: a real provider wins over the simulator for the organizations it serves, and a resource can only be attached to a network of the same provider.

One person may create 5 organizations (`ASAA_CLOUD_MAX_ORGANIZATIONS_PER_PERSON`), and all organizations together may store 256 MiB of objects (`ASAA_STORAGE_MAX_TOTAL_BYTES`), besides 100 MiB per organization (`ASAA_STORAGE_MAX_BYTES_PER_ORG`). Over a limit the API answers 422 and says which one; nobody loses access to what they already have.

`/api/**` is rate limited: 300 requests per minute per signed-in user and 60 per minute per address for anonymous callers (`ASAA_CLOUD_RATE_LIMIT_AUTHENTICATED`, `ASAA_CLOUD_RATE_LIMIT_ANONYMOUS`). Over the limit the API answers 429 with `Retry-After`. Limits are kept in memory per instance.

### Test

```bash
./mvnw verify            # unit tests + integration tests (*IT, need a running Docker engine) + CycloneDX SBOM
./mvnw verify -DskipITs  # unit tests only, no Docker needed
# Without Docker, point the integration tests at an existing empty PostgreSQL database instead:
#   ASAA_TEST_DATABASE_URL=jdbc:postgresql://127.0.0.1:5432/asaacloud_it ASAA_TEST_DATABASE_USER=... ASAA_TEST_DATABASE_PASSWORD=... ./mvnw verify
```

In that mode `KeycloakIntegrationIT` and `ConsoleSignInE2EIT` are skipped, because they need Docker; CI runs them.

On Windows, run `mvnw.cmd` from PowerShell or cmd: in Git Bash without `unzip`, `./mvnw` downloads the `.tar.gz` distribution, which does not match the pinned `.zip` checksum and is refused.

CI (`ci.yml`, on pushes and pull requests for `new`, `dev`, `main`) runs `verify`; the Compose smoke and CodeQL workflows run alongside. On pull requests, dependency review is meant to fail on high/critical vulnerabilities and disallowed licences, but it currently fails with HTTP 403 because the repository's Dependency Graph is not enabled (issue #26). Dependabot opens weekly update pull requests against `new`.

The SBOM is written to `target/classes/META-INF/sbom/application.cdx.json`. The application runs on Spring Boot 4.2.x (open-source support until 2027-12).

### Optional same-Wi-Fi phone preview

The default port binding is localhost-only. For trusted-LAN testing, create a local `.env` file (it is ignored by Git) containing:

```dotenv
ASAA_CLOUD_BIND_ADDRESS=0.0.0.0
```

Then run `docker compose up --build -d`, find the laptop's Wi-Fi IPv4 address with `ipconfig`, and open `http://LAPTOP_IPV4:8080` on a phone connected to the same non-guest Wi-Fi. Allow TCP 8080 only on the Windows Private network profile if prompted. Do not configure router port forwarding or expose the local lab to the internet: its Keycloak and database are local-development services. Remove the override after testing to restore localhost-only binding.

There is no native Android APK in this first increment. The responsive web console can be previewed in the phone browser. The planned mobile client and APK build are described in [docs/LOCAL-LAB-AND-MOBILE.md](docs/LOCAL-LAB-AND-MOBILE.md).

## Technology direction

- React + TypeScript for the web console.
- React Native + TypeScript for the planned Android/iOS mobile client.
- Java 21 + Spring Boot for the primary control plane.
- PostgreSQL + Flyway for durable metadata and schema migrations.
- Python for automation, data and AI workloads.
- Go for separately deployed host agents when justified.
- C/C++ only for low-level integrations or proven performance requirements.
- Docker Compose for the local lab; add orchestration only when multi-node needs justify it.

See [docs/TECHNOLOGY-STACK.md](docs/TECHNOLOGY-STACK.md).

## Build strategy

1. Secure identity, MFA, organizations, tenants, roles and audit.
2. Resource control plane, quotas, asynchronous jobs and provider adapters.
3. Compute and S3-compatible object storage.
4. Networking, application/container hosting and developer APIs.
5. Mobile app, monitoring, metering, backup/DR and production operations.

See [docs/ROADMAP.md](docs/ROADMAP.md) and [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md). Progress is tracked against every requirement in [docs/REQUIREMENTS-TRACEABILITY.md](docs/REQUIREMENTS-TRACEABILITY.md) and summarised in [docs/IMPLEMENTATION-REPORT.md](docs/IMPLEMENTATION-REPORT.md); security assumptions are in [docs/THREAT-MODEL.md](docs/THREAT-MODEL.md).

## Existing ASAA project protection

Existing ASAA repositories remain separate and untouched by cloud development. Integrations begin read-only and use APIs, webhooks or CI metadata; cloud development must not copy, rewrite, or change existing project source or workflows. See [docs/PROJECT-INTEGRATION-BOUNDARIES.md](docs/PROJECT-INTEGRATION-BOUNDARIES.md).

## Non-negotiable constraints

- Local-first and open-source-first; no paid infrastructure, purchases or subscriptions without explicit approval.
- No customer-facing resource provisioning before authentication, authorization and tenant isolation are implemented and tested.
- Do not expose the local lab (local-development credentials) to the public internet; the hosted preview uses its own configuration.
- Keep APIs versioned, modules testable and provider adapters replaceable.
- Do not claim build, test, runtime or production success without actual verification.
- Follow the promotion path `new` → `dev` → `main`; never skip stages.
