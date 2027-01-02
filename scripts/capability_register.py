"""Generates docs/CAPABILITY-REGISTER.md: ASAA Cloud benchmarked against AWS, Azure and OCI.

Every row is one capability a hyperscaler customer would expect, with the closest AWS / Azure / OCI service, ONE label,
and the requirement IDs (from scripts/traceability.py) that carry its evidence.

Labels (exactly one per row):
  Real           ASAA provisions or operates the capability on real infrastructure for customers.
  Control-plane  The ASAA control plane itself implements it (API, data, policy, security); no customer infrastructure.
  Simulated      Only the LocalSimulatedProvider offers it. It creates nothing; never a production service.
  Prototype      Code or configuration exists for ASAA's own operations but has not run where it is meant to run.
  Missing        Nothing usable exists.

"Verified" is computed, never typed: a row counts as verified only when its label is Real or Control-plane AND every
requirement it maps to is "Tested" in the traceability table. Simulated, Prototype and Missing rows are never verified.

Run: python scripts/capability_register.py docs/CAPABILITY-REGISTER.md
"""
import os
import sys

sys.dont_write_bytecode = True

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from traceability import ROWS as REQUIREMENTS  # noqa: E402

LABELS = ["Real", "Control-plane", "Simulated", "Prototype", "Missing"]

AREAS = [
    ("ORG", "Organizations, hierarchy and tenancy"),
    ("IAM", "Identity and access"),
    ("GOV", "Governance, policy and audit"),
    ("CMP", "Compute and provisioning engine"),
    ("STO", "Storage"),
    ("NET", "Networking"),
    ("DB", "Managed databases"),
    ("CTR", "Containers and Kubernetes"),
    ("APP", "Serverless, app hosting and developer tools"),
    ("AI", "AI and GPU"),
    ("MKT", "Marketplace and service catalogue"),
    ("BIL", "Metering, billing and cost"),
    ("OBS", "Monitoring and operations"),
    ("BDR", "Backup and disaster recovery"),
    ("SEC", "Security services"),
]

