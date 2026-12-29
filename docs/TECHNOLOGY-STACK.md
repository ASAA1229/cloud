# ASAA Cloud — Technology Stack Decisions

## Selection principles

Choose one primary technology per responsibility. Avoid introducing multiple frameworks that solve the same problem. Prefer mature, open-source components, local operation, replaceable adapters, and technologies the team can maintain. Revisit decisions using prototypes and measured evidence.

## Recommended stack

| Area | Selection | Responsibility |
|---|---|---|
| Web console | React + TypeScript + Vite (target; today the console is static HTML/CSS/vanilla JS served by the app) | Cloud control-panel UI, reusable components, typed API client |
| Mobile client | React Native + TypeScript | Android APK first; shared mobile code can later target iOS |
| Control-plane backend | Java 21 + Spring Boot | Identity integration, tenant/project APIs, policies, resource orchestration, billing APIs |
| Identity provider | Keycloak (decided 2026-12-12, review point RP-3) for the local lab; the free-tier hosted preview uses a free Auth0 development tenant through the configurable OIDC endpoints | Login, registration, MFA (TOTP, WebAuthn/passkeys), brute-force protection, sessions; the API is an OIDC resource server and never stores passwords |
| Relational metadata | PostgreSQL | Users, tenants, projects, resource metadata, quotas, audit records |
| Database migrations | Flyway | Versioned, reviewable schema changes |
| Cache / short-lived coordination | Redis, only when needed | Cache, rate-limit counters, short-lived coordination; not source of truth |
| Async messaging | RabbitMQ initially, only when workflows need it (not used yet: provisioning operations use a PostgreSQL job table with `SKIP LOCKED`) | Durable job/event delivery and worker coordination |
| Automation / AI / data tasks | Python | Provisioning helpers, automation, analytics, ML workloads; isolated workers |
| Workload agent / infrastructure daemon | Go when a separate agent is justified | Cross-platform agents, node reporting, resource operations |
| Low-level performance components | C or C++ only where required | Native drivers, virtualization integration, storage/network performance-critical code |
| Existing project integrations | REST APIs, webhooks, signed events | Integrate existing ASAA projects without merging their codebases |
| Containers and local lab | Docker Engine + Compose | Repeatable local services and developer environment |
| CI | GitHub Actions initially | Build, unit/integration tests, dependency and container checks |
| Observability | OpenTelemetry + Prometheus + Grafana + Loki | Metrics, traces, logs and dashboards, introduced incrementally |
| API contracts | OpenAPI | Versioned, documented API contracts |

## Why not use every language in every service?

- Java is the primary control-plane language because the platform needs strong domain modelling, transactions, security integration, and maintainable APIs.
- TypeScript is shared across the browser console and React Native mobile client.
- Python is suited to automation, data processing, and AI tasks, but it should not become a second competing control plane.
- Go is reserved for independent host agents and infrastructure daemons when process isolation or cross-platform deployment justifies it.
- C/C++ are reserved for low-level components where profiling or native system integration proves they are necessary.
- Node.js is used by the TypeScript frontend toolchain and can host focused tooling, but Express is not added as a second general-purpose API server alongside Spring Boot without a clear need.

## Platform components to evaluate before adopting

- Compute: KVM/libvirt on supported Linux hosts; container workloads through containerd or an established orchestrator. Windows laptop development may require WSL2/Linux VM and hardware virtualization support.
- Object storage: MinIO or another actively maintained S3-compatible implementation, subject to current licence and maintenance review before adoption.
- Identity: **decided: Keycloak** (2026-12-12). It provides MFA, recovery, brute-force protection and an admin UI without custom identity code; Spring Security alone would have needed all of that built. Realm definition: `identity/keycloak/realm/asaa-cloud-realm.json`.
- Secrets: local development secret files excluded from Git; evaluate a dedicated secrets manager before shared environments.
- Kubernetes: not a prerequisite for the first local release. Adopt only when multi-node orchestration and operational capacity justify it.

No paid service or infrastructure purchase is approved by this document.
