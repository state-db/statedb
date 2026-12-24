---
title: Operate statedb
description: Upgrades, backups, replicas, sizing, monitoring, audit retention, and recovery for Pulumi stacks and Terraform or OpenTofu workspaces.
---

Operating statedb means running one stateless container service against one
PostgreSQL database. For initial installation and environment variables, see
[Self-managed installation](/docs/deployment/).

## Upgrades

Replace the container image to upgrade. Schema migrations ship inside the image
and run automatically under a PostgreSQL lock at startup before readiness
passes:

- Keep existing tasks serving until a new task passes `/q/health/ready`, and
  enable automatic deployment rollback if new tasks fail readiness.
- If a migration fails, the new task exits while old tasks continue serving.
- Allow stopping tasks more than 30 seconds of termination grace so in-flight
  Pulumi journal batches, engine events, and workspace state uploads finish
  cleanly.

Migrations are expand-only across adjacent releases and tested by upgrading from
the previous release. Upgrade one release at a time and check the release notes
before rolling back.

## Backups

A single PostgreSQL backup — via managed snapshots, WAL archiving, or `pg_dump`
— captures Pulumi checkpoints and journals, workspace state versions, run
history, organizations, memberships, grants, token hashes, audit logs, and the
Pulumi service secrets keyset together.

:::caution
Protect database backups with the same controls as the live database. Backups
contain the keyset for Pulumi's `service` secrets provider as well as raw
Terraform and unencrypted OpenTofu state versions, which can hold secret values
in plaintext. If you use OpenTofu client-side state encryption, back up your
OpenTofu encryption keys independently — statedb never holds them.
:::

Test restores regularly in an isolated environment: restore into a separate
PostgreSQL database, start the matching statedb version against it, and verify
reads from the CLI using `pulumi stack export` for a Pulumi stack or
`terraform state pull` / `tofu state pull` for a workspace. (CLI `state pull`
verifies the raw stored state bytes, whereas **Download** in the web console
returns a masked copy.)

## Replicas

Locks, leases, and background workers coordinate through PostgreSQL, so a load
balancer can route requests to any healthy replica. Configure every replica with
the same database and the exact same `STATEDB_SESSION_ENCRYPTION_SECRET`.

Per-stack and per-workspace grant changes apply immediately on the replica that
wrote them and propagate to peer replicas on a poll interval:

| Variable | Default | Meaning |
| --- | --- | --- |
| `STATEDB_POLICY_RELOAD_POLL_INTERVAL` | `5s` | How often each replica reloads grant changes |

## Sizing

Start production replicas at 1 vCPU and 2 GiB RAM with an explicit container
memory limit (the native heap is capped at 60% of container memory, leaving
headroom for off-heap buffers and thread stacks).

- **Pulumi checkpoint assembly** holds an exported deployment in memory while
  replaying journal entries onto the latest snapshot, so memory usage scales
  with your largest concurrent Pulumi deployments.
- **Pulumi journal and event batching** is controlled by:

  | Variable | Default | Meaning |
  | --- | --- | --- |
  | `STATEDB_DB_INSERT_BATCH_SIZE` | `50` | Rows per Pulumi journal or event insert batch (`0` disables batching) |
  | `STATEDB_DB_REWRITE_BATCHED_INSERTS` | `true` | Rewrite batched inserts into multi-row SQL statements |

- **Workspace state size** is bounded by the HTTP request body limit (`10 MB` by
  default). Raise `QUARKUS_HTTP_LIMITS_MAX_BODY_SIZE` if you store larger raw
  workspace state files.

## Health and monitoring

| Purpose | Port | Path |
| --- | --- | --- |
| Readiness | `9000` | `/q/health/ready` |
| Liveness | `9000` | `/q/health/live` |
| Liveness (public fallback when a load balancer cannot reach `9000`) | `8080` | `/health/live` |
| Prometheus metrics | `9000` | `/q/metrics` |

Readiness checks database connectivity and an authorization self-test. Public
`/health/live` avoids database and worker threads so heavy write traffic cannot
trip liveness probes.

Monitor database connection pool gauges first. statedb logs HTTP requests slower
than 250 ms alongside pool statistics, and SQL statements slower than 100 ms.
Because background workers poll PostgreSQL every few seconds, scale-to-zero
serverless databases will remain awake while statedb runs.

