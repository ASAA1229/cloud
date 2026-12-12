# ASAA Cloud

ASAA Cloud is an independently developed cloud platform intended to grow from a local control-plane foundation into a multi-service cloud. This repository is its single source of truth.

## Current application

The first increment is a responsive browser console and a Java 21 / Spring Boot API. The API currently exposes a read-only platform overview. PostgreSQL and Docker Compose provide the local development foundation.

### Run on the laptop

Requirements: JDK 21+ and Docker Engine with Compose. Maven is not needed: use the Maven Wrapper (`./mvnw`, or `mvnw.cmd` on Windows), pinned to Maven 3.9.16 with a verified checksum.

```bash
docker compose up --build
```

Open http://localhost:8080. API: `/api/v1/platform/overview`. Health: `/actuator/health`.

### Validate the Compose stack

```bash
bash scripts/compose-smoke.sh
```

Checks startup, health, restart, persistence and port binding (localhost by default, LAN only on opt-in). It uses its own Compose project and port 18080, never touches your normal stack or its data, and cleans up after itself. CI runs it on every PR.

### Sign-in (Keycloak, local lab)

`docker compose up --build` also starts Keycloak 26.8.2 at http://localhost:8081 (always localhost-only) with the `asaa-cloud` realm from `identity/keycloak/realm/`. The API trusts only tokens from that realm with the `asaa-cloud-api` audience.

- Admin console: http://localhost:8081/admin (user `admin`; set `KEYCLOAK_ADMIN_USER` / `KEYCLOAK_ADMIN_PASSWORD` in your local `.env`, which Git ignores; the default password is for local development only).
- Self-registration is on. Every new user must set up an authenticator app (TOTP) at first login; passkeys (WebAuthn) can be added. Password reset by email needs an SMTP server and is off for now.
- The realm file is imported only when the realm does not exist yet. To re-import after changing it, remove the `keycloak-postgres` volume.
- In the console (http://localhost:8080) choose **Sign in**, register or log in on the Keycloak page (first login asks you to set up an authenticator app), and you return signed in with your organizations listed. Tokens are kept only in the page's memory; a reload resumes your Keycloak session without a password.
- Phone/LAN preview: sign-in only works on the laptop itself, because tokens name `localhost` as issuer, Keycloak stays localhost-only, and browsers allow the PKCE crypto API only on `localhost` or HTTPS.

### API (Stage 1, in progress)

Public: the console, `GET /api/v1/platform/overview`, `/actuator/health`, `/actuator/info`. Everything else needs a bearer token from the OIDC provider set in `ASAA_CLOUD_OIDC_ISSUER_URI` (audience `ASAA_CLOUD_OIDC_AUDIENCE`, default `asaa-cloud-api`). With no provider configured, every token is rejected.

| Endpoint | Minimum role |
|---|---|
| `GET /api/v1/me`, `GET/POST /api/v1/organizations` | signed in |
| `GET /api/v1/organizations/{id}`, `.../members`, `.../projects`, `.../projects/{projectId}` | VIEWER |
| `POST /api/v1/organizations/{id}/projects` | MEMBER |
| `PUT /api/v1/organizations/{id}/members/{userId}` (OWNER changes need OWNER) | ADMIN |
| `GET /api/v1/organizations/{id}/audit-events` | ADMIN |

Non-members get 404 for everything in an organization; errors use RFC 9457 problem details. The schema is managed by Flyway (`src/main/resources/db/migration`).

`/api/**` is rate limited: 300 requests per minute per signed-in user and 60 per minute per address for anonymous callers (`ASAA_CLOUD_RATE_LIMIT_AUTHENTICATED`, `ASAA_CLOUD_RATE_LIMIT_ANONYMOUS`). Over the limit the API answers 429 with `Retry-After`. Limits are kept in memory per instance.

### Test

```bash
./mvnw verify            # unit tests + integration tests (*IT, need a running Docker engine) + CycloneDX SBOM
./mvnw verify -DskipITs  # unit tests only, no Docker needed
# Without Docker, point the integration tests at an existing empty PostgreSQL database instead:
#   ASAA_TEST_DATABASE_URL=jdbc:postgresql://127.0.0.1:5432/asaacloud_it ASAA_TEST_DATABASE_USER=... ./mvnw verify
```

On Windows, run `mvnw.cmd` from PowerShell or cmd: in Git Bash without `unzip`, `./mvnw` downloads the `.tar.gz` distribution, which does not match the pinned `.zip` checksum and is refused.

CI also runs CodeQL and, on pull requests, dependency review (fails on high/critical vulnerabilities and on disallowed licences); Dependabot opens weekly update pull requests against `new`.

The SBOM is written to `target/classes/META-INF/sbom/application.cdx.json`. The application runs on Spring Boot 4.2.x (open-source support until 2027-12).

### Optional same-Wi-Fi phone preview

The default port binding is localhost-only. For trusted-LAN testing, create a local `.env` file (it is ignored by Git) containing:

```dotenv
ASAA_CLOUD_BIND_ADDRESS=0.0.0.0
```

Then run `docker compose up --build -d`, find the laptop's Wi-Fi IPv4 address with `ipconfig`, and open `http://LAPTOP_IPV4:8080` on a phone connected to the same non-guest Wi-Fi. Allow TCP 8080 only on the Windows Private network profile if prompted. Do not configure router port forwarding or expose this unauthenticated foundation to the internet. Remove the override after testing to restore localhost-only binding.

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
- Do not expose the current unauthenticated foundation to the public internet.
- Keep APIs versioned, modules testable and provider adapters replaceable.
- Do not claim build, test, runtime or production success without actual verification.
- Follow the promotion path `new` → `dev` → `main`; never skip stages.
