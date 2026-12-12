# ASAA Cloud

ASAA Cloud is the foundation of an independently developed cloud platform. This repository is the single source of truth for its application, platform architecture, tests, and operations.

## First milestone — Cloud Console foundation

The first increment is a local-development-only console built as a modular Spring Boot application. It provides a platform overview and a versioned read-only API. The architecture is intentionally a modular monolith first; service boundaries can be extracted only when scale and operational evidence justify it.

### Technology baseline
- Java 21
- Spring Boot 3.4.x
- Spring Boot Actuator for health/readiness visibility
- PostgreSQL as the persistent data-store foundation
- Static HTML/CSS/JavaScript console served by the application
- Docker Compose for local development

### Run locally
Requirements: JDK 21+, Docker Engine with Compose, and Maven 3.9+ (or an IDE with Maven support).

```bash
docker compose up --build
```

Open http://localhost:8080. The console API is available at `/api/v1/platform/overview`; health is available at `/actuator/health`.

The application is intentionally bound to localhost in the Compose configuration. The current milestone has no customer authentication, tenant isolation, provisioning engine, billing, or production security controls. Do not expose it to the public internet or use it for real customer data.

## Planned evolution
1. Secure identity, organizations/tenants, roles, MFA, and audit trail.
2. Project/workspace lifecycle and quotas.
3. Compute resource abstraction and provider adapters.
4. Object storage abstraction with an S3-compatible API.
5. Networking, images, orchestration, observability, usage metering, and billing.
6. High availability, backup/restore, disaster recovery, and production operations.

## Engineering constraints
- No paid infrastructure, purchases, or subscriptions without explicit approval.
- Local-first development; use existing hardware and open-source components.
- Tenant isolation and least-privilege authorization must precede customer-facing resource provisioning.
- Keep API contracts versioned and modules independently testable.
- Do not claim production readiness until security, reliability, load, recovery, and operational tests pass.

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for the initial architecture.