## Audit log

Management and data-access audit records are stored in PostgreSQL and pruned
after their retention windows:

- **Management events** record the actor, client address, and user agent (plus
  the token, organization, and target when applicable) for force-unlocks,
  `pulumi cancel`, `pulumi stack import`, forced workspace state writes that
  override serial or lineage checks, stack and workspace deletes and renames,
  Terraform project changes and workspace moves, repository links, service and
  personal CLI token creation and revocation, membership changes, organization
  creation and deletion, and console sign-ins (including recovery login).
- **State and secret access** counts every state export and download, secret
  decryption, and sensitive workspace output read (including reads during `up`,
  `preview`, `plan`, and `apply`) in 15-minute windows per actor, credential,
  and target, recording request counts, secret or output counts, up to 16 client
  addresses, and up to 16 output and state-version names. Secret values, state,
  and raw tokens are never stored.

| Variable | Default | Meaning |
| --- | --- | --- |
| `STATEDB_AUDIT_RETENTION` | `365d` | Retention for management audit events |
| `STATEDB_AUDIT_DATA_ACCESS_RETENTION` | `90d` | Retention for 15-minute state and secret access windows after each window ends |

Set `QUARKUS_HTTP_PROXY_PROXY_ADDRESS_FORWARDING=true` behind a trusted reverse
proxy or load balancer so audit entries record the forwarded client IP rather
than the connecting address.

## Drift status

A stack or workspace's drift status comes from its latest CI drift check (see
[Pulumi PR reports and drift checks](/docs/pulumi/ci/#drift-detection),
[Terraform and OpenTofu drift detection](/docs/terraform/drift/), and
[Use the console](/docs/management/#drift-status)). Checks older than the drift
window read as `Unknown`:

| Variable | Default | Meaning |
| --- | --- | --- |
| `STATEDB_DRIFT_WINDOW` | `7d` | Maximum age of a drift check before status becomes `Unknown` |

## Recovery

<span id="interrupted-updates"></span>

### Interrupted Pulumi updates

A running Pulumi update holds a stack lease and renews it every 2.5 minutes
(5-minute TTL). If the CLI is killed, the lease expires five minutes after its
last renewal, statedb marks the abandoned update failed, and the next update can
proceed.

- To release the lease immediately after confirming the Pulumi process is gone,
  run `pulumi cancel` or click **Force unlock** under **Manage → Operations →
  Active locks**.
- If the next run reports pending operations from in-flight provider calls,
  reconcile them with `pulumi refresh --clear-pending-creates` or
  `--import-pending-creates`.
- If all statedb replicas are unreachable for more than 2.5 minutes, active
  Pulumi updates fail lease renewal while committed journal entries remain
  intact in PostgreSQL.

### Locked workspaces

Terraform and OpenTofu workspace locks do not expire on a timer; they stay held
until unlocked.

1. Confirm that the CLI process or CI job that acquired the lock has genuinely
   stopped. Releasing a lock while a writer is still running causes that writer
   to fail on its next state upload.
2. To release your own abandoned lock, run
   `terraform force-unlock <org>/<workspace>` or
   `tofu force-unlock <org>/<workspace>`.
3. To release a lock held by another user or a terminated CI service account, a
   site administrator can use **Force unlock** under **Manage → Operations →
   Active locks** in the console.

See [State and recovery](/docs/terraform/state/) for restoring an earlier
workspace state version.

## Losing the identity provider

During an OpenID Connect provider outage, existing personal CLI tokens and CI
service tokens continue working until expiry. For emergency console access, see
[Recovery access](/docs/deployment/#recovery-access).

## Moving off statedb

- **Pulumi stacks**: export standard checkpoint JSON with `pulumi stack export`;
  see [Migrate Pulumi stacks](/docs/migration/).
- **Terraform and OpenTofu workspaces**: read the raw state file with
  `terraform state pull` or `tofu state pull` (requires secret-read permission),
  or replace the `cloud` block with another backend and run `init -migrate-state`.
  Do not use the console's **Download state** button for migration, because
  console downloads mask sensitive values as `[secret]`.