# (id, capability, AWS, Azure, OCI, label, requirement ids, note)
CAPABILITIES = [
    ("CLD-ORG-01", "Organizations / accounts with members", "AWS Organizations, accounts", "Management groups, subscriptions",
     "Tenancy", "Control-plane", ["ORG-01", "ORG-03"], "No close or transfer"),
    ("CLD-ORG-02", "Resource hierarchy below the organization", "Organizational units", "Resource groups",
     "Compartments", "Control-plane", ["TEN-01", "TEN-02"], "Organization > Project > Resource; departments and teams missing"),
    ("CLD-ORG-03", "Tenant isolation in the API and database queries", "IAM account boundary", "Subscription boundary",
     "Compartment/tenancy boundary", "Control-plane", ["TEN-03"], "With PostgreSQL row-level security as a second barrier where the database allows its role; the platform status says whether it is active"),
    ("CLD-ORG-04", "Tenant isolation at the infrastructure layer", "Account/VPC isolation", "Subscription/VNet isolation",
     "Tenancy/VCN isolation", "Missing", ["TEN-04"], "No real infrastructure exists to isolate"),
    ("CLD-ORG-05", "Customer account types, profile and verification", "Account types, support plans", "Offer types",
     "Tenancy types", "Missing", ["ORG-02", "ORG-04"], "-"),

    ("CLD-IAM-01", "Console sign-in with OIDC + PKCE, mandatory MFA, short-lived tokens", "IAM Identity Center",
     "Microsoft Entra ID", "OCI IAM identity domains", "Control-plane", ["IAM-01", "IAM-02", "IAM-03", "IAM-09"],
     "Identity provider is Keycloak (local) or Auth0 dev tenant (preview)"),
    ("CLD-IAM-02", "Predefined roles, deny by default", "AWS managed policies", "Built-in RBAC roles", "Policy verbs",
     "Control-plane", ["RBAC-01"], "OWNER/ADMIN/MEMBER/VIEWER"),
    ("CLD-IAM-03", "Custom roles and fine-grained, scoped, conditional policies", "IAM policies, conditions",
     "Custom roles, ABAC conditions", "IAM policy language", "Missing", ["RBAC-02", "RBAC-03"],
     "A read-only permission catalogue and per-bucket read/write roles exist; no custom roles or conditions"),
    ("CLD-IAM-04", "Service accounts and API keys for automation", "IAM roles/users, access keys",
     "Service principals, managed identities", "API signing keys, dynamic groups", "Control-plane", ["IAM-10"],
     "No key rotation helper or workload identity federation"),
    ("CLD-IAM-05", "Enterprise SSO federation (customer SAML/OIDC)", "IAM Identity Center federation",
     "Entra external identities", "Identity domain federation", "Missing", ["IAM-06"], "-"),
    ("CLD-IAM-06", "Passkeys / WebAuthn and platform biometrics", "Passkey MFA", "Passkeys (FIDO2)", "FIDO authenticators",
     "Prototype", ["IAM-04", "IAM-05"], "Realm enables WebAuthn actions; not in the login flow, no test"),
    ("CLD-IAM-07", "Password recovery, session and device management", "Identity Center sessions", "Entra sessions, SSPR",
     "Identity domain sessions", "Missing", ["IAM-07", "IAM-08"], "Recovery needs SMTP (owner decision)"),

    ("CLD-GOV-01", "Provisioning policy guardrails", "Service control policies", "Azure Policy", "Security zones, quotas policies",
     "Control-plane", ["RES-06"], "Per-organization policies on type and settings"),
    ("CLD-GOV-02", "Approval workflow with separation of duties", "Service Catalog constraints", "Approvals in Azure DevOps/PIM",
     "Resource Manager approvals", "Control-plane", ["RES-06"], "Second ADMIN must approve"),
    ("CLD-GOV-03", "Append-only audit trail incl. denied attempts", "CloudTrail", "Activity log", "OCI Audit",
     "Control-plane", ["SEC-01"], "Changes refused by the database, tamper-evident through a hash chain; the database owner can still get around both. Sign-in events from the identity provider are not merged in"),
    ("CLD-GOV-04", "Audit log export for SIEM and retention", "CloudTrail trails to S3", "Diagnostic settings export",
     "Audit to Logging/Object Storage", "Control-plane", ["SEC-15"], "Pull-based CSV/NDJSON pages; no push delivery; the export does not carry the chain's hashes"),
    ("CLD-GOV-05", "Quotas and service limits", "Service Quotas", "Subscription quotas", "Service limits, quotas",
     "Control-plane", ["BIL-02"], "Per organization, plus organizations per person and total stored bytes; overrides set in the database; no operator UI"),

    ("CLD-CMP-01", "Virtual machines", "EC2", "Virtual Machines", "Compute instances", "Simulated", ["CMP-01", "PRV-02"],
     "Type `compute.vm` (create, start, stop, restart, delete) runs in the local simulator, which creates nothing. An Oracle Cloud adapter exists, is off by default and has not been verified against a real tenancy"),
    ("CLD-CMP-02", "Machine images and snapshots", "AMIs, EBS snapshots", "Images, snapshots", "Custom images, boot volume backups",
     "Missing", ["CMP-01"], "-"),
    ("CLD-CMP-03", "Autoscaling groups", "EC2 Auto Scaling", "VM scale sets", "Instance pools + autoscaling", "Missing", ["CMP-01"], "-"),
    ("CLD-CMP-04", "Dedicated hosts and bare metal", "Dedicated Hosts, metal instances", "Dedicated Host", "Bare metal, dedicated VM hosts",
     "Missing", ["CMP-02"], "-"),
    ("CLD-CMP-05", "ASAA-owned hypervisor adapter (KVM/libvirt)", "Nitro", "Azure hypervisor", "OCI hypervisor",
     "Missing", ["PRV-03"], "Needs a host (owner decision; no paid infrastructure)"),
    ("CLD-CMP-06", "Async, idempotent, retried, audited provisioning operations", "CloudFormation/Cloud Control API",
     "Azure Resource Manager", "Resource Manager, work requests", "Control-plane",
     ["RES-02", "RES-03", "RES-04", "RES-05"], "Exercised end to end only through the simulator"),
    ("CLD-CMP-07", "Provider adapter framework with capability discovery", "Cloud Control API registry",
     "Resource providers", "Service APIs", "Control-plane", ["PRV-01", "RES-01"], "-"),
    ("CLD-CMP-08", "Hybrid / third-party infrastructure adapters", "Outposts", "Azure Arc", "Cloud@Customer",
     "Prototype", ["PRV-04"], "Oracle Cloud adapter: tested against a fake server only, off by default, never run against a real tenancy"),

    ("CLD-STO-01", "Object storage buckets", "S3", "Blob Storage", "Object Storage", "Control-plane", ["STO-01"],
     "Objects stored persistently in the control-plane PostgreSQL (small objects, free-tier limits); no S3 API; S3 backend not implemented"),
    ("CLD-STO-02", "Block volumes", "EBS", "Managed Disks", "Block Volume", "Missing", ["STO-02"], "-"),
    ("CLD-STO-03", "Shared file storage", "EFS, FSx", "Azure Files", "File Storage", "Missing", ["STO-03"], "-"),
    ("CLD-STO-04", "Archive tier", "S3 Glacier", "Archive tier", "Archive Storage", "Missing", ["STO-04"], "-"),

    ("CLD-NET-01", "Virtual networks, subnets, routing", "VPC", "Virtual Network", "VCN", "Simulated", ["NET-01", "PRV-02"],
     "Networks, subnets and public IPs run in the local simulator; CIDR rules are validated, nothing is created. Oracle Cloud adapter (VCN, subnet; no reserved public IPs): not verified live"),
    ("CLD-NET-02", "Firewall rules / security groups", "Security groups, NACLs", "NSGs", "Security lists, NSGs",
     "Simulated", ["NET-02", "PRV-02"], "Rules are validated and stored; the simulator enforces nothing. Oracle Cloud adapter (incoming allow rules): not verified live"),
    ("CLD-NET-03", "DNS", "Route 53", "Azure DNS", "OCI DNS", "Missing", ["NET-03"], "-"),
    ("CLD-NET-04", "Load balancing", "Elastic Load Balancing", "Load Balancer, App Gateway", "Load Balancer",
     "Missing", ["NET-03"], "-"),
    ("CLD-NET-05", "CDN and edge", "CloudFront", "Front Door", "(partner CDN)", "Missing", ["NET-04"], "-"),
    ("CLD-NET-06", "TLS edge for ASAA's own services", "ACM + ALB", "App Gateway certificates", "OCI Certificates + LB",
     "Prototype", ["SEC-09", "PLT-07"], "`ops/oracle/` Caddy + Let's Encrypt kit validated in CI, not yet run on an Oracle VM"),

    ("CLD-DB-01", "Managed relational databases", "RDS, Aurora", "Azure Database for PostgreSQL/MySQL", "OCI Database with PostgreSQL, MySQL HeatWave",
     "Missing", ["DB-01"], "-"),
    ("CLD-DB-02", "NoSQL / distributed databases", "DynamoDB", "Cosmos DB", "NoSQL Database", "Missing", ["DB-02"], "-"),
    ("CLD-DB-03", "Managed cache", "ElastiCache", "Azure Cache for Redis", "OCI Cache", "Missing", ["DB-03"], "-"),

    ("CLD-CTR-01", "Container instances", "ECS, Fargate", "Container Instances, Container Apps", "Container Instances",
     "Missing", ["CMP-03"], "-"),
    ("CLD-CTR-02", "Managed Kubernetes", "EKS", "AKS", "OKE", "Missing", ["CMP-03"], "-"),
    ("CLD-CTR-03", "Container registry", "ECR", "ACR", "OCIR", "Missing", ["DEV-08"], "-"),
    ("CLD-CTR-04", "Container image vulnerability scanning", "ECR/Inspector scanning", "Defender for Containers",
     "Vulnerability Scanning Service", "Control-plane", ["SEC-08"], "ASAA's own image only"),

    ("CLD-APP-01", "Serverless functions", "Lambda", "Azure Functions", "OCI Functions", "Missing", ["CMP-04"], "-"),
    ("CLD-APP-02", "Managed application hosting", "App Runner, Elastic Beanstalk", "App Service", "(Container Instances)",
     "Missing", ["APP-01"], "-"),
    ("CLD-APP-03", "Versioned API with contract, CLI and SDKs", "AWS APIs, CLI, SDKs", "ARM REST, az CLI, SDKs",
     "OCI APIs, oci CLI, SDKs", "Control-plane", ["DEV-01", "DEV-02", "DEV-05", "DEV-06"], "Java and TypeScript SDKs"),
    ("CLD-APP-04", "Web console", "AWS Management Console", "Azure portal", "OCI Console", "Control-plane", ["DEV-03"],
     "Vanilla JS with a page per service; browser tests cover every page"),
    ("CLD-APP-05", "Infrastructure as code", "CloudFormation, CDK", "Bicep/ARM", "Resource Manager (Terraform)",
     "Missing", ["DEV-07"], "-"),
    ("CLD-APP-06", "CI/CD and artifact services", "CodePipeline, CodeArtifact", "Azure DevOps, Artifacts", "OCI DevOps, Artifact Registry",
     "Missing", ["DEV-08"], "-"),

    ("CLD-AI-01", "Model hosting and inference", "Bedrock, SageMaker endpoints", "Azure AI Foundry, Azure OpenAI",
     "OCI Generative AI, Data Science", "Missing", ["AI-01"], "-"),
    ("CLD-AI-02", "Training and fine-tuning", "SageMaker training", "Azure ML", "OCI Data Science jobs", "Missing", ["AI-02"], "-"),
    ("CLD-AI-03", "GPU instances", "P/G instances", "NC/ND series", "GPU shapes", "Missing", ["CMP-05"], "Needs hardware approval"),
    ("CLD-AI-04", "AI agents", "Bedrock Agents", "Azure AI Agent Service", "Generative AI Agents", "Missing", ["AI-03"], "-"),

    ("CLD-MKT-01", "Marketplace (third-party, paid, private offers)", "AWS Marketplace", "Azure Marketplace",
     "OCI Marketplace", "Missing", ["MKT-01"], "-"),
    ("CLD-MKT-02", "Curated service catalogue of resource types", "Service Catalog", "Managed applications",
     "Service Catalog", "Control-plane", ["RES-01"], "Six types: `storage.bucket` on the object-store provider; `compute.vm` and four network types simulated unless Oracle Cloud is connected (not verified live)"),

    ("CLD-BIL-01", "Usage metering ledger and usage report", "Cost and Usage Report", "Usage details", "Usage reports",
     "Control-plane", ["BIL-01"], "Resource-seconds per project/type/provider; simulated usage labelled and never billable"),
    ("CLD-BIL-02", "Pricing, invoices and subscriptions", "Billing console", "Cost Management + Billing",
     "Billing and payments", "Missing", ["BIL-03"], "Only after usage is measurable"),
    ("CLD-BIL-03", "Budgets, cost alerts and cost explorer", "Budgets, Cost Explorer", "Budgets, cost analysis",
     "Budgets, cost analysis", "Missing", ["BIL-03"], "-"),

    ("CLD-OBS-01", "Control-plane health probes", "Health checks", "Resource health", "Health checks", "Control-plane",
     ["OBS-01"], "-"),
    ("CLD-OBS-02", "Control-plane metrics and dashboards", "CloudWatch metrics/dashboards", "Azure Monitor metrics/workbooks",
     "Monitoring, dashboards", "Control-plane", ["OBS-03"], "ASAA's own control plane; local Compose profile"),
    ("CLD-OBS-03", "Request correlation ids", "X-Amzn-RequestId", "x-ms-request-id", "opc-request-id",
     "Control-plane", ["OBS-02"], "Log propagation not tested"),
    ("CLD-OBS-08", "Per-service health status from live checks and an API metrics summary", "Health Dashboard, CloudWatch metrics",
     "Resource Health, Azure Monitor metrics", "Status, Monitoring", "Control-plane", ["OBS-08"],
     "Control plane's own services; computed per request, no history"),
    ("CLD-OBS-04", "Customer-resource monitoring", "CloudWatch", "Azure Monitor", "OCI Monitoring", "Missing", [],
     "No requirement row yet; needs real resources"),
    ("CLD-OBS-05", "Central logs and delivered alerts", "CloudWatch Logs, alarms + SNS", "Log Analytics, alerts",
     "Logging, alarms + Notifications", "Missing", ["OBS-05"], "-"),
    ("CLD-OBS-06", "Distributed tracing", "X-Ray", "Application Insights", "APM", "Missing", ["OBS-04"], "-"),
    ("CLD-OBS-07", "Operator console, support, SLOs and status page", "Health Dashboard, Support", "Service Health, Support",
     "Status, Support", "Missing", ["OBS-06", "OBS-07"], "-"),

    ("CLD-BDR-01", "Control-plane database backups with tested restore", "AWS Backup, RDS snapshots", "Azure Backup",
     "Database backups", "Prototype", ["PLT-09"], "Encrypted backup/restore tooling and a CI restore drill exist; no schedule in this repository, a separate task on the owner's laptop backs up the hosted database"),
    ("CLD-BDR-02", "Customer backup service", "AWS Backup", "Azure Backup", "Block/Object backups", "Missing", ["STO-04"], "-"),
    ("CLD-BDR-03", "Regions, zones and disaster recovery", "Regions, AZs", "Regions, availability zones",
     "Regions, availability/fault domains", "Missing", ["PLT-08"], "-"),

    ("CLD-SEC-01", "API protection: token validation, rate limits, security headers", "API Gateway throttling, IAM auth",
     "API Management policies", "API Gateway policies", "Control-plane", ["SEC-02", "SEC-04", "SEC-05"], "Rate limits are per instance"),
    ("CLD-SEC-02", "Code scanning and SBOM for the platform", "Inspector, CodeGuru", "Defender for DevOps", "Cloud Guard (code)",
     "Control-plane", ["SEC-06", "SEC-07"], "Dependency review blocked by an owner setting"),
    ("CLD-SEC-03", "Key management and encryption at rest", "KMS", "Key Vault", "OCI Vault", "Missing", ["SEC-10"], "Only database dumps are encrypted; no key service, no encryption of customer objects by ASAA"),
    ("CLD-SEC-04", "Secrets manager", "Secrets Manager", "Key Vault secrets", "Vault secrets", "Missing", ["SEC-11"],
     "Secrets only via environment variables"),
    ("CLD-SEC-05", "WAF and DDoS protection", "WAF, Shield", "WAF, DDoS Protection", "OCI WAF", "Missing", [],
     "No requirement row yet"),
    ("CLD-SEC-06", "Threat detection and security testing", "GuardDuty, Security Hub", "Defender for Cloud, Sentinel",
     "Cloud Guard", "Missing", ["SEC-13"], "-"),
]


