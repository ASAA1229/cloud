# ASAA Cloud — Initial Architecture

## Current increment

The initial deliverable is a local-only Cloud Console and versioned platform overview API. It is a modular monolith, not a distributed microservice system. This keeps the first release understandable and inexpensive while preserving clear domain boundaries.

## Logical boundaries

- **Console:** browser UI for platform operators.
- **API edge:** versioned HTTP API; authentication and authorization are mandatory before any customer or mutating API is exposed.
- **Identity & tenant management (future):** users, organizations, tenants, roles, MFA, policy evaluation, and audit.
- **Resource control plane (future):** desired state, resource metadata, lifecycle orchestration, quotas, and provider adapters.
- **Compute (future):** instance lifecycle, images, placement, and hypervisor/container integrations.
- **Object storage (future):** bucket/object metadata, access policies, and an S3-compatible adapter.
- **Observability:** health, metrics, structured logs, traces, and audit events.
- **Persistence:** PostgreSQL initially; migrations and explicit schemas are required before persistent domain features are added.

## Scale strategy

1. Start with one deployable application and explicit modules/interfaces.
2. Make operations asynchronous and idempotent when resource provisioning is introduced.
3. Separate control-plane metadata from workload data.
4. Add queues, workers, caches, and service extraction only when measured load or failure isolation requires them.
5. Keep provider adapters replaceable so ASAA-owned hardware and approved external infrastructure can coexist.

## Security gates

- No public exposure before authentication, MFA, authorization, tenant isolation, secure session/token handling, rate limits, and audit logging are implemented and tested.
- Deny by default; enforce least privilege and validate tenant ownership server-side.
- Store secrets outside source control; rotate credentials and avoid logging tokens or sensitive payloads.
- Require backup/restore, vulnerability scanning, dependency review, and incident procedures before production.

## Current limitations

This foundation release has a read-only overview API and a static console. It does not yet implement identity, tenant management, compute, storage, billing, customer data isolation, or production-grade security. The Compose credentials are local development defaults only.
