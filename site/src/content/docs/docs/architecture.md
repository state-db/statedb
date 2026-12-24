---
title: Architecture
description: Request paths, Pulumi updates, workspace state writes, PostgreSQL storage, and design references for statedb.
---

statedb runs as one stateless application backed by one PostgreSQL database. A
single container image serves the Pulumi HTTP protocol, the HCP
Terraform-compatible workspace API, and the web console.

Your CLI runs on your machine or in CI and calls cloud providers directly.
statedb never runs Pulumi, Terraform, or OpenTofu and never receives your cloud
credentials.

## Request paths

```text
Pulumi CLI             → /pulumi/api/*                              → API token or update lease ─┐
Terraform / OpenTofu   → /.well-known/terraform.json → /tfe/api/v2/* → discovery, bearer token ──┼→ PostgreSQL
                         (/api/v2/* alias; /tfe/uploads/* PUTs)                                  │
Browser                → /console/* and /api/*                      → console session ───────────┘
```

| Path | Port | Purpose |
| --- | --- | --- |
| `/pulumi/api/*` | `8080` | Pulumi HTTP backend protocol (API token or update lease token) |
| `/.well-known/terraform.json` | `8080` | Public HTTPS service discovery for Terraform and OpenTofu |
| `/tfe/api/v2/*` | `8080` | HCP Terraform-compatible API for `cloud`, `remote`, and CI endpoints (bearer token) |
| `/api/v2/*` | `8080` | Path alias rewritten to `/tfe/api/v2/*` for the `tfe` provider (`go-tfe` calls `/api/v2/*` directly; console API routes under `/api/*` never start with `v2/`) |
| `/tfe/uploads/*` | `8080` | Short-lived, single-upload tokenized URLs where Terraform and OpenTofu `PUT` raw state and JSON renderings |
| `/console/*`, `/api/*` | `8080` | Web console application and session-authenticated console API |
| `/q/health/*`, `/q/metrics` | `9000` | Private management listener for readiness, liveness, and Prometheus metrics |

Pulumi logs in to a URL ending in `/pulumi` so the console and workspace
discovery endpoints can share the root origin.

## Request flows

### Pulumi update

1. The CLI creates an update record and starts it to acquire the stack's
   **lease** — a single database row per stack that refuses concurrent writers
   across all replicas.
2. As resources change, the CLI streams **journal entries** authorized by the
   update's lease token. statedb commits each batch atomically in CLI-assigned
   sequence order.
3. Through a separate endpoint, the CLI streams **engine events** for the
   console's run log and pull request reports. Events are never used to rebuild
   state.
4. While running, the CLI renews its lease (5-minute TTL by default). If the CLI
   crashes, the lease expires on its own.
5. Completing the update records terminal status, releases the lease, increments
   the stack version, and queues background **compaction**, which folds journal
   entries into a new base snapshot under the `stack_state` row lock.

### Workspace state write

1. Terraform or OpenTofu fetches `/.well-known/terraform.json` over HTTPS to
   discover `/tfe/api/v2/*` and authenticates subsequent API calls with a
   statedb bearer token.
2. For state-mutating operations (`apply`, `destroy`, `refresh`), the CLI locks
   the workspace. Unlike a Pulumi lease, a workspace lock has no update ID and
   stays held until the CLI unlocks it (or `force-unlock` releases it).
3. The CLI reads current state, runs providers locally, and announces a new
   state version (`POST .../state-versions`) with its `serial`, `lineage`, and
   `md5`. statedb verifies the caller holds the lock, enforces serial and
   lineage rules, and returns tokenized upload URLs under `/tfe/uploads/*`.
4. The CLI `PUT`s the raw state bytes (plus a JSON rendering used in redacted
   form when client-side encryption makes raw state unreadable). statedb checks
   the MD5 and header fields, writes the new `tofu_state_versions` row alongside
   a completed run row for console history, and the CLI unlocks the workspace.
   Retries with the same serial and MD5 reuse the existing version. Workspaces
   have no journal and never enter Pulumi compaction.

## Storage in PostgreSQL

