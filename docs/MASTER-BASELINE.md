# ASAA Cloud — Master Project Baseline

| Field | Value |
|---|---|
| Document status | **Draft v0.2 — planning only** (v0.2 aligns with the repository's stack and roadmap documents) |
| Date | 2026-12-12 |
| Implementation status | **Stage 0 foundation only.** The `new` branch has a local-only Cloud Console: Spring Boot read-only overview API, static console, Docker Compose, one API test and a GitHub Actions workflow. See §22.1. No cloud services (identity, compute, storage, network, billing) exist. No infrastructure, purchases or paid services. |
| Repository | `ASAA1229/cloud`, the single source of truth for ASAA Cloud |
| Approval needed to leave planning | Explicit owner authorization (see §19) |

## How this baseline relates to the other documents

| Document | Authoritative for | This baseline |
|---|---|---|
| [TECHNOLOGY-STACK.md](TECHNOLOGY-STACK.md) | Languages, frameworks and application-layer components | Follows it. §8 only adds an evaluation of the infrastructure components that document lists as "to evaluate before adopting". |
| [ROADMAP.md](ROADMAP.md) | Engineering build stages 0–6 and their checklists | Follows it. §19 maps the business release gates (beta, paid beta, GA) onto those stages. |
| [ARCHITECTURE.md](ARCHITECTURE.md) | The current increment and its security gates | Follows it. §6 describes the long-term target. |
| [PROJECT-INTEGRATION-BOUNDARIES.md](PROJECT-INTEGRATION-BOUNDARIES.md) | Rules for touching other ASAA projects | Follows it (§22.2). |
| [LOCAL-LAB-AND-MOBILE.md](LOCAL-LAB-AND-MOBILE.md) | The laptop lab and same-Wi-Fi phone access | Follows it (§7.3). |
| **This baseline** | Vision, requirements (FR/NFR), service catalogue, customer segments, plan model, security architecture, financial feasibility, risks, release gates, competitive strategy | — |

Where this baseline suggests something different from those documents, it does **not** override them. Each such point is listed as an **open review point** in §25.1 for the owner and the stack document's author to decide.

> **Reading rule.** Except for §22.1 (current repository state), everything in this document is a **plan, proposal or requirement**. If a statement says "ASAA Cloud provides X", read it as "ASAA Cloud is planned to provide X".

---

## Table of Contents

1. Project Overview
2. Vision and Objectives
3. Product Requirements (PRD)
4. Functional Requirements
5. Non-Functional Requirements
6. System Architecture
7. Infrastructure Architecture
8. Technology Evaluation
9. Build vs. Integrate Decisions
10. Service Catalogue
11. Customer Categories
12. Subscription and Pricing Model
13. Security Architecture
14. Financial Feasibility Analysis
15. Testing Strategy
16. DevOps and Deployment Strategy
17. Monitoring and Operations Strategy
18. Backup and Disaster Recovery Plan
19. Development Roadmap and Phase Gates
20. Risk Register
21. Future Expansion Roadmap and Competitive Strategy
22. Repository State and Relationship With Existing ASAA Projects
23. Project Status and Readiness Tracking
24. Architecture Decision Log
25. Open Questions for the Owner

---

## 1. Project Overview

ASAA Cloud is a planned cloud platform inside the ASAA ecosystem. It will offer compute, storage, networking, platform services and managed applications. It will run on ASAA-owned hardware, on external providers, or on both at once, all managed from one control plane.

**Long-term vision (10+ years, aspirational):** an independent, enterprise-grade cloud provider that can compete with AWS, Azure and GCP in chosen segments.

**Initial achievable scope (first 12–24 months after authorization):** a control plane developed in the laptop lab (see [LOCAL-LAB-AND-MOBILE.md](LOCAL-LAB-AND-MOBILE.md)). It then grows into a small single-site private cloud on existing or minimal hardware and open-source software. It starts with internal ASAA use: first a read-only operational view of ASAA projects, then optional hosting for any project whose owner opts in. A few invited external users come after that.

These two scopes are deliberately kept apart throughout this document. A team of ASAA's current size cannot build a hyperscaler. Credible paths start narrow (see §21).

---

## 2. Vision and Objectives

### 2.1 Vision statement
Give individuals, developers and organizations a transparent, secure and affordable cloud they can fully trust. Its hybrid design means customers are never locked into a single provider, ASAA included.

### 2.2 Strategic objectives

| # | Objective | How progress is measured |
|---|---|---|
| O1 | Independent cloud service provider under ASAA | Legal entity / business unit defined; own control plane in production |
| O2 | Proprietary differentiating components | Control plane, portal, metering, plan engine and hybrid broker are ASAA-built |
| O3 | Reuse mature open source for commodity layers | No home-grown hypervisor, SDN or distributed storage engine |
| O4 | Hybrid infrastructure (owned + external) | At least one owned site and one external provider under one control plane |
| O5 | Scale from small to enterprise | Architecture supports adding nodes, sites and regions without redesign |
| O6 | Serve all customer segments | Plan catalogue covers the segments in §11 |
| O7 | Central management, billing, monitoring, security | Single portal + API with unified IAM, metering and audit |
| O8 | Foundation for global expansion | Region/zone abstraction exists from day one even with one site |

### 2.3 Non-goals for the initial scope
- Competing with hyperscalers on breadth (200+ services) or global footprint.
- Building custom silicon, hypervisors or file systems.
- Serving regulated workloads (health, finance, government) before compliance certification exists.
- Public launch before every gate in §19 has passed.

---

## 3. Product Requirements Document (PRD)

### 3.1 Problem statement
Small teams, students and SMBs find the big clouds hard to use: billing is confusing, costs are hard to predict, the platforms are complex, and data residency is often unclear. Enterprises want hybrid and sovereignty options that don't lock them into one vendor. ASAA's own projects deploy across mixed tools today (Docker Compose, Netlify, Vercel, Render, Cloudflare Wrangler, Jenkins) and have no shared operational view. A cloud could later offer them an optional, consistent hosting target. They must keep working independently of it ([PROJECT-INTEGRATION-BOUNDARIES.md](PROJECT-INTEGRATION-BOUNDARIES.md)).

### 3.2 Target users (personas)

| Persona | Need | First served in |
|---|---|---|
| ASAA internal engineer | One place to deploy and operate ASAA projects | Phase 2 |
| Student / hobby developer | Free or cheap sandbox, simple UI | Phase 4 |
| Startup engineer | VMs, managed DB, containers, predictable bill | Phase 4 |
| SMB IT admin | Hosting, backup, file services, support | Phase 5 |
| Enterprise architect | Hybrid, SSO, compliance, SLA, dedicated capacity | Phase 6+ |
| Government / institution | Data locality, audit, certification | Phase 7+ (certification needed) |

### 3.3 Core product principles
1. **Transparent cost.** Show what a customer will pay before they create anything. Hard spending caps are available on every plan.
2. **No lock-in.** Standard interfaces (S3-compatible API, Kubernetes, OCI images, OpenTofu/Terraform provider, OpenID Connect) and clean data export.
3. **Secure by default.** MFA on, deny-by-default networking, encryption on, audit on.
4. **Honest status.** Real SLAs and a public status page; no capability is advertised before it exists.
5. **Hybrid-native.** Placement across owned and external capacity is a first-class feature, not an add-on.

### 3.4 Success metrics (to be measured once operational)
- Provisioning time for a VM (target: < 2 min p95) and container app (target: < 1 min p95).
- Control-plane API availability (target set per phase; see §5).
- Billing accuracy: metered vs. invoiced variance target 0.0% after reconciliation.
- Security: zero critical findings open past SLA; zero cross-tenant access incidents.
- Cost: infrastructure cost per unit (vCPU-hour, GB-month) trending down per phase.

### 3.5 Release scope by phase (summary; detail in §19)

Releases R0–R6 are **business release gates**: who may use the platform and on what terms. The engineering work itself follows the stages in [ROADMAP.md](ROADMAP.md). The right-hand column shows which roadmap stages must be complete for each release.

| Release | Scope | ROADMAP.md stages required |
|---|---|---|
| R0 Planning & foundation | This baseline, cost model, Stage 0 console foundation. **Current.** | Stage 0 |
| R1 Lab | Laptop/lab control plane with secure identity and tenancy; infrastructure components evaluated. Internal only. | Stage 1 |
| R2 Internal Platform | Resource control plane, first compute/storage prototypes, metering (no money); read-only views of ASAA projects. | Stages 2–3 |
| R3 Private Beta | Invited users, free tier only, quotas, self-service console, networking and app hosting. | Stage 4 (+ Stage 5 mobile client as available) |
| R4 Paid Beta | Billing live, first paid plans, support process, legal terms. | Stage 6: metering, billing |
| R5 General Availability (single region) | SLA, status page, DR proven, security assessment passed. | Stage 6: HA, DR, security review, release gates |
| R6+ | Hybrid broker GA, second site, enterprise features, certifications. | Beyond ROADMAP.md (long-term catalogue) |

---

## 4. Functional Requirements

IDs use `FR-<area>-<n>`. Priority uses MoSCoW: M = Must, S = Should, C = Could, W = Won't (for now). "Phase" = earliest release.

### 4.1 Identity, tenancy and access (IAM)
| ID | Requirement | Pri | Phase |
|---|---|---|---|
| FR-IAM-1 | Organizations → projects → resources hierarchy; every resource belongs to exactly one project | M | R2 |
| FR-IAM-2 | User sign-up, login, MFA (TOTP + WebAuthn/passkeys) | M | R2 |
| FR-IAM-3 | Role-based access control with built-in roles (owner, admin, member, viewer, billing) | M | R2 |
| FR-IAM-4 | Attribute-based conditions (resource tags, IP, time, MFA freshness) | S | R4 |
| FR-IAM-5 | Service accounts with scoped, expiring API tokens | M | R2 |
| FR-IAM-6 | External SSO (SAML 2.0 / OIDC federation) per organization | S | R5 |
| FR-IAM-7 | SCIM user provisioning | C | R6 |
| FR-IAM-8 | Full audit log of every IAM change and every authenticated API call | M | R2 |

### 4.2 Compute
| ID | Requirement | Pri | Phase |
|---|---|---|---|
| FR-CMP-1 | Create/start/stop/resize/delete VMs from catalogue images | M | R1 |
| FR-CMP-2 | Instance types (vCPU/RAM shapes) defined by the plan engine | M | R2 |
| FR-CMP-3 | Cloud-init / user-data and SSH key injection | M | R1 |
| FR-CMP-4 | Custom image upload and snapshots | S | R3 |
| FR-CMP-5 | Serial console / VNC access through the portal | S | R3 |
| FR-CMP-6 | Anti-affinity / placement groups | C | R5 |
| FR-CMP-7 | GPU instances | W (future) | R7+ |
| FR-CMP-8 | Bare-metal instances | W (future) | R7+ |

### 4.3 Storage
| ID | Requirement | Pri | Phase |
|---|---|---|---|
| FR-STO-1 | Block volumes: create, attach, detach, resize, snapshot | M | R1 |
| FR-STO-2 | S3-compatible object storage with buckets, access keys, bucket policies | M | R2 |
| FR-STO-3 | Object versioning and lifecycle rules | S | R4 |
| FR-STO-4 | Shared file storage (NFS/CephFS) | C | R5 |
| FR-STO-5 | Storage classes (standard/replicated, erasure-coded/archive) | C | R5 |

### 4.4 Networking
| ID | Requirement | Pri | Phase |
|---|---|---|---|
| FR-NET-1 | Per-project private networks (VPC equivalent) with subnets | M | R1 |
| FR-NET-2 | Security groups (stateful firewall rules), deny-by-default inbound | M | R1 |
| FR-NET-3 | Public IPv4 allocation (floating IP) and IPv6 | M | R3 |
| FR-NET-4 | IP address management (IPAM) with quota | M | R2 |
| FR-NET-5 | Layer-4 and Layer-7 load balancers with TLS termination | S | R3 |
| FR-NET-6 | Managed DNS zones (authoritative) | S | R4 |
| FR-NET-7 | Site-to-site VPN / hybrid connectivity | S | R6 |
| FR-NET-8 | DDoS protection | S | R5 (via upstream partner initially) |
| FR-NET-9 | CDN / edge | W (future) | R8+ |

### 4.5 Platform services (PaaS)
| ID | Requirement | Pri | Phase |
|---|---|---|---|
| FR-PAS-1 | Managed Kubernetes clusters (per-tenant) | S | R4 |
| FR-PAS-2 | Container app hosting from an OCI image or Git repository (no-cluster mode) | M | R3 |
| FR-PAS-3 | Managed PostgreSQL (backups, PITR, minor upgrades) | M | R3 |
| FR-PAS-4 | Managed Redis-compatible cache (Valkey) | S | R4 |
| FR-PAS-5 | Private container registry | S | R3 |
| FR-PAS-6 | CI/CD integration (webhooks, deploy tokens, Git provider apps) | S | R4 |
| FR-PAS-7 | API gateway as a service | C | R6 |
| FR-PAS-8 | Managed MongoDB-compatible / other databases | C | R6 |

### 4.6 SaaS / ASAA ecosystem
| ID | Requirement | Pri | Phase |
|---|---|---|---|
| FR-SAS-1 | Read-only operational view of ASAA projects (repository metadata, CI status, release metadata, published health endpoints), per PROJECT-INTEGRATION-BOUNDARIES.md | M | R2 |
| FR-SAS-1b | Optional hosting of an ASAA project when its owner opts in; the project must still build and run without the cloud | C | R3 |
| FR-SAS-2 | File management and sharing app on object storage | C | R5 |
| FR-SAS-3 | Collaboration / productivity apps (integrate open source, e.g. Nextcloud-class, licence-checked) | C | R6 |
| FR-SAS-4 | Marketplace of one-click templates (integrating with the Templates project through its published catalogue or API, never by copying source) | S | R4 |

### 4.7 Control plane, portal, API
| ID | Requirement | Pri | Phase |
|---|---|---|---|
| FR-CP-1 | Versioned public REST API (OpenAPI-described); every portal action available via API | M | R2 |
| FR-CP-2 | Web portal for all customer-facing functions | M | R3 |
| FR-CP-3 | CLI and OpenTofu/Terraform provider | S | R4 |
| FR-CP-4 | Async operations with status, idempotency keys and retries | M | R2 |
| FR-CP-5 | Region/zone abstraction exposed in API even with one site | M | R2 |
| FR-CP-6 | Quotas and limits enforced at API layer | M | R2 |
| FR-CP-7 | Tagging/labels on all resources | M | R2 |

### 4.8 Metering, billing, plans
| ID | Requirement | Pri | Phase |
|---|---|---|---|
| FR-BIL-1 | Usage events emitted for every billable resource (per-second/minute granularity) | M | R2 |
| FR-BIL-2 | Plan engine: plans define quotas, included usage, rates, feature flags | M | R3 |
| FR-BIL-3 | Price preview before resource creation | M | R4 |
| FR-BIL-4 | Budgets, alerts and hard spending caps | M | R4 |
| FR-BIL-5 | Invoicing, tax handling, payment-provider integration | M | R4 |
| FR-BIL-6 | Upgrade/downgrade with proration | M | R4 |
| FR-BIL-7 | Credits, promotional and education credits | S | R4 |
| FR-BIL-8 | Enterprise contracts (committed spend, custom rates) | S | R6 |
| FR-BIL-9 | Daily metered-vs-billed reconciliation report | M | R4 |

### 4.9 Observability for customers
| ID | Requirement | Pri | Phase |
|---|---|---|---|
| FR-OBS-1 | Per-resource metrics (CPU, RAM, disk, network) in portal | M | R3 |
| FR-OBS-2 | Log access for container apps and managed services | S | R4 |
| FR-OBS-3 | Customer-defined alerts | C | R5 |
| FR-OBS-4 | Customer-visible audit log export | S | R5 |

### 4.10 Backup and DR for customers
| ID | Requirement | Pri | Phase |
|---|---|---|---|
| FR-BKP-1 | Scheduled volume snapshots with retention policy | M | R3 |
| FR-BKP-2 | Managed DB automated backups + point-in-time restore | M | R3 |
| FR-BKP-3 | Cross-site backup copy | S | R6 |
| FR-BKP-4 | DR orchestration (failover runbooks as a service) | C | R7 |

### 4.11 Administration and support (internal)
| ID | Requirement | Pri | Phase |
|---|---|---|---|
| FR-ADM-1 | Admin console: tenants, capacity, hosts, incidents, abuse actions | M | R2 |
| FR-ADM-2 | Capacity planning views (allocated vs physical, overcommit ratios) | M | R2 |
| FR-ADM-3 | Support ticketing integration | M | R4 |
| FR-ADM-4 | Abuse handling (spam, crypto-mining, malware hosting) with suspension workflow | M | R3 |
| FR-ADM-5 | Break-glass access with dual approval and full audit | M | R2 |

### 4.12 Hybrid broker
| ID | Requirement | Pri | Phase |
|---|---|---|---|
| FR-HYB-1 | Register an external provider account as a "capacity pool" | S | R6 |
| FR-HYB-2 | Placement policy: owned-first, cost-first, locality-first | S | R6 |
| FR-HYB-3 | Unified inventory, metering and monitoring across pools | S | R6 |
| FR-HYB-4 | Workload migration (cold migration first) between pools | C | R7 |

---

## 5. Non-Functional Requirements

| ID | Category | Requirement (targets get tightened per phase) |
|---|---|---|
| NFR-1 | Availability | R2: best effort internal. R5 GA single region: control-plane API 99.9% monthly; data durability design target ≥ 3 replicas / EC equivalent. Do not publish an SLA until 3 months of measured data support it. |
| NFR-2 | Durability | No acknowledged write lost on a single disk, single host or single-rack power failure (R5). |
| NFR-3 | Performance | API p95 < 300 ms for reads, < 1 s to accept writes; VM provision p95 < 2 min. |
| NFR-4 | Scalability | Control plane horizontally scalable and stateless except for its DB; tested to 10× the current fleet size before each expansion. |
| NFR-5 | Security | §13 controls are mandatory; launch blocked by any open critical/high finding. |
| NFR-6 | Tenant isolation | Hypervisor-level isolation for VMs; containers for untrusted tenants run in VMs or a sandboxed runtime (Kata/gVisor), never in shared-kernel namespaces alone. |
| NFR-7 | Data locality | Customer data stays in the region they chose, enforced by placement policy and verified by audit. |
| NFR-8 | Maintainability | Everything as code (infra, config, policy); no manual snowflake hosts; reproducible rebuild of any node. |
| NFR-9 | Observability | 100% of services emit metrics, structured logs and traces in a single schema; every alert has a runbook. |
| NFR-10 | Recoverability | Control-plane RPO ≤ 15 min, RTO ≤ 4 h at R5; tightened later. |
| NFR-11 | Portability | Standard APIs (S3, Kubernetes, OCI, OIDC); customer data export in open formats. |
| NFR-12 | Cost efficiency | Unit cost tracked per resource type; no paid component without approval (§14). |
| NFR-13 | Compliance readiness | Controls mapped to ISO/IEC 27001 Annex A and SOC 2 criteria from R2, so certification later is evidence collection, not rework. India DPDP Act 2023 and GDPR obligations assessed before any external user (R3). |
| NFR-14 | Accessibility | Portal meets WCAG 2.2 AA. |
| NFR-15 | Licensing | Every component's licence recorded and approved; no licence that forbids offering a competing hosted service (see §8.12). |

---

## 6. System Architecture

### 6.1 Layered view

```
┌──────────────────────────────────────────────────────────────────────────┐
│  Clients: Web Portal · CLI · OpenTofu provider · SDKs · Partner APIs     │
└───────────────────────────────┬──────────────────────────────────────────┘
                                │ HTTPS (mTLS internally)
┌───────────────────────────────▼──────────────────────────────────────────┐
│  Edge: API Gateway · WAF · Rate limiting · AuthN token validation        │
└───────────────────────────────┬──────────────────────────────────────────┘
┌───────────────────────────────▼──────────────────────────────────────────┐
│  ASAA CONTROL PLANE  (ASAA-built, stateless services + Postgres + queue) │
│  ┌───────────┐ ┌───────────┐ ┌───────────┐ ┌───────────┐ ┌────────────┐ │
│  │ Resource  │ │ IAM /     │ │ Plan &    │ │ Metering  │ │ Hybrid     │ │
│  │ API &     │ │ Tenancy   │ │ Quota     │ │ & Billing │ │ Placement  │ │
│  │ Workflow  │ │ Policy    │ │ Engine    │ │ Pipeline  │ │ Broker     │ │
│  └─────┬─────┘ └───────────┘ └───────────┘ └───────────┘ └─────┬──────┘ │
│        │  Audit log · Event bus · Secrets · Admin console        │        │
└────────┼─────────────────────────────────────────────────────────┼────────┘
         │ Provider adapters (driver interface)                    │
┌────────▼─────────────────────────┐       ┌───────────────────────▼───────┐
│  OWNED CAPACITY POOL (Region A)  │       │ EXTERNAL CAPACITY POOLS        │
│  Virtualization · SDN · Ceph ·   │       │ Third-party DC / public cloud  │
│  Kubernetes · Managed services   │       │ via their APIs                 │
└──────────────────────────────────┘       └───────────────────────────────┘
         │                                                  │
┌────────▼──────────────────────────────────────────────────▼──────────────┐
│ Cross-cutting: Observability (metrics/logs/traces) · Backup · Security   │
│ monitoring · Config management · CI/CD · Inventory (CMDB)                │
└──────────────────────────────────────────────────────────────────────────┘
```

### 6.2 Key architectural decisions (summary; reasoning in §24)

1. **Thin ASAA control plane over integrated infrastructure engines.** ASAA builds the customer-facing API, tenancy, plans, metering and placement. Integrated engines (cloud stack, Ceph, Kubernetes) do the low-level work.
   - *Trade-off:* adapter code has to be maintained, and some engine features are hidden. In return, ASAA keeps its own product identity, can swap engines later, and gets hybrid placement.
2. **Provider-adapter (driver) model.** Every capacity pool, owned or external, sits behind the same internal interface: `create_instance`, `attach_volume`, `usage_report`, and so on.
   - *Trade-off:* the API ends up at the lowest common denominator. Mitigation: capability flags per pool.
3. **Asynchronous workflow engine.** All mutations are durable workflows with idempotency, retries and compensation.
   - *Trade-off:* more complex than synchronous calls, but it is the only safe model when operations span many systems.
4. **Event-sourced usage records.** Metering events are append-only and immutable. Billing is a projection over them.
   - *Trade-off:* storage volume grows. In return, bills are auditable and can be re-rated.
5. **Region/zone in the data model from day one,** even with a single site. Retrofitting this later is very expensive.

### 6.3 Control-plane components

| Component | Responsibility | Built or integrated |
|---|---|---|
| Resource API | Public REST API, validation, versioning, idempotency | Build. Begins as modules inside the existing Spring Boot modular monolith (ADR-012); extract services only on measured need |
| Workflow engine | Durable orchestration of multi-step operations | Build on PostgreSQL job tables first (ROADMAP Stage 2: async jobs, idempotency, retries); add RabbitMQ when workflows need it, per [TECHNOLOGY-STACK.md](TECHNOLOGY-STACK.md) |
| Tenancy & policy | Org/project model, RBAC/ABAC evaluation | Build the model; integrate a policy engine (OPA or Cedar) |
| Identity | Users, MFA, federation, tokens | Integrate. Keycloak or Spring Security/OIDC, to be evaluated per TECHNOLOGY-STACK.md; no custom identity primitives |
| Plan & quota engine | Plans, limits, feature entitlements | Build |
| Metering pipeline | Collect usage from engines, normalize, store immutable events | Build (thin) in the Spring Boot control plane; RabbitMQ for delivery when volume requires it |
| Rating & invoicing | Prices × usage → invoices; payments | Evaluate Lago (AGPL) / Kill Bill (Apache-2.0) vs build; payment gateway is external |
| Placement broker | Choose capacity pool per policy | Build |
| Admin console | Ops/abuse/capacity tooling | Build |
| Console (web) | Customer and operator UI | Build. React + TypeScript + Vite per TECHNOLOGY-STACK.md; today a static console served by the app (§22.1) |
| Mobile client | Resource status, notifications, secure login | Build. React Native + TypeScript (ROADMAP Stage 5) |
| Audit service | Tamper-evident append-only log | Build on object storage with object lock + hash chaining |

### 6.4 Data stores

- **PostgreSQL** with **Flyway** migrations (HA via Patroni or CloudNativePG later): control-plane state and billing ledger.
- **Message broker** (RabbitMQ, introduced only when workflows need it, per TECHNOLOGY-STACK.md): jobs, events and metering delivery. Kafka is a later option only if measured metering volume outgrows RabbitMQ.
- **Cache** (Redis, only when needed, never a source of truth): rate-limit counters and short-lived coordination.
- **Object storage** (Ceph RGW): audit archive, backups, logs, images.
- **Time-series DB** (Prometheus + long-term store such as VictoriaMetrics or Thanos): metrics.

---

## 7. Infrastructure Architecture

### 7.1 Three infrastructure models

| Model | Role | When |
|---|---|---|
| **A. ASAA-owned** | Core capacity, best unit economics at steady utilization, full control and data sovereignty | R1 lab on existing hardware; production hardware only after the §14 financial gate |
| **B. External** | Burst capacity, geographic reach, specialty hardware (GPU), DR site | R6+ through the hybrid broker; colocation as the step between |
| **C. Hybrid** | One control plane over A + B; placement, inventory, monitoring, migration | R6+ |

**Rule:** no single external provider may hold more than one of: primary data, backups, or DR capacity. This avoids depending on any one external cloud.

### 7.2 Physical topology (target for first production site, R5)

- **Minimum viable production cluster:** 3+ hyperconverged nodes (compute + Ceph storage). Three is the minimum for Ceph monitor quorum and 3-replica data. Five or more is recommended so the cluster can lose one node and still have room to rebuild.
- **Networking:** two top-of-rack switches (redundant; 25 GbE preferred, 10 GbE acceptable for lab). Separate VLANs/VRFs for management, storage, tenant overlay and public traffic. Dedicated out-of-band management network (IPMI/iDRAC/iLO) that is never reachable from the internet.
- **Edge:** two edge routers/firewalls. Upstream transit from at least 2 providers before GA. Own ASN and IP space (RIR membership; APNIC for India) before GA.
- **Power:** dual PSUs on dual power feeds, UPS, generator (colocation provides these).
- **Location:** colocation in a Tier III facility is strongly preferred over an own building until scale justifies otherwise. Building a data center is capital-heavy and outside any near-term scope.

### 7.3 Lab topology (R0–R2; zero new spend)

- The laptop lab in [LOCAL-LAB-AND-MOBILE.md](LOCAL-LAB-AND-MOBILE.md) is the development environment: Windows host, Docker Compose stack, and optional same-Wi-Fi phone access with localhost binding by default.
- KVM-based compute experiments need a Linux host, or WSL2/a Linux VM with hardware virtualization. Any extra existing hardware can join later. Nested virtualization is fine for learning, but not for performance or durability claims.
- Purpose: build the control plane, validate the infrastructure choices in §8, the automation and the runbooks. **Not** for hosting anything important or any customer data.

### 7.4 Logical layout
```
Region (e.g. in-south-1) ─┬─ Zone a ── Racks ── Hosts ── {VMs, containers, OSDs}
                          └─ Zone b  (future second building / room)
Control plane: deployed in each region; global services (IAM, billing) replicated with a primary region.
```

### 7.5 Capacity and overcommit policy (initial proposal)
- vCPU overcommit: shared plans ≤ 4:1; dedicated plans 1:1.
- RAM: no overcommit (1:1). Balloon drivers are not relied on.
- Storage: thin provisioning allowed; alert at 70% raw usage, stop new allocations at 80%. Ceph needs headroom to recover after failures.

---

## 8. Technology Evaluation

### 8.0 Decided stack (from TECHNOLOGY-STACK.md)

These choices are already decided in [TECHNOLOGY-STACK.md](TECHNOLOGY-STACK.md). They are listed only for reference; that document is authoritative.

| Area | Selection |
|---|---|
| Control plane | Java 21 + Spring Boot (modular monolith) |
| Web console / mobile | React + TypeScript + Vite / React Native + TypeScript |
| Metadata and migrations | PostgreSQL + Flyway |
| Messaging / cache | RabbitMQ and Redis, each only when needed |
| Automation, data, AI | Python workers |
| Host agents / low-level | Go when a separate agent is justified; C/C++ only where proven necessary |
| Local lab / CI | Docker Engine + Compose / GitHub Actions |
| Observability | OpenTelemetry + Prometheus + Grafana + Loki |
| API contracts | OpenAPI |

### 8.0.1 How the remaining components are evaluated

TECHNOLOGY-STACK.md lists compute, object storage, identity, secrets and Kubernetes as **"to evaluate before adopting"**. Sections 8.1–8.11 are input to those evaluations, not decisions. Criteria: **maturity, licence fitness for a hosted-service business, security track record, operational complexity, scalability, total cost (including staff time).** Popularity alone is not a criterion.

> Every option below is a *proposal to validate in the lab*. Each becomes a recorded decision only after a prototype and measured evidence, as TECHNOLOGY-STACK.md requires.

### 8.1 Cloud stack / virtualization management

| Option | Licence | Strengths | Weaknesses | Fit |
|---|---|---|---|---|
| **OpenStack** (Nova/Neutron/Cinder/Keystone/Octavia…) | Apache-2.0 | Most complete open IaaS, multi-tenant by design, used by large public/private clouds | High operational complexity; many services; needs a skilled team; upgrades are hard (mitigated by Kolla-Ansible / OpenStack-Helm) | Strong long-term, heavy for a small team |
| **Apache CloudStack** | Apache-2.0 | Single management server, multi-tenant, billing-friendly usage records, simpler than OpenStack, used by service providers | Smaller ecosystem; fewer advanced services | **Strong for initial scope** |
| **OpenNebula** | Apache-2.0 (CE) | Lightweight, simple, edge-friendly | Some enterprise features in paid edition; smaller community | Good alternative |
| **Proxmox VE** | AGPL-3.0 | Very easy to run, good UI, integrated Ceph | Not a multi-tenant public cloud: no tenant self-service, billing or quota model | Good for **internal lab/infra**, not as the customer-facing engine |
| **KubeVirt + Kubernetes** (e.g. Harvester) | Apache-2.0 | One substrate for VMs + containers; cloud-native ops | Multi-tenant VM networking and isolation still need careful design; younger than OpenStack | Promising; evaluate in lab |

**Starting point (TECHNOLOGY-STACK.md):** KVM/libvirt on supported Linux hosts, driven by the Spring Boot control plane through a provider adapter (ROADMAP Stage 3). **KVM/QEMU** is the hypervisor in every option above (GPL-2.0, industry standard).

**Open review point (§25.1, RP-1):** whether the compute adapter should drive libvirt directly or drive a full cloud stack (Apache CloudStack or OpenStack) that already provides multi-tenant networking, volumes, quotas and usage records.
- *Direct libvirt:* simplest for the first prototype; ASAA builds scheduling, networking and storage attachment itself.
- *Full stack underneath:* more to operate on day one, but avoids rebuilding mature IaaS features later.

Suggested approach: keep the provider-adapter interface independent of either option, prototype on libvirt in Stage 3, and run a CloudStack trial before Stage 4 networking work starts.

### 8.2 Container orchestration
| Option | Notes | Fit |
|---|---|---|
| Upstream Kubernetes via **Cluster API** | Standard way to provision per-tenant clusters on IaaS | **Recommended** for managed K8s (R4) |
| **k3s / RKE2** | Lightweight, CNCF-conformant; RKE2 hardened (CIS) | Recommended for internal platform clusters |
| Nomad | BSL licence since 2023 — restricts competing offerings | **Reject** for customer-facing use |

Per TECHNOLOGY-STACK.md, Kubernetes is **not a prerequisite** for the first local release: adopt it only when multi-node orchestration and operational capacity justify it. Early container workloads use containerd/Docker. Later container app hosting (FR-PAS-2) can run on Kubernetes with **Knative** or a thin ASAA build/run layer. Untrusted tenant code must always run in **Kata Containers** or **gVisor**.

### 8.3 Storage
| Option | Licence | Notes | Fit |
|---|---|---|---|
| **Ceph** (RBD block, RGW S3, CephFS) | LGPL-2.1/3 | One system for block, object and file; proven at large scale; self-healing | **Recommended**; needs ≥ 3 nodes and real expertise |
| MinIO | AGPL-3.0 | Simple S3; named in TECHNOLOGY-STACK.md as a candidate, subject to licence and maintenance review | **Review note (RP-2):** in 2025 the community edition was cut back (admin console removed, binary distribution changed), and AGPL obligations apply to a modified, network-exposed service. That review should compare it with Ceph RGW and Garage/SeaweedFS before adoption |
| Garage / SeaweedFS | AGPL / Apache-2.0 | Lightweight S3 alternatives | Watch list; useful for small edge sites |
| Local LVM / ZFS | Various | Simple, fast | Lab only; no HA |

### 8.4 Networking (SDN)
| Option | Notes | Fit |
|---|---|---|
| **OVN / Open vSwitch** | Mature overlay, used by OpenStack and others; supports security groups, NAT, L3 | **Recommended** for IaaS tenant networks |
| CloudStack native (VLAN/VXLAN + virtual routers) | Simpler, comes with CloudStack | Acceptable if CloudStack is chosen |
| **Cilium** (eBPF) | Kubernetes networking + network policy + observability | **Recommended** inside K8s clusters |
| **FRRouting** (BGP) | Edge routing, anycast, own ASN | Recommended at edge |
| **HAProxy / Envoy** | L4/L7 load balancing for LBaaS | Recommended |
| **PowerDNS** (Authoritative + Recursor) | DNS hosting with API | Recommended for FR-NET-6 |

### 8.5 Identity and access
| Option | Licence | Fit |
|---|---|---|
| **Keycloak** | Apache-2.0 | Candidate in TECHNOLOGY-STACK.md. Full IdP (MFA, federation, admin UI). The separate Configuration project has a realm setup; per PROJECT-INTEGRATION-BOUNDARIES.md that is experience to learn from, not code to copy. |
| **Spring Security + OIDC** | Apache-2.0 | Candidate in TECHNOLOGY-STACK.md. Native to the control plane, but needs an external OIDC provider for MFA and federation |
| Zitadel / Authentik | Apache-2.0 / MIT-style + EE | Fallback alternatives |
| Policy engine: **OPA** (Apache-2.0) or **Cedar** (Apache-2.0) | — | Cedar is purpose-built for RBAC+ABAC authorization and analyzable; OPA is broader. Evaluate both in R1. |

### 8.6 Secrets and keys
| Option | Licence | Fit |
|---|---|---|
| **OpenBao** (Linux Foundation fork of Vault) | MPL-2.0 | **Recommended** |
| HashiCorp Vault | BSL 1.1 | **Reject** for a cloud provider: the BSL restricts offering competing hosted services |
| HSM | Hardware cost | Future; a software KMS backed by OpenBao until then |

### 8.7 Infrastructure as code and config management
| Option | Licence | Fit |
|---|---|---|
| **OpenTofu** | MPL-2.0 | **Recommended**; also the target for ASAA's own customer-facing provider |
| Terraform | BSL 1.1 | Reject for internal use as a provider business; still publish a provider compatible with it for customers |
| **Ansible** | GPL-3.0 | Recommended for host config; Python-based, consistent with the Python automation choice in TECHNOLOGY-STACK.md |
| **Argo CD / Flux** | Apache-2.0 | GitOps for Kubernetes workloads, only once Kubernetes is adopted |

### 8.8 Observability
| Concern | Recommendation | Licence note |
|---|---|---|
| Metrics | Prometheus + VictoriaMetrics or Thanos for long-term | Apache-2.0 |
| Logs | Loki or OpenSearch | Loki is AGPL-3.0 (fine for internal use; review before exposing as a customer service); OpenSearch Apache-2.0 |
| Traces | OpenTelemetry + Tempo or Jaeger | Apache-2.0 / AGPL |
| Dashboards | Grafana | AGPL-3.0; fine internally, review before customer exposure |
| Alerting | Alertmanager | Apache-2.0. The ASAA project's alert rules and runbook pairing is a useful pattern to follow (no files copied). |

The core of this stack (OpenTelemetry, Prometheus, Grafana, Loki) is already selected in TECHNOLOGY-STACK.md, to be introduced incrementally. The licence notes above matter only if any of them is later offered to customers as a service.

### 8.9 Messaging / event bus

| Option | Fit |
|---|---|
| **RabbitMQ** (MPL-2.0) | **Selected** in TECHNOLOGY-STACK.md, introduced only when workflows need it. Before then, PostgreSQL job tables. |
| Apache Kafka (Apache-2.0) | Later option only if measured metering/event volume outgrows RabbitMQ (RabbitMQ Streams is the intermediate step) |
| Redpanda (BSL) | Avoid: BSL licence (§8.12) |

### 8.10 Billing
| Option | Licence | Notes |
|---|---|---|
| **Build thin rating on immutable usage events** | — | Billing is a core differentiator (transparency). Pricing logic should stay ASAA-owned. |
| Kill Bill | Apache-2.0 | Mature subscription billing; Java; can handle invoicing and payments while ASAA does metering and rating |
| Lago | AGPL-3.0 | Modern usage-based billing; AGPL review required |
| Payment gateway | External (e.g. Razorpay, Stripe) | Transaction fees only; no subscription. Needs legal entity, KYC, tax registration. **Paid service: needs approval.** |

**Proposal:** ASAA builds metering and rating in the Spring Boot control plane. Kill Bill (also Java) is the natural candidate for invoices and payments, or that part is built too if it stays small. ROADMAP.md places billing in Stage 6, only after service usage is measurable; decide then.

### 8.11 Backup
Velero (K8s), Kopia/Restic (files), Ceph RBD snapshots + rbd-mirror (block), pgBackRest or CloudNativePG Barman (Postgres). All Apache/MIT/GPL. No paid components.

### 8.12 Licensing policy (critical for a cloud provider)
1. **Allowed by default:** Apache-2.0, MIT, BSD, MPL-2.0, LGPL, GPL-2.0/3.0 for components that are not modified and distributed.
2. **Review required:** AGPL-3.0. If ASAA modifies an AGPL component and exposes it over a network, ASAA must publish those modifications. That is acceptable for internal tools; decide case by case for customer-facing services.
3. **Rejected for core:** BSL, SSPL, Elastic License, Commons Clause, and any "source-available" licence that restricts competing hosted offerings. These licences are aimed squarely at cloud providers.
4. Record every adopted component and its licence in an approval ledger kept in this repository, with the CycloneDX SBOM from each build as evidence.

---

## 9. Build vs. Integrate Decisions

| Area | Decision | Reasoning |
|---|---|---|
| Hypervisor, SDN, distributed storage, K8s | **Integrate** | Decades of engineering; building these adds no customer value and adds large security risk |
| Identity provider core (login, MFA, federation) | **Integrate** (Keycloak or Spring Security/OIDC, per TECHNOLOGY-STACK.md evaluation) | Security-critical, standards-heavy, mature OSS exists |
| Tenancy model, IAM policy model, roles | **Build** on top | Defines the product's UX and ABAC semantics |
| Public API, CLI, OpenTofu provider, SDKs | **Build** | This is the product surface and brand |
| Portal | **Build** | Differentiation through simplicity and cost transparency |
| Plan & quota engine | **Build** | Core to the pricing strategy and segment packaging |
| Metering & rating | **Build** | Trust and transparency differentiator |
| Invoicing / payments | **Integrate** | Tax and payment compliance are commodity but complex |
| Hybrid placement broker | **Build** | Main technical differentiator vs. single-vendor clouds |
| Observability stack | **Integrate** | Commodity |
| Audit log service | **Build (thin)** on object lock | Needs tight coupling with the IAM model |
| Managed DB operators | **Integrate** (CloudNativePG, etc.) + build lifecycle UX | Operators are mature; packaging is the product |
| SaaS apps | **Integrate** OSS apps first; build only ASAA-specific apps | Fastest path; licence-check each |

---

## 10. Service Catalogue

Status key: **Planned** = in roadmap with phase; **Future** = strategic category, no phase yet. **No service exists today.**

| Category | Service | Status | Target phase |
|---|---|---|---|
| IaaS | Virtual Machines (shared + dedicated vCPU) | Planned | R1 lab / R3 beta |
| IaaS | Block Storage Volumes + Snapshots | Planned | R1 / R3 |
| IaaS | Object Storage (S3-compatible) | Planned | R2 / R3 |
| IaaS | Private Networks (VPC), Security Groups | Planned | R1 / R3 |
| IaaS | Public IPv4/IPv6, IPAM | Planned | R3 |
| IaaS | Load Balancers (L4/L7) | Planned | R3 |
| IaaS | Firewall (network-level) | Planned | R3 |
| PaaS | Container Apps (deploy from image/Git) | Planned | R3 |
| PaaS | Container Registry | Planned | R3 |
| PaaS | Managed PostgreSQL | Planned | R3 |
| PaaS | Managed Kubernetes | Planned | R4 |
| PaaS | Managed Cache (Valkey) | Planned | R4 |
| PaaS | CI/CD integrations | Planned | R4 |
| PaaS | API Management | Future | R6+ |
| SaaS | ASAA ecosystem apps (portal, JARVIS services, Templates) | Planned (internal) | R2 |
| SaaS | One-click template marketplace | Planned | R4 |
| SaaS | File management / sharing | Future | R5+ |
| SaaS | Collaboration / productivity suite | Future | R6+ |
| Platform | IAM (users, roles, SSO, service accounts) | Planned | R2 / R5 SSO |
| Platform | DNS hosting | Planned | R4 |
| Platform | Backup & snapshot policies | Planned | R3 |
| Platform | Disaster recovery (cross-site) | Future | R6+ |
| Platform | Monitoring & alerts (customer-facing) | Planned | R3 / R5 |
| Platform | Secrets / KMS (customer-facing) | Future | R6 |
| Future | CDN & edge | Future | R8+ |
| Future | GPU compute / AI-ML infrastructure | Future | R7+ (likely external capacity first) |
| Future | Security & compliance services | Future | R7+ |
| Future | Developer platform (IDE, preview envs) | Future | R7+ |

---

## 11. Customer Categories

| Segment | Typical needs | Default limits (initial proposal; tune in beta) | Security policy | Pricing model direction |
|---|---|---|---|---|
| Individual | Personal sites, small apps | 1 project, small VM shapes, low egress cap | MFA required; strict abuse limits | Free tier + small pay-as-you-go |
| Students / developers | Learning, sandboxes | Time-boxed credits; no public SMTP | Verified education identity for credits | Education credits |
| Freelancers | Client projects | Multiple projects; moderate quotas | MFA; per-project billing | Pay-as-you-go, client billing exports |
| Startups | Production apps, managed DB, containers | Raised quotas on request; support | SSO optional | Pay-as-you-go + startup credits program |
| Small business | Hosting, backup, file services | Business support hours | Org policies, audit log | Monthly plans with included usage |
| Medium business | Multiple teams, compliance needs | Higher quotas, sub-accounts | SSO, ABAC, audit export | Plans + volume tiers |
| Large enterprise | Hybrid, dedicated capacity, SLA | Custom | SSO/SCIM, private connectivity, customer-managed keys | Committed-spend contracts |
| Government / institutional | Data locality, certification | Custom; isolated capacity | Certifications required (e.g. MeitY empanelment in India) | Tender / contract. **Not addressable until certified.** |

**Anti-abuse note:** free tiers on clouds attract crypto-mining, spam and phishing hosting. The free tier must launch with identity verification, a card or verified-phone check, egress caps, a block on outbound SMTP port 25 by default, and automated anomaly detection (FR-ADM-4).

---

## 12. Subscription and Pricing Model

> **No prices are set in this document.** Prices need the §14 cost model filled with real quotes and measured utilization.

### 12.1 Plan architecture
A **plan** is data, not code. It contains:
- `quotas`: max vCPU, RAM, storage, IPs, projects, clusters, and so on.
- `included_usage`: free allowance per meter per billing period.
- `rates`: price per meter unit beyond the included allowance (rate cards are versioned and effective-dated).
- `entitlements`: feature flags (SSO, SLA tier, support tier, dedicated hosts).
- `commitment`: none / monthly / annual committed spend.
- `overrides`: per-customer custom values (enterprise).

### 12.2 Plan ladder (structure only)
`Free → Individual → Developer → Startup → Business → Enterprise → Custom Infrastructure`

### 12.3 Meters (initial)
vCPU-seconds (by class), RAM GB-seconds, block storage GB-month (by class), snapshot GB-month, object storage GB-month, object requests, public egress GB, public IPv4 hours, LB hours, managed DB instance-hours, support tier.

### 12.4 Rules
- Upgrades take effect immediately with proration. Downgrades take effect at the period end, or immediately if the customer is within the new quotas.
- Usage over a hard cap is **blocked**, never silently billed.
- Price preview appears in the portal and API before any create or resize action.
- Rate-card changes require 30+ days' notice. Existing commitments are honoured.
- Public price list. No egress pricing surprises; egress transparency is a deliberate differentiator.

### 12.5 Pricing method (to execute in R3–R4)
1. Fully loaded unit cost per meter = (hardware amortization + colo + power + bandwidth + licences + staff share + overhead) ÷ sellable units at target utilization.
2. Target gross margin per segment.
3. Compare with market rates for each segment (hyperscalers and regional/budget providers). ASAA will not win on price against hyperscalers' scale; compete on transparency, locality and support (§21).

---

## 13. Security Architecture

### 13.1 Principles
Zero trust: no implicit trust from network location. Least privilege. Defence in depth. Secure defaults. Everything audited. Assume breach.

### 13.2 Control matrix

| Domain | Controls |
|---|---|
| **Identity** | MFA mandatory for all humans (phishing-resistant WebAuthn for staff); short-lived tokens; service accounts with scoped, expiring credentials; no shared accounts. |
| **Authorization** | RBAC + ABAC evaluated centrally (OPA/Cedar); deny by default; every decision logged; periodic access reviews. |
| **Tenant isolation** | KVM hardware virtualization per VM; per-tenant overlay networks (OVN) with no cross-tenant routing by default; per-tenant Ceph pools/namespaces + cephx keys; tenant containers in Kata/gVisor; per-tenant K8s clusters (no shared-cluster multi-tenancy for untrusted tenants). |
| **Network** | Segmented management, storage, tenant and public planes; OOB management isolated; staff access only through an identity-aware proxy / bastion with session recording; mTLS between control-plane services. |
| **Encryption in transit** | TLS 1.3 externally; mTLS internally (SPIFFE/SPIRE or service-mesh-issued certs); Ceph msgr2 secure mode. |
| **Encryption at rest** | Disk-level (LUKS / dm-crypt) on all storage nodes; per-tenant keys for volumes/buckets via KMS (OpenBao) in later phases; customer-managed keys for enterprise (R6+). |
| **Secrets** | OpenBao; no secrets in Git (reuse organization's secret-scanning gate); automatic rotation; dynamic DB credentials. |
| **Supply chain** | Signed images (Sigstore/cosign), SBOMs (CycloneDX/SPDX), pinned dependencies, approval ledger, reproducible builds where practical, SLSA level targets per phase. |
| **Host hardening** | CIS benchmarks, minimal OS, secure boot where available, firmware update policy, immutable/rebuildable nodes. |
| **Vulnerability management** | Continuous scanning (Trivy/Grype), patch SLAs: critical 72 h, high 14 days, medium 30 days; hypervisor/kernel live-patch or rolling reboots. |
| **Monitoring & detection** | Centralized security logs; Falco / Wazuh (open source) for runtime/host detection; alerting on privilege escalation, cross-tenant access attempts, unusual egress. |
| **Audit** | Append-only, hash-chained audit log stored with object lock; retention ≥ 1 year (tunable per compliance needs); customer-exportable. |
| **Backup protection** | Immutable backups (object lock), separate credentials and admin domain from production, offline/off-site copy, quarterly restore tests. |
| **Incident response** | Defined severity levels, on-call, IR runbooks, customer notification process. CERT-In requires certain incidents to be reported within 6 hours; build this into the process. Post-incident reviews. |
| **Compliance readiness** | Map controls to ISO 27001 / SOC 2 from R2; DPDP Act and GDPR assessment before R3; MeitY empanelment and data-localization requirements assessed before targeting government. |
| **Abuse & trust/safety** | Signup risk scoring, egress anomaly detection, takedown and suspension workflow, legal contact (abuse@). |

### 13.3 Threat model (top threats to design against)
1. Cross-tenant escape (hypervisor or container breakout) → hardware virtualization, patching, sandboxed runtimes.
2. Control-plane compromise → strong isolation of the control plane, break-glass only, no direct DB access, signed deployments.
3. Credential theft (staff or customer) → phishing-resistant MFA, short-lived tokens, anomaly detection.
4. Supply-chain compromise → signing, SBOMs, pinned and approved dependencies.
5. Ransomware / destructive insider → immutable backups, dual approval for destructive admin actions.
6. Abuse of free resources → anti-abuse controls in §11.
7. Data-locality violation → placement policy enforcement plus audit.

---

## 14. Financial Feasibility Analysis

### 14.1 Hard constraint
**No additional investment until the initial ASAA platform foundation is established.** No paid infrastructure, subscription, domain, hardware, colocation or payment provider is activated without explicit owner approval.

### 14.2 Cost-by-phase structure

| Phase | Essential cost | Optional | Spend allowed without approval |
|---|---|---|---|
| R0 Planning | None (staff time only) | — | **₹0 / $0** |
| R1 Lab | Electricity on existing hardware | Second-hand lab servers, switch | **₹0 / $0**. Any purchase needs approval. |
| R2 Internal | Existing hardware; possibly 1 public IP / small VPS for ingress | Domain for cloud brand | Needs approval for any paid item |
| R3 Private beta | Production-grade hardware or rented bare metal, colo or hosted servers, bandwidth, backups off-site, legal review | Support tooling | Needs approval and a business case |
| R4 Paid beta | Payment gateway (per-transaction fees), tax registration, legal terms, insurance | Marketing | Needs approval |
| R5 GA | Redundant transit, own IP space/ASN, security assessment / pentest, on-call staffing | Certifications | Needs approval |
| R6+ | Second site, certifications (ISO 27001/SOC 2 audits), enterprise sales | GPU capacity | Needs approval |

### 14.3 Cost categories to estimate before R3 (gather real quotes; do not guess)
- **CapEx:** servers (CPU, RAM, NVMe/SSD/HDD), switches, routers/firewalls, cables, spares (N+1).
- **Colo OpEx:** rack space, power (per kW), cross-connects, remote hands.
- **Network OpEx:** IP transit (per Mbps commit), IPv4 address lease/purchase (expensive and rising), RIR membership.
- **Software:** target ₹0 in licences. Budget for optional support contracts only if risk demands them.
- **People:** the largest real cost. Running a public cloud needs 24×7 on-call, which realistically means at least 4–6 engineers for a single region at GA. Note this explicitly as a feasibility risk.
- **Compliance & legal:** terms of service, privacy policy, DPA, audits, insurance.
- **Payment & tax:** gateway fees, GST compliance.

### 14.4 Break-even model (template)
```
Monthly fixed cost  F = colo + transit + staff + amortized hardware + compliance
Contribution per unit c = price per unit − variable cost per unit (power, bandwidth, payment fees)
Break-even sellable units  = F / c
Required utilization        = break-even units / total sellable capacity
```
**Feasibility rule:** proceed to R3 hardware investment only if the plan reaches break-even utilization at ≤ 60%, using realistic demand evidence (internal ASAA workloads + a signed beta waitlist).

### 14.5 Sustainability strategy
1. **Internal use first.** The read-only project view serves ASAA immediately. Projects whose owners opt in can move to ASAA Cloud hosting, replacing external hosting; those savings count as the first revenue. No project is forced to depend on the cloud.
2. **Asset-light growth.** Rent dedicated servers or colocate before buying a facility. Use external capacity for burst traffic and GPUs.
3. **Niche before breadth.** Win a segment (e.g. Indian SMBs and developers wanting local data, simple pricing and local support) before expanding.
4. **Services revenue.** Managed hosting and migration services for ASAA ecosystem customers can fund the platform early.
5. **Open-source leverage.** Zero licence spend, but contribute upstream to reduce the cost of maintaining forks.

---

## 15. Testing Strategy

| Level | What | Tooling (OSS) | Gate |
|---|---|---|---|
| Unit / slice | Control-plane logic, plan engine, rating, controllers | JUnit 5 + Spring Boot Test (`@WebMvcTest` API test exists); JaCoCo for coverage | ≥ 80% line coverage on billing/IAM modules |
| Persistence | Schema migrations, repository queries | Flyway (selected) + Testcontainers PostgreSQL | Every PR touching persistence |
| Contract | Public API vs OpenAPI; adapter interface | Schemathesis / Pact | Every PR |
| Integration | Control plane ↔ engines in ephemeral lab env | CI-provisioned lab (nested virt) | Every merge to main |
| End-to-end | Web console, mobile client and CLI journeys | Playwright (web); Detox or Maestro (React Native) | Nightly + pre-release |
| Billing correctness | Synthetic usage → expected invoice; replay tests | Golden datasets | Every release; 0 variance |
| Security | SAST, dependency/SBOM scan, container scan, DAST, IaC scan | Semgrep, Trivy, OWASP ZAP, Checkov | Block on critical/high |
| Tenant isolation | Automated cross-tenant access attempts (network, storage, API) | Custom suite | Every release, mandatory |
| Performance / scale | API load, provisioning storms, Ceph throughput | k6, fio, Rally (if OpenStack) | Before each phase gate |
| Chaos / resilience | Kill nodes, disks, switches, control-plane pods | Chaos Mesh / LitmusChaos + manual game days | Quarterly from R4 |
| DR | Full restore of control plane and sample tenant data | Runbook drills | Quarterly; required for R5 |
| Upgrade | Rolling upgrades of engines without tenant downtime | Staging cluster | Before every engine upgrade |
| Penetration test | External assessment | Third party (paid; needs approval) | Before R5 GA |

---

## 16. DevOps and Deployment Strategy

- **Repository:** `ASAA1229/cloud` holds the control plane, console and, later, infrastructure code. Follow existing ASAA conventions: working branch (`fix-<topic>`) → PR into `new`, no direct merges by automation.
- **CI:** GitHub Actions, per TECHNOLOGY-STACK.md (`.github/workflows/ci.yml` runs `verify` on Java 21). Planned additions, in order: dependency vulnerability scanning, container image scanning, OpenAPI contract checks, signed artifacts. Pipeline shape: lint → unit → integration → contract → security scans → build signed artifacts → publish. GitHub Actions minutes are free within the account's quota; any paid runner or minutes need approval.
- **Promotion:** `new` → `dev` → `main`, never skipping a stage, with CI and review at each stage (ROADMAP.md).
- **CD:** GitOps (Argo CD/Flux) for everything on Kubernetes; Ansible / Kolla-Ansible / CloudStack automation for hosts, driven from Git with pull-request approvals.
- **Environments:** local laptop lab (Compose) → `staging` (small real cluster, same topology as prod) → `prod`. Configuration is layered per environment via Spring profiles and environment variables; secrets never in Git.
- **Release strategy:** control-plane services ship with canary + automatic rollback on SLO burn. Infrastructure engines get rolling, host-by-host upgrades with live migration. Never upgrade two availability-critical layers in the same window.
- **Change management:** every production change goes through a PR with a reviewer; emergency changes are logged and reviewed afterwards. Change freezes around major launches.
- **Artifacts:** an internal OCI registry (Harbor, Apache-2.0) with image signing and vulnerability scanning.

---

## 17. Monitoring and Operations Strategy

- **SLOs first:** define SLIs (API availability, provision latency, storage durability, network packet loss) and alert on error-budget burn, not raw thresholds.
- **Telemetry:** OpenTelemetry everywhere, with one structured log schema, and every alert paired with a runbook (the same pattern the ASAA project uses).
- **Layers monitored:** hardware (IPMI/Redfish, SMART), hypervisor, Ceph health/PG states, OVN, Kubernetes, control plane, billing pipeline lag, security events, customer-facing synthetic checks.
- **On-call:** none needed in R1–R2 (internal). From R4 onward, a rota with paging is required. 24×7 coverage from R5 GA (staffing is a gating risk).
- **Incident management:** severity levels SEV1–SEV4, incident commander role, status page updates (self-hosted, e.g. Upptime/Cachet-class OSS), blameless postmortems within 5 business days.
- **Capacity management:** weekly capacity review. Order hardware when projected utilization will cross 70% within the procurement lead time.
- **Runbooks:** every alert links to a runbook. Runbooks are tested in game days.
- **CMDB / inventory:** NetBox (Apache-2.0) for racks, devices, IPs, cables. It is the source of truth for IPAM and automation.

---

## 18. Backup and Disaster Recovery Plan

### 18.1 What is protected

| Asset | Method | RPO | RTO | Copies |
|---|---|---|---|---|
| Control-plane DB (incl. billing ledger) | Continuous WAL archiving + daily base backup (pgBackRest/Barman) | ≤ 5 min | ≤ 4 h | 3 (local, off-site, immutable) |
| Audit log | Object-lock bucket + off-site replication | ~0 | ≤ 24 h | 2+ |
| Infrastructure config (Git, IaC, secrets backup) | Git mirrors + encrypted OpenBao snapshots | ≤ 1 h | ≤ 4 h | 3 |
| Customer volumes | Customer-scheduled snapshots (FR-BKP-1); optional off-site copy (R6) | Customer-defined | Customer-defined | Per plan |
| Customer managed DBs | Automated daily + PITR (FR-BKP-2) | ≤ 5 min | ≤ 4 h | 2+ |
| Object storage | 3× replication or EC within site; cross-site replication optional (R6) | — | — | Per class |

### 18.2 Principles
- **3-2-1-1-0:** 3 copies, 2 media, 1 off-site, 1 immutable/offline, 0 errors on restore verification.
- Backups use a separate administrative domain and credentials from production.
- **A backup that has not been restored is not a backup.** Run automated restore tests weekly and full DR drills quarterly.

### 18.3 Disaster scenarios and responses

| Scenario | Response |
|---|---|
| Disk / host failure | Ceph self-heals; VMs restart elsewhere (HA) |
| Rack / switch failure | Redundant ToR; failure domains spread across racks |
| Full site loss (pre-second-site) | Rebuild control plane from off-site backups onto external capacity. Customer data restored only where the customer bought off-site backups. Be honest about this in terms of service. |
| Control-plane corruption | PITR restore; workflows are idempotent, so reconcile engine state with the DB |
| Ransomware / malicious admin | Restore from immutable copies; dual-control on deletion of backups |
| Billing pipeline loss | Re-derive from immutable usage events |

---

## 19. Development Roadmap and Phase Gates

The engineering work and its checklists are in [ROADMAP.md](ROADMAP.md) (Stages 0–6); that document is authoritative for what gets built and in what order. This section adds the **business release gates**: the evidence needed before the platform may be opened to more users or start charging.

> Durations are rough ranges that assume a small team. Work beyond Stage 0 needs explicit owner authorization.

| Release | Goal | ROADMAP.md stages | Indicative duration | Exit gate (all must be met, with evidence) |
|---|---|---|---|---|
| **R0 Planning & foundation** (current) | Baseline, cost model inputs, owner review; Stage 0 console foundation | Stage 0 | Ongoing | Owner approves this baseline; Stage 0 checklist complete (Maven verification, Compose startup/health/persistence, safe LAN access) |
| **R1 Lab** | Secure control-plane foundation; infrastructure components evaluated in the lab (§8 review points) | Stage 1 | 2–4 months | Identity/MFA/tenancy/RBAC with isolation tests passing; threat model reviewed; RP-1…RP-3 decided |
| **R2 Internal Platform** | Resource control plane; first compute and storage prototypes; metering (no money); read-only ASAA project view | Stages 2–3 | 4–6 months | Failure-recovery tests pass; DR restore drill passed; security review of control plane |
| **R3 Private Beta** | Self-service console, free tier, quotas, networking, app hosting; invited users | Stage 4 (+ Stage 5 as available) | 4–6 months | Legal (ToS/privacy/DPA) ready; anti-abuse live; DPDP assessment done; **hardware/colo investment approved** |
| **R4 Paid Beta** | Billing, payments, plans, support | Stage 6 (metering, billing) | 3–6 months | 0 billing variance for 2 cycles; support SLAs met; on-call rota working |
| **R5 GA (single region)** | SLA, status page, pentest, 24×7 ops | Stage 6 (HA, DR, security, release gates) | 3–6 months | External pentest with no open high findings; 3 months of measured SLO data; quarterly DR drill passed |
| **R6 Hybrid & Enterprise** | Hybrid broker GA, SSO/SCIM, second site, VPN | Beyond ROADMAP.md | 6–12 months | Second site live; cross-site DR drill passed; ISO 27001 readiness assessment |
| **R7+ Expansion** | GPU/AI, certifications, more regions, marketplace | Long-term catalogue | Ongoing | Per-initiative business case |

---

## 20. Risk Register

Likelihood (L) / Impact (I): 1 low – 5 high. Score = L × I.

| ID | Risk | L | I | Score | Mitigation | Owner |
|---|---|---|---|---|---|---|
| R-01 | Team too small to operate a 24×7 public cloud | 5 | 5 | 25 | Phase gates; internal-only until staffing exists; managed/hosted bare metal to offload hardware ops | Owner |
| R-02 | Capital needed for production hardware/colo exceeds what ASAA can fund | 4 | 5 | 20 | Zero-spend R0–R2; break-even rule (§14.4); rented bare metal before buying | Owner |
| R-03 | Cloud work distracts from V1 of existing projects | 4 | 4 | 16 | Cloud stays in planning/backlog until authorized; no repo changes | Owner |
| R-04 | Cross-tenant security breach | 2 | 5 | 10 | §13 isolation controls; isolation test suite; pentest before GA | Security lead (TBD) |
| R-05 | Licence change in a core OSS dependency (as with Vault, Terraform, MinIO, Redis) | 3 | 4 | 12 | Licence policy §8.12; prefer foundation-governed projects (LF, CNCF, Apache, OpenInfra); keep fork option | Architecture lead (TBD) |
| R-06 | Operational complexity of OpenStack/Ceph overwhelms team | 4 | 4 | 16 | Lab bake-off; choose simplest viable stack; training; automation | Platform lead (TBD) |
| R-07 | Free-tier abuse (mining, spam, phishing) damages IP reputation | 4 | 4 | 16 | Verification, egress caps, SMTP block, anomaly detection | Ops |
| R-08 | Billing errors damage trust | 3 | 4 | 12 | Immutable usage events, reconciliation, golden tests | Billing lead (TBD) |
| R-09 | Regulatory non-compliance (DPDP, CERT-In 6 h reporting, GST) | 3 | 5 | 15 | Legal review before R3; incident process includes CERT-In | Owner / legal |
| R-10 | IPv4 scarcity and cost | 4 | 3 | 12 | IPv6-first design; NAT gateways; IPv4 as paid add-on | Network |
| R-11 | Hyperscaler price competition | 5 | 3 | 15 | Compete on transparency, locality, support, ecosystem; not on raw price | Owner |
| R-12 | Single-site data loss before second site exists | 2 | 5 | 10 | Off-site immutable backups; honest ToS; second site in R6 | Ops |
| R-13 | Vendor lock-in to one external provider in hybrid | 3 | 3 | 9 | Adapter model; "no single provider holds two of primary/backup/DR" rule | Architecture |
| R-14 | Key-person dependency | 4 | 4 | 16 | Everything as code; runbooks; pair operations | Owner |
| R-15 | Overstating capabilities publicly | 2 | 4 | 8 | Evidence-based status (§23); no public launch before R5 gate | Owner |
| R-16 | Code or plans diverge between contributors (two people documenting/building in parallel) | 3 | 3 | 9 | One authoritative document per topic (see the table at the top); fetch and rebase before every change; review points (§25.1) instead of silent overrides | Owner |
| R-17 | Framework or dependency past open-source support | 3 | 3 | 9 | Track support windows; Spring Boot 4.2 upgrade proposed in PR #2 (§22.1); SBOM per build | Platform lead (TBD) |

---

## 21. Future Expansion Roadmap and Competitive Strategy

### 21.1 How ASAA can realistically compete
Hyperscalers win on breadth, global footprint and economies of scale. ASAA cannot beat them head-on, and should not try to in the first years. Regional and specialist clouds have succeeded with **focus**:

1. **Transparency as product:** simple price list, hard caps, price preview, no egress surprises.
2. **Locality and sovereignty:** in-country data residency, local support and billing in local currency and tax, DPDP alignment.
3. **Hybrid without lock-in:** a single control plane that also manages external capacity, which hyperscalers have little incentive to offer.
4. **Ecosystem integration:** ASAA portal, JARVIS assistant and Templates as built-in value (e.g. assistant-driven operations, one-click templates).
5. **Developer and SMB simplicity:** a narrower, well-designed service set beats 200 complex services for these segments.

### 21.2 Expansion stages (after R5)
| Stage | Additions |
|---|---|
| E1 | Second zone/site; cross-site DR; enterprise SSO/SCIM; customer-managed keys |
| E2 | Certifications (ISO 27001, SOC 2; MeitY empanelment for government); compliance services |
| E3 | GPU/AI infrastructure (start via external GPU capacity in hybrid broker; own GPUs only with a proven demand case) |
| E4 | Additional regions (domestic first, then international); CDN/edge via partners, then own PoPs |
| E5 | Marketplace for third-party software; partner/reseller program |
| E6 | Advanced PaaS (serverless functions, data/analytics services, API management) |

---

## 22. Repository State and Relationship With Existing ASAA Projects

### 22.1 Current state of `ASAA1229/cloud` (observed 2026-12-12)

> **Superseded snapshot.** This section records the repository as it was on 2026-12-12 and is kept for history. For the current state see [IMPLEMENTATION-REPORT.md](IMPLEMENTATION-REPORT.md) and [REQUIREMENTS-TRACEABILITY.md](REQUIREMENTS-TRACEABILITY.md). As of 2026-12-19: PR #2 and the Stage 1 work are merged (Spring Boot 4.2, Keycloak, organizations/projects/roles, audit, rate limits); Stage 2 provisioning with a simulated provider, async operations and quotas is on `new`; `dev` and `main` exist; a free-tier hosted preview of `main` runs on Render/Vercel.

On branch `new` (head `0c6fba8`):

| Item | State | Status per §23 |
|---|---|---|
| Java 21 / Spring Boot 3.4.5 modular monolith (`cloud-console` 0.1.0-SNAPSHOT) | Present | Implemented but unverified |
| `GET /api/v1/platform/overview`: read-only, static service list (identity/compute/storage/network = `planned`, monitoring = `foundation`) | Present | Implemented but unverified |
| Static responsive console (HTML/CSS/JS) served by the app | Present | Implemented but unverified |
| Actuator health/readiness (`/actuator/health`) | Present | Implemented but unverified |
| Dockerfile + Docker Compose (PostgreSQL 16; localhost binding by default, opt-in LAN binding via `ASAA_CLOUD_BIND_ADDRESS`) | Present | Implemented but unverified |
| PostgreSQL datasource with `ddl-auto: validate`; no entities or migrations yet | Present | Partially completed |
| `@WebMvcTest` API contract test | Present | Implemented but unverified on `new` (see PR #2) |
| GitHub Actions workflow (`verify` on push to `new`/`dev`/`main`) | Present | Implemented but unverified on `new` |
| Stack, roadmap, architecture, lab/mobile and integration-boundary documents | Present | Completed (as documents) |
| Authentication, tenancy, any cloud resource service, mobile client | None | Not started |

**Proposed in PR #2 (open, not merged):**
- Spring Boot 4.2.0 (3.4 and 3.5 are past open-source support).
- Maven Wrapper with pinned, checksum-verified Maven.
- Extended API test, plus a full-app Testcontainers integration test.
- CycloneDX SBOM.
- CI also runs on PRs into `new` and keeps test reports.
- Removes the duplicate `readme.md`, which collides with `README.md` on Windows/macOS.

Evidence: PR #2's CI run passed (3/3 unit tests, 4/4 integration tests on Spring Boot 4.2.0 + PostgreSQL 16). Once merged, the corresponding ROADMAP Stage 0 item "Run Maven verification and resolve any failures" is backed by CI evidence. Compose startup/persistence and LAN access remain to be verified.

### 22.2 Existing ASAA projects

Observed from a read-only look at the workspace on 2026-12-12. **None of these repositories was modified.**

[PROJECT-INTEGRATION-BOUNDARIES.md](PROJECT-INTEGRATION-BOUNDARIES.md) governs all of this. Integration starts read-only (metadata, CI status, published health endpoints). No source is copied, and no project's workflows, credentials or files are changed. "Opportunity" below means an idea or a published interface, never shared code.

| Project | What exists (observed) | Integration opportunity for ASAA Cloud |
|---|---|---|
| **ASAA** (`@asaa/portal`, v0.1.0) | Vite portal, `apps/ap-api`, Docker/nginx deploy, Jenkins, monitoring alerts, runbooks, log schema, performance budget | Read-only CI/health view; monitoring/runbook conventions as a pattern; optional hosting if its owner opts in |
| **JARVIS** (`jarvis-core`, v0.1.0) | Core assistant, Android app, browser and VS Code extensions, knowledge base, perf/compat suites | Future "assistant for cloud operations" through a published API (natural-language status and troubleshooting); optional hosting if its owner opts in |
| **Templates** (`asaa-templates`, v0.1.0) | Apps (api/web), catalogue, contracts package, tools | One-click template marketplace (FR-SAS-4) through its published catalogue/API |
| **Configuration** | Identity (realm + compose), policy (approved dependencies, audit, data-locality, install/import policies), environments, platform server/web, agent | Ideas only: identity-realm experience, dependency-approval ledger and data-locality policy concepts |
| **Portfolio** | TanStack Start site, Playwright e2e, Cloudflare Wrangler config | Public marketing/status presence later; e2e test patterns |
| **organization** (`@asaa/organization-governance`) | Governance registry, validators, evidence, secret-scan allowlist, dashboard | Governance gates, evidence-based status tracking (§23), secret-scanning policy |

Cloud outages must never stop an existing project from building or running, and no project's schedule is delayed to speed up cloud work.

---

## 23. Project Status and Readiness Tracking

Status values: **Completed · Implemented but unverified · Partially completed · In progress · Pending · Blocked · Not started.**
Progress percentages count **only documented evidence**, never plans.

| Readiness category | Status | Evidence | % |
|---|---|---|---|
| Requirements readiness | In progress | This baseline draft §3–§5 (not yet owner-reviewed) | 30% |
| Architecture readiness | In progress | ARCHITECTURE.md (current increment); §6–§7 long-term target; review points open | 20% |
| Technology evaluation | In progress | Application stack decided (TECHNOLOGY-STACK.md); infrastructure components desk-evaluated (§8), no lab validation | 25% |
| Infrastructure readiness | Not started | No hardware inventory done | 0% |
| Security readiness | In progress | §13 architecture draft only | 10% |
| Development readiness | Partially completed | Stage 0 console foundation on `new` (§22.1); stack decided (TECHNOLOGY-STACK.md); no team allocation | 15% |
| Testing readiness | In progress | §15 strategy; one API test on `new`; PR #2 adds an integration test with a passing CI run | 10% |
| DevOps readiness | In progress | Dockerfile, Compose, GitHub Actions workflow on `new`; PR #2 CI run green | 15% |
| Financial readiness | In progress | §14 structure; no quotes or demand evidence | 5% |
| Operational readiness | Not started | — | 0% |
| Release readiness | Not started | — | 0% |

**Overall (as of 2026-12-12, superseded):** R0 / ROADMAP Stage 0 is in progress. A local-only console foundation exists; its build verification is pending PR #2. **No ASAA Cloud service capability (identity, compute, storage, network, billing) is implemented.**

**Update 2026-12-19:** the table above is the original readiness snapshot. Since then identity, tenancy, audit and a simulated-provider resource control plane have been built and tested; no compute, storage, network or billing service exists. Requirement-level progress (34% overall on 95 rows) is in [REQUIREMENTS-TRACEABILITY.md](REQUIREMENTS-TRACEABILITY.md).

How the percentages are defined: a category reaches 100% only when its phase-gate evidence exists (approved ADR, passing test report, signed quote, drill record, and so on). Draft documents cap a category at 30%.

---

## 24. Architecture Decision Log (initial proposals)

| ADR | Decision (proposed) | Alternatives | Reasoning | Trade-off accepted |
|---|---|---|---|---|
| ADR-001 | ASAA-built control plane over integrated engines | Expose OpenStack/CloudStack APIs directly | Product identity, hybrid placement, engine swap-ability, own billing | Adapter maintenance; feature lag vs engine |
| ADR-002 | KVM as the only hypervisor | Xen, VMware ESXi | Open, standard, best-supported | None material; VMware has licence cost/lock-in |
| ADR-003 | **Open (RP-1).** Compute: prototype on KVM/libvirt (TECHNOLOGY-STACK.md); decide before Stage 4 whether a full cloud stack (CloudStack/OpenStack) goes underneath | OpenNebula, Proxmox, KubeVirt-only | Operational load per engineer is the binding constraint | Direct libvirt means rebuilding IaaS features; a full stack means more to operate early |
| ADR-004 | **Open (RP-2).** Object storage: S3-compatible implementation after licence/maintenance review; Ceph proposed for multi-node block/object/file | MinIO, Garage, SeaweedFS, ZFS | Unified, proven, open licence | Ceph needs ≥ 3 nodes and real expertise; laptop lab may need a lighter option first |
| ADR-005 | *(Decided 2026-12-12: Keycloak, RP-3, TECHNOLOGY-STACK.md; the API stays a generic OIDC resource server, and the hosted preview uses an Auth0 development tenant)* Identity: Keycloak or Spring Security/OIDC | Zitadel, Authentik | Never build custom identity primitives | Keycloak: another service to run; Spring Security alone: needs an external IdP for MFA/federation |
| ADR-006 | OpenBao over Vault; OpenTofu over Terraform | Vault, Terraform | BSL incompatible with a provider business | Smaller vendor support |
| ADR-007 | Immutable usage events as the billing source of truth | Direct counters in billing system | Auditable, re-ratable, transparent | Storage and processing volume |
| ADR-008 | Region/zone in data model from day one | Add later | Retrofit is very costly | Slight early complexity |
| ADR-009 | Untrusted containers run in VMs or sandboxed runtime | Shared-kernel containers | Tenant isolation | Performance overhead, density loss |
| ADR-010 | IPv6-first networking | IPv4-first | IPv4 scarcity/cost | Some customer tooling friction |
| ADR-011 | Colocation / rented bare metal before own data center | Build own DC | Capital and risk | Less control, recurring colo cost |
| ADR-012 | *(Decided: TECHNOLOGY-STACK.md, ARCHITECTURE.md)* Java 21 / Spring Boot modular monolith with PostgreSQL + Flyway | Microservices from day one; Node/TypeScript; Go | Domain modelling, transactions, security integration | JVM footprint; extract services only on measured need |
| ADR-013 | *(Decided: TECHNOLOGY-STACK.md)* React + TypeScript web console; React Native mobile client | Server-rendered UI; native Android | One language across web and mobile | Node toolchain alongside Maven |
| ADR-014 | *(Decided: TECHNOLOGY-STACK.md)* RabbitMQ and Redis only when needed | NATS, Kafka | Mature, simple to operate, deferred until needed | Kafka-scale streaming would need a later migration |
| ADR-015 | *(Decided: TECHNOLOGY-STACK.md)* GitHub Actions for CI | Jenkins (used by other ASAA repos) | Hosted, no agent to maintain, within free quota | Differs from other ASAA repos; quota limits on private repos |

Decided entries are recorded in TECHNOLOGY-STACK.md. Open entries become full records (context, options, decision, consequences) when the related review point is decided.

---

## 25. Open Questions for the Owner

1. **Hardware inventory:** what servers, workstations, network equipment and internet connectivity does ASAA own today that could host the R1 lab?
2. **Legal entity and geography:** will ASAA Cloud operate from India first? This decides DPDP/CERT-In/GST obligations, region naming and payment gateway.
3. **Team:** who could be assigned to platform/infra, security and billing roles when R1 is authorized?
4. **Target first external segment:** developers/students, SMBs, or ASAA-ecosystem customers?
5. **Authorization trigger:** what defines "existing foundation sufficiently mature" (e.g. V1 release of ASAA + Configuration + organization gates green)?
6. **Brand/domain:** is "ASAA Cloud" the intended public name? (Any domain purchase needs approval.)

### 25.1 Open review points (this baseline vs. the stack documents)

These are places where this baseline suggests something the repository's other documents have not yet decided. Until decided, the other documents stand.

| ID | Topic | Current position (authoritative doc) | Baseline's suggestion | Decide by |
|---|---|---|---|---|
| RP-1 | Compute engine | KVM/libvirt on Linux hosts (TECHNOLOGY-STACK.md) | Keep the adapter neutral; trial Apache CloudStack underneath before Stage 4, to avoid rebuilding networking, volumes and usage records | Before ROADMAP Stage 4 |
| RP-2 | Object storage | MinIO or another S3-compatible implementation, after licence/maintenance review (TECHNOLOGY-STACK.md) | Include Ceph RGW and Garage/SeaweedFS in that review. MinIO's 2025 community-edition changes and AGPL obligations are a risk for a provider business | Before ROADMAP Stage 3 storage work |
| RP-3 | Identity | **Decided 2026-12-12: Keycloak** (TECHNOLOGY-STACK.md) | Prefer Keycloak if MFA, federation and an admin UI are needed in Stage 1 without building them | Closed |
| RP-4 | Secrets | Dedicated secrets manager to be evaluated (TECHNOLOGY-STACK.md) | OpenBao (MPL-2.0); avoid HashiCorp Vault (BSL) for a provider business | Before shared environments |
| RP-5 | Licence policy | Not yet stated in TECHNOLOGY-STACK.md | Adopt §8.12: reject BSL/SSPL/source-available licences for core components; review AGPL case by case | Before the next dependency is added |

---

*End of baseline v0.2. Next step: owner review → answers to §25 → decisions on §25.1 → R1 authorization decision.*
