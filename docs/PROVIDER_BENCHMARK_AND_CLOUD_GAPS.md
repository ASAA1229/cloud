# ASAA Cloud — Provider Benchmark, Compatibility and Missing Capabilities

**Status:** Architecture and backlog proposal; provider integrations are not implemented unless separately evidenced by code and tests.  
**Owner:** ASAA Project Owner  
**Repository:** ASAA1229/cloud  
**Working branch:** new  
**Constraints:** Local-first/open-source-first; no paid provider account, infrastructure purchase, subscription or customer provisioning without explicit owner approval.

## 1. Product direction

ASAA Cloud has two distinct responsibilities:

1. **Multi-cloud control plane:** let customers connect, observe and manage approved external infrastructure providers through ASAA.
2. **ASAA-owned cloud services:** progressively offer compute, storage, networking, databases, containers, AI infrastructure and managed platform services using ASAA-owned or explicitly contracted capacity.

ASAA must not imply that a provider adapter, simulated resource or dashboard entry means ASAA owns or operates the underlying infrastructure. Every resource must expose its actual provider, region, account, lifecycle state, cost source and whether it is simulated, externally hosted or ASAA-operated.

## 2. Provider benchmark set

### Tier 1 — Hyperscaler compatibility targets
- Amazon Web Services (AWS)
- Microsoft Azure
- Google Cloud
- Oracle Cloud Infrastructure (OCI)

### Tier 2 — Enterprise, regional and hybrid targets
- IBM Cloud
- Alibaba Cloud
- Tencent Cloud
- Huawei Cloud (evaluate regional/legal availability and customer demand)
- OVHcloud
- Akamai Connected Cloud / Linode
- DigitalOcean

### Tier 3 — Infrastructure and specialist providers
- Hetzner
- Vultr
- Scaleway
- Cloudflare (edge, DNS, CDN, security and developer platform; not a general VM substitute)
- Equinix Metal / bare-metal ecosystem where commercially available
- GPU-specialist providers, subject to security, capacity, location and commercial due diligence

This is a benchmark list, not a commitment to integrate every provider. Rank adapters by customer demand, regional coverage, service maturity, API quality, security, portability, support and total cost.

## 3. Canonical ASAA cloud service catalogue

### Compute
- General-purpose, memory-optimized, CPU-optimized and storage-optimized VMs
- Bare metal and dedicated hosts
- GPU and high-performance computing
- Images, snapshots, resize, stop/start, rebuild and lifecycle operations
- Placement, capacity scheduling, quotas and reservations
- Secure serial/VNC/console access and guest initialization

### Storage
- S3-compatible object storage, buckets, versioning and lifecycle policies
- Block volumes, attach/detach, snapshots and performance tiers
- Shared file storage and network file systems
- Archive/cold tiers, backup vaults and immutable retention
- Replication, encryption, key policies and restore verification

### Networking and edge
- VPCs, subnets, route tables, private/public IPs and NAT
- Security groups, network ACLs, firewalls and DDoS protection
- Site-to-site and client VPN, private connectivity and peering
- DNS zones, records, health checks and traffic steering
- Load balancers, ingress, API gateway, CDN and edge compute
- IP address management, certificates and network flow logs

### Containers and application platform
- Kubernetes service, cluster lifecycle and node pools
- Container registry and image scanning
- Managed container runtime and application hosting
- Serverless functions, event bus, queues and workflow engine
- Build/deploy pipelines, secrets/configuration and service discovery
- Autoscaling, rollout, rollback and runtime policy

### Database and data
- Managed PostgreSQL and MySQL
- Oracle database integration/hosting only with licensing and deployment review
- NoSQL, key-value, cache and search
- Managed backups, point-in-time recovery, replicas and upgrades
- Data lake/object analytics, warehouse, streaming and ETL
- Data catalog, lineage and governance

### AI and accelerated compute
- GPU instances and quota/capacity scheduling
- Model inference endpoints and model registry
- Fine-tuning/training jobs and distributed compute
- Vector search and retrieval services
- AI agent/workflow runtime with tenant isolation
- Model usage metering, rate limits, provenance and safety policies