| Data | Scope | Role |
| --- | --- | --- |
| Journal entries | Pulumi | Ordered state-mutation batches between snapshots |
| Snapshots | Pulumi | Compacted base checkpoints; older snapshots are pruned |
| Service secrets keyset | Pulumi | Encryption keys for Pulumi's `service` secrets provider |
| Workspace state versions | Terraform and OpenTofu | Exact uploaded state bytes by version, plus redacted renderings for unreadable encrypted state |
| Engine events and run metadata | Shared | Pulumi run logs, CI-uploaded workspace plan diffs, drift checks, and PR report metadata |
| Locks | Shared | Pulumi renewable update leases and persistent workspace locks |
| Identity, access, and audit | Shared | Organizations, users, OIDC providers, roles, grants, token hashes, and audit logs |

There is no external queue, cache, or object store. Background workers and
locks coordinate in PostgreSQL, so stateless replicas can scale horizontally
behind a load balancer.

## Credentials and secrets

- **Console sessions** use an encrypted cookie scoped to `Path=/api/`, keeping
  browser credentials off `/pulumi/api/*` and `/tfe/api/v2/*`.
- **API tokens** authenticate people and service accounts to both the Pulumi API
  and the TFE API. Only SHA-256 hashes are stored.
- **Pulumi update lease tokens** authorize journal and event writes for a single
  in-flight Pulumi update on one stack.
- **Authorization** runs on [Cedar](https://www.cedarpolicy.com/) across
  organization roles and per-stack or per-workspace grants. Hidden stacks and
  workspaces return `404`. See
  [Authentication and access](/docs/authentication/).
- **Pulumi secrets** support client-side passphrase and cloud KMS providers as
  well as statedb's `service` secrets provider (Tink AES-256-GCM bound to each
  stack's UUID). Because the `service` keyset lives in PostgreSQL, it protects
  leaked checkpoints and partial dumps rather than a full database compromise.
- **Workspace state** is stored verbatim so MD5 checksums and OpenTofu
  client-side encrypted state round-trip cleanly. Raw state from Terraform or
  unencrypted OpenTofu can contain plaintext secrets; console views and console
  downloads mask values marked sensitive.

## Design reference

| Topic | Document |
| --- | --- |
| Modules and request flow | [Architecture](https://github.com/state-db/statedb/blob/main/design/architecture.md) |
| Updates, journals, and compaction | [Pulumi state lifecycle](https://github.com/state-db/statedb/blob/main/design/pulumi-state-lifecycle.md) |
| Workspaces, locks, state, and CI plans | [Terraform and OpenTofu backend](https://github.com/state-db/statedb/blob/main/design/terraform-backend.md) |
| Tables and invariants | [Database model](https://github.com/state-db/statedb/blob/main/design/db-schema.md) |
| Sessions, tokens, and Cedar | [Authentication and authorization](https://github.com/state-db/statedb/blob/main/design/auth.md) |
| Private stacks and grants | [Stack visibility and grants](https://github.com/state-db/statedb/blob/main/design/stack-sharing.md) |
| Pulumi service secrets | [Service secrets](https://github.com/state-db/statedb/blob/main/design/secrets.md) |
| Startup migrations and upgrades | [Migrations](https://github.com/state-db/statedb/blob/main/design/migrations.md) |
| Capacity, leases, and recovery | [Load and recovery](https://github.com/state-db/statedb/blob/main/design/load-resilience.md) |
| Database credentials and RDS IAM | [Database connections](https://github.com/state-db/statedb/blob/main/design/database-connections.md) |
| The console | [Console](https://github.com/state-db/statedb/blob/main/design/console-ux.md) |
| GitHub pull request reports | [GitHub PR reports](https://github.com/state-db/statedb/blob/main/design/pr-enrichment.md) |
| The native image | [Native image](https://github.com/state-db/statedb/blob/main/design/native-image.md) |
| How releases are built and gated | [Releases](https://github.com/state-db/statedb/blob/main/design/release.md) |

See the [design index](https://github.com/state-db/statedb/tree/main/design) for
the full list, and [CLI compatibility](/docs/compatibility/) for how each
protocol is verified.
