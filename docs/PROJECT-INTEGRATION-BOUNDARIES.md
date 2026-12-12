# ASAA Cloud — Existing Project Integration Boundaries

## Goal

ASAA Cloud may eventually provide a common operational view for ASAA projects, but it must not disrupt their existing code, repositories, release pipelines, or development schedules.

## Rules

1. ASAA Cloud source code and documentation are maintained only in `ASAA1229/cloud`.
2. Existing projects remain in their own repositories and working directories.
3. Initial integration is read-only: repository metadata, CI status, release metadata, and explicitly published health endpoints.
4. Do not copy project source code into the cloud repository.
5. Do not change project workflows, credentials, branches, settings, or source files as part of cloud development.
6. Any future write/action integration requires a separate explicit authorization, narrow token permissions, audit records, and confirmation.
7. Cloud outages must not prevent existing projects from building or running independently.
8. Cloud services must not assume all project workloads run inside the cloud. They may continue running locally or on separate infrastructure.

## Laptop development layout

Keep independent folders/checkouts, for example:

- `workspace/ASAA1229/cloud`
- `workspace/ASAA1229/ASAA`
- `workspace/ASAA1229/JARVIS`
- `workspace/ASAA1229/Portfolio`
- `workspace/ASAA1229/Templates`
- `workspace/ASAA1229/Configuration`
- `workspace/ASAA1229/organization`

The exact local folder paths can differ. The key requirement is independent Git working trees and no nested or shared source directories.