### Security and trust
- IAM, SSO/federation, MFA, workload identity and service accounts
- Policy-as-code, RBAC/ABAC and segregation of duties
- KMS/HSM, secrets, certificates and rotation
- WAF, DDoS, vulnerability and image scanning
- Cloud posture management, threat detection and security event export
- Compliance evidence, audit retention and customer key options

### Operations, resilience and support
- Central metrics, logs, traces, alerting and SLOs
- Resource health, capacity, incident and maintenance management
- Multi-zone and multi-region architecture
- Backup, replication, restore drills and disaster recovery
- Status page, service catalog, support tickets and SLA management
- Usage metering, showback/chargeback, budgets, alerts and invoices
- Quotas, limits, tagging, policy enforcement and lifecycle automation

### Developer and customer experience
- Versioned REST APIs, OpenAPI, CLI, SDKs and Terraform/OpenTofu provider
- Infrastructure templates, blueprints and reusable images
- Customer console, mobile client and role-aware dashboards
- Marketplace, catalog, subscriptions and partner integrations
- Migration/import/export, portability checks and cost estimator

## 4. Provider adapter architecture

Implement provider-neutral contracts; do not expose provider-specific SDK objects in domain APIs.

Required contracts:
- ProviderAccount: credentials reference, account/project/subscription identity, connection state and owner.
- ProviderRegion: region, zones, service availability, capability flags and data residency.
- ProviderCapabilities: supported resource types, lifecycle operations, quotas and limitations.
- ResourcePlan: desired state, validated diff, cost estimate where available, policy findings and approval needs.
- ProvisioningOperation: idempotency key, state, progress, timeout, cancellation, retries and correlated audit events.
- ProviderResource: canonical ASAA ID, external provider ID, type, region, tags, state, drift and last observed time.
- UsageRecord: source, metric, unit, interval, currency, confidence and reconciliation state.
- ProviderEvent: signed/validated source, event type, timestamp, correlation and deduplication key.

Every adapter must implement capability discovery, account validation, read/list, plan/validate, create/update/delete where supported, operation polling, event ingestion, error normalization, rate-limit handling, retry classification, idempotency, drift detection and health checks.

Credentials must be stored through a secrets boundary, encrypted, scoped to least privilege and never returned to browsers or logged. Prefer workload identity/federation and short-lived credentials over long-lived access keys. Customer credentials must be isolated per tenant.

## 5. Provider capability mapping

Build a versioned service mapping catalogue. Initial categories:

| Canonical ASAA capability | AWS example | Azure example | Google Cloud example | OCI example |
|---|---|---|---|---|
| VM compute | EC2 | Virtual Machines | Compute Engine | Compute |
| Object storage | S3 | Blob Storage | Cloud Storage | Object Storage |
| Block storage | EBS | Managed Disks | Persistent Disk | Block Volume |
| Kubernetes | EKS | AKS | GKE | OKE |
| Functions | Lambda | Azure Functions | Cloud Run functions | OCI Functions |
| Managed relational DB | RDS/Aurora | Azure Database services | Cloud SQL/AlloyDB | Base/Autonomous DB |
| Virtual network | VPC | VNet | VPC network | VCN |
| Load balancing | Elastic Load Balancing | Load Balancer | Cloud Load Balancing | Load Balancer |
| Identity | IAM | Entra ID + Azure RBAC | Cloud IAM | OCI IAM |

This table is an orientation map only. Equivalent labels do not guarantee equivalent behavior, limits, pricing, regions, SLAs or APIs. Each mapping needs a capability-level compatibility record and tested limitations.

## 6. Missing capabilities to add to traceability

