# ASAA Cloud — Architecture

## Current increment

One Spring Boot application (Java 21) serving a static browser console and a versioned REST API (`/api/v1`), backed by PostgreSQL with Flyway migrations. It is a modular monolith, not a distributed microservice system. This keeps it understandable and inexpensive while preserving clear domain boundaries. Packages under `com.asaa.cloud`:

| Package | Responsibility |
|---|---|
| `security` | OIDC resource server (issuer, audience, signature, expiry), deny-by-default rules, CSP and other headers, rate limiting |
| `identity` | Maps the token subject to a local user record |
| `tenancy` | Organizations, projects, memberships, roles OWNER/ADMIN/MEMBER/VIEWER, server-side tenant access checks |
| `audit` | Append-only audit log, including denied attempts; enforced by database triggers and a hash chain per organization |
| `rowsecurity` | PostgreSQL row-level security as a second layer between organizations: the scope of each transaction and the listed exceptions ([ROW-LEVEL-SECURITY.md](ROW-LEVEL-SECURITY.md)) |
| `provisioning` | Resource catalogue, provider adapter interface (`ProviderAdapter`), the simulated local provider, the Oracle Cloud provider (`provisioning.oci`: signed REST calls with the JDK HTTP client, off by default, not verified live), resource lifecycle, asynchronous operations (`OperationWorker`: `SKIP LOCKED` claims, leases, call timeout, deadline, retry backoff, waiting for slow providers without using up attempts, cancellation), idempotency records, quotas |
| `platform` | Public platform overview, console configuration and the ASAA service manifest (`/.well-known/asaa-service`) |
| `web` | RFC 9457 error model and request ids |

Deployments: the Docker Compose local lab (app, PostgreSQL, Keycloak) and a free-tier hosted preview of `main` (Render + Neon PostgreSQL for the API, Vercel for the console, Auth0 development tenant for sign-in).

## Logical boundaries

- **Console:** browser UI for platform operators.
- **API edge:** versioned HTTP API; authentication and authorization are mandatory before any customer or mutating API is exposed.
- **Identity & tenant management (built in part):** users, organizations, projects, roles, MFA (in the identity provider) and audit exist; departments, teams, custom roles and policy evaluation do not.
- **Resource control plane (built in part):** resource metadata, lifecycle orchestration, asynchronous operations, quotas and the provider adapter interface exist; policy checks and approvals exist. The adapters are the local simulator (default), the PostgreSQL object store, and Oracle Cloud (off by default, not verified live).
- **Compute (future):** instance lifecycle, images, placement, and hypervisor/container integrations.
- **Object storage (future):** bucket/object metadata, access policies, and an S3-compatible adapter.
- **Observability:** health, metrics, structured logs, traces, and audit events.
- **Persistence:** PostgreSQL initially; migrations and explicit schemas are required before persistent domain features are added.

## Scale strategy

1. Start with one deployable application and explicit modules/interfaces.
2. Make operations asynchronous and idempotent (done for provisioning: PostgreSQL job table and an in-process worker, no message broker).
3. Separate control-plane metadata from workload data.
4. Add queues, workers, caches, and service extraction only when measured load or failure isolation requires them.
5. Keep provider adapters replaceable so ASAA-owned hardware and approved external infrastructure can coexist.

## Security gates

- No public exposure before authentication, MFA, authorization, tenant isolation, secure session/token handling, rate limits, and audit logging are implemented and tested.
- Deny by default; enforce least privilege and validate tenant ownership server-side.
- Store secrets outside source control; rotate credentials and avoid logging tokens or sensitive payloads.
- Require backup/restore, vulnerability scanning, dependency review, and incident procedures before production.

## Current limitations

No real compute or network is provisioned by default: the local simulator is used, and its resources are labelled `simulated: true`. The Oracle Cloud provider ([ORACLE-PROVIDER.md](ORACLE-PROVIDER.md)) has only run against a fake Oracle server in tests. There is no billing, resource-layer tenant isolation or production-grade operation (backups, monitoring, owned TLS). The Compose credentials are local development defaults only. Requirement-level status is in [REQUIREMENTS-TRACEABILITY.md](REQUIREMENTS-TRACEABILITY.md).
