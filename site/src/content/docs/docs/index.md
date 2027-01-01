---
title: What is statedb?
description: Self-hosted state backend and web console for Pulumi, Terraform and OpenTofu, backed by PostgreSQL.
---

statedb is a self-hosted state backend and web console for Pulumi, Terraform and
OpenTofu, backed by PostgreSQL.

Terraform and OpenTofu support is in beta and requires statedb 0.3.0 or later.

- [Live demo](https://demo.statedb.app/) — browse a read-only console with sample
  projects. Sign in as a guest, no account needed.
- [Pulumi quickstart](/docs/quickstart/) — evaluate locally with Docker Compose
  or connect an existing statedb host.
- [Terraform and OpenTofu quickstart](/docs/terraform/) — connect a workspace
  over HTTPS with the `cloud` block and write your first state version.

## How each CLI maps to statedb

Your unmodified CLI runs on your machine or in CI and calls cloud providers
directly. statedb never runs Pulumi, Terraform, or OpenTofu and never receives
your cloud credentials.

| Tool | Hierarchy and state artifact |
| --- | --- |
| Pulumi | `project → stack → checkpoint` |
| Terraform and OpenTofu | `project → workspace → state version` |

A `pulumi preview` records engine events and expected changes while leaving the
stack's checkpoint unchanged. A local `terraform plan` or `tofu plan` reads
stored state without modifying the workspace's current state version; CI
workflows can upload masked plans and drift checks for review alongside state
history.

## Shared tenancy and runtime

Stacks and workspaces share the same organizations, OpenID Connect sign-in,
[Cedar](https://www.cedarpolicy.com/) roles and grants, scoped service tokens,
audit logs, and history views. Everything — Pulumi journals, compacted
snapshots, engine events, and service-secret keysets, alongside workspace state
versions, locks, memberships, and token hashes — lives in one PostgreSQL
database with no external queue, cache, or object store. The application ships
as one stateless container image serving the console and all CLI APIs, so you
can run two or more replicas behind an HTTPS load balancer and back up the
entire service by backing up PostgreSQL.

## Where to go next

- [Choose an installation](/docs/install/) — deploy on Kubernetes, AWS
  CloudFormation, or your own container platform.
- [Use the console](/docs/management/) — browse inventory, resources, outputs,
  runs, state history, and administrative controls.
- [CLI compatibility](/docs/compatibility/) — check tested CLI and PostgreSQL
  versions, supported operations, and recovery tests.

:::note
Pulumi is a trademark of Pulumi Corporation. statedb is an independent project.
Pulumi Corporation does not endorse or sponsor statedb.
:::