Create explicit requirement IDs and acceptance criteria for:
- PRV-MC-01: provider account connection, validation and secure credential lifecycle.
- PRV-MC-02: AWS adapter capability discovery and read-only inventory.
- PRV-MC-03: Azure adapter capability discovery and read-only inventory.
- PRV-MC-04: Google Cloud adapter capability discovery and read-only inventory.
- PRV-MC-05: OCI adapter capability discovery and read-only inventory.
- PRV-MC-06: IBM, Alibaba, Tencent, OVHcloud, DigitalOcean, Akamai/Linode, Hetzner, Vultr and Scaleway evaluation and prioritized adapters.
- PRV-MC-07: provider-neutral resource plan and capability comparison.
- PRV-MC-08: drift detection and reconciliation with explicit approval for changes.
- PRV-MC-09: multi-cloud cost normalization, budgets and anomaly alerts.
- PRV-MC-10: region/service availability and data residency catalogue.
- PRV-MC-11: cross-provider identity, policy and audit normalization.
- PRV-MC-12: migration/export and portability assessment.
- PRV-MC-13: provider outage and rate-limit handling, circuit breakers and graceful degradation.
- PRV-MC-14: provider contract tests using mocks and opt-in sandbox accounts.
- CLOUD-CMP-01: real ASAA-owned VM service on approved Linux/KVM infrastructure.
- CLOUD-STO-01: first real object storage service with API compatibility and durability tests.
- CLOUD-NET-01: tenant-isolated VPC/network service and firewall controls.
- CLOUD-DB-01: first managed database lifecycle service.
- CLOUD-BIL-01: accurate usage metering, pricing catalogue and invoice reconciliation.
- CLOUD-MKT-01: service/application catalogue and controlled deployment templates.
- CLOUD-OPS-01: capacity, incidents, SLOs, status page, backup and DR.
- CLOUD-SUP-01: customer support and SLA workflows.

## 7. Safe parallel implementation plan

### Track A — Control plane and security (P0)
- Reconcile identity, organization hierarchy, roles, service accounts and tenant isolation.
- Add provider account model and encrypted credential reference boundary.
- Add policy/approval gates and immutable audit.
- Add provider capability registry and contract tests.

### Track B — Multi-cloud read-only inventory (P1)
- Start with one adapter at a time, beginning with provider SDK/API contract research and mocks.
- Build read-only account connection, region discovery, resource inventory and health.
- Do not create, modify or delete customer cloud resources until explicit provider credentials, sandbox account, cost controls and owner approval exist.

### Track C — ASAA-owned infrastructure (P1, hardware-gated)
- Evaluate a local KVM/libvirt development host and resource isolation.
- Implement VM images, lifecycle and console only after host capability and security review.
- Build storage and networking as separate tested increments.
- Do not assume a production host or purchase budget exists.

### Track D — Cloud economics and customer operations (P1/P2)
- Pricing catalogue, metering accuracy, budgets, quotas, billing ledger and invoice reconciliation.
- Marketplace, support plans, incidents, status page and SLA reporting.
- No real charges or paid commitments without owner approval.

### Track E — Advanced services (P2)
- Kubernetes, serverless, managed databases, AI/GPU, data platform, CDN/edge and cross-region DR.

## 8. Security and operational acceptance gates

- No customer resource provisioning until tenant isolation, least-privilege credentials, policy evaluation, audit, quotas and approval controls pass tests.
- Provider adapters must never log credentials or return secrets to the UI.
- All mutations require idempotency and an auditable operation state machine.
- Destructive changes require plan/diff review and explicit authorization.
- Cost estimate and budget policy must be checked before expensive provisioning; estimates are not guarantees.
- Region/data-residency constraints must be enforced before placement.
- Provider API rate limits, outages and partial failures must not corrupt ASAA resource state.
- Reconciliation must distinguish desired state, observed state and drift; never silently overwrite customer changes.
- Restore, incident response, monitoring and support runbooks are required before production.
- Contract tests and sandbox integration tests must not use production customer accounts.

## 9. Prioritization and non-goals

First implement provider-neutral contracts, security boundaries and read-only discovery. Then select one provider adapter based on owner-approved demand and test access. Do not attempt to implement all providers simultaneously.

Do not:
- claim ASAA has AWS/Azure/GCP/OCI-equivalent infrastructure merely because it can connect to them;
- resell or proxy provider services without reviewing contracts, terms, licensing, taxes and support obligations;
- hard-code a single provider's concepts into canonical ASAA APIs;
- build a full hyperscaler data-center footprint before validated demand and capital approval;
- incur paid cloud usage, buy hardware, register paid domains or start subscriptions without explicit owner approval;
- expose simulated resources as real services.

## 10. Definition of done

A provider adapter is complete only when account connection, credential security, capability discovery, region mapping, read-only inventory, error handling, rate limits, idempotent mutations (if enabled), audit, contract tests and sandbox evidence are verified. A cloud service is production-ready only when isolation, security, SLOs, metering, backup/restore, support and operational readiness are demonstrated.