def pct(x):
    return f"{round(x * 100)}%"


def verified(row, status):
    return row[5] in ("Real", "Control-plane") and row[6] and all(status[r] == "Tested" for r in row[6])


def main(out):
    status = {r[0]: r[3] for r in REQUIREMENTS}
    ids = [c[0] for c in CAPABILITIES]
    assert len(ids) == len(set(ids)), "duplicate capability ids"
    areas = {k for k, _ in AREAS}
    for c in CAPABILITIES:
        assert c[5] in LABELS, c
        assert c[0].split("-")[1] in areas, c
        for r in c[6]:
            assert r in status, f"{c[0]} maps unknown requirement {r}"
        if c[5] in ("Real", "Control-plane", "Simulated", "Prototype"):
            assert c[6], f"{c[0]} is {c[5]} but maps no requirement (no evidence)"
            assert any(status[r] != "Planned" for r in c[6]), f"{c[0]} is {c[5]} but all its requirements are Planned"
        if c[5] == "Missing":
            assert all(status[r] in ("Planned", "In development") for r in c[6]) or not c[6], \
                f"{c[0]} is Missing but maps implemented work; relabel it"

    counts = {lbl: sum(1 for c in CAPABILITIES if c[5] == lbl) for lbl in LABELS}
    n_ver = sum(1 for c in CAPABILITIES if verified(c, status))
    lines = []
    w = lines.append
    w("# ASAA Cloud — Capability Register (AWS / Azure / OCI benchmark)")
    w("")
    w("Generated by `scripts/capability_register.py` from one table; edit it there and run "
      "`python scripts/capability_register.py docs/CAPABILITY-REGISTER.md`. Requirement statuses come from "
      "`scripts/traceability.py` ([REQUIREMENTS-TRACEABILITY.md](REQUIREMENTS-TRACEABILITY.md)), so the verified "
      "figures move only when tests do.")
    w("")
    w("## Labels")
    w("")
    w("| Label | Meaning |")
    w("|---|---|")
    w("| Real | ASAA provisions or operates it on real infrastructure for customers |")
    w("| Control-plane | Implemented in the ASAA control plane (API, data, policy, security); no customer infrastructure behind it |")
    w("| Simulated | Offered only by `LocalSimulatedProvider`, which creates nothing. **Not a production service** |")
    w("| Prototype | Code or configuration for ASAA's own operations that has not run where it is meant to run |")
    w("| Missing | Nothing usable exists |")
    w("")
    w("A capability is **verified** only when its label is Real or Control-plane and every requirement it maps to is "
      "Tested in CI. Simulated, Prototype and Missing capabilities are never verified, whatever their tests show.")
    w("")
    w("## Summary")
    w("")
    w(f"**Verified: {n_ver} of {len(CAPABILITIES)} capabilities ({pct(n_ver / len(CAPABILITIES))})**. "
      + ", ".join(f"{counts[lbl]} {lbl}" for lbl in LABELS) + ".")
    w("")
    w("No capability is Real: ASAA Cloud does not yet provision any infrastructure for customers. Everything verified "
      "is control-plane foundation (identity, tenancy, policy, audit, provisioning engine, API/CLI/SDK).")
    w("")
    w("| Area | Capabilities | Real | Control-plane | Simulated | Prototype | Missing | Verified |")
    w("|---|---|---|---|---|---|---|---|")
    for k, title in AREAS:
        rows = [c for c in CAPABILITIES if c[0].split("-")[1] == k]
        v = sum(1 for c in rows if verified(c, status))
        w(f"| {title} ({k}) | {len(rows)} | " + " | ".join(str(sum(1 for c in rows if c[5] == lbl)) for lbl in LABELS)
          + f" | {v} ({pct(v / len(rows))}) |")
    w("")
    w("## Register")
    for k, title in AREAS:
        w("")
        w(f"### {title} ({k})")
        w("")
        w("| ID | Capability | AWS | Azure | OCI | Label | Requirements (status) | Verified | Note |")
        w("|---|---|---|---|---|---|---|---|---|")
        for c in CAPABILITIES:
            if c[0].split("-")[1] != k:
                continue
            reqs = ", ".join(f"{r} ({status[r]})" for r in c[6]) or "-"
            w(f"| {c[0]} | {c[1]} | {c[2]} | {c[3]} | {c[4]} | {c[5]} | {reqs} | "
              f"{'yes' if verified(c, status) else 'no'} | {c[7]} |")
    w("")
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines))
    print(f"verified {n_ver}/{len(CAPABILITIES)} = {pct(n_ver / len(CAPABILITIES))}", counts)


if __name__ == "__main__":
    main(sys.argv[1])
