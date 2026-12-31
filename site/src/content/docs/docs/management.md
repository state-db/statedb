---
title: Use the console
description: Inspect stacks and workspaces, browse resources, outputs, activity and state history, and administer organizations, providers, tokens, locks, and audit logs.
---

The statedb web console lets you inspect Pulumi stacks and Terraform or OpenTofu
workspaces and administer organizations, authentication, locks, and audit logs.
Nothing in the console executes deployments or plans; cloud changes come only
from your CLI.

See [Authentication and access](/docs/authentication/) for organization roles,
grants, and token scopes.

## Inventory

**Stacks** in the sidebar opens the organization's inventory of Pulumi projects
and stacks alongside Terraform and OpenTofu workspaces:

- Pulumi stacks are grouped under their Pulumi project (`acme / payments-api / prod`).
- Terraform and OpenTofu workspaces are grouped by the repository and directory
  holding their configuration, or by Terraform project under **Not linked to a
  repository**; see [Projects and workspaces](/docs/terraform/workspaces/).
- Both Terraform and OpenTofu workspaces carry the **Terraform** kind badge. The
  version field on the workspace header and history rows (`Terraform 1.10.5` or
  `OpenTofu 1.9.0`) identifies which CLI wrote the state.

Use the search bar and status filters — including **Drifted** — to narrow large
organizations quickly.

## Resources

A stack or workspace's **Resources** tab lists current resources in searchable
flat or tree views, with provider filters and drift highlights. Values marked
secret or sensitive remain masked as `[secret]`.

Selecting a Pulumi resource opens its detail drawer with **Properties**,
**Relationships** (linking directly to its parent, provider, and dependencies),
and **Identity**.

<figure class="doc-figure">
  <a href="/screens/pulumi-relationships.webp">
    <img
      src="/screens/pulumi-relationships.webp"
      alt="The selected demo-health command links to parent demo-origin, provider default and dependency demo-release."
      width="1160"
      height="492"
      loading="lazy"
    />
  </a>
  <figcaption>Follow a Pulumi resource’s parent, provider and dependencies from Relationships.</figcaption>
</figure>

## Outputs

The **Outputs** tab lists plain and secret or sensitive root outputs, lets you
filter to **Plaintext** or **Secrets**, and copies redacted JSON. Secret and
sensitive values stay masked in the browser; on workspaces with secret outputs,
the tab shows the local CLI command (`terraform output -json` or
`tofu output -json`) to read decrypted values on your machine.

## Runs

The **Runs** tab lists runs recorded for the stack or workspace:

- **Pulumi stacks** show `Update vN`, `Refresh`, `Destroy`, `Preview`, and
  `Drift check` runs, each with engine event logs, resource diffs, duration, and
  links to the CI run, pull request, and commit when recorded.
- **Terraform and OpenTofu workspaces** show applied state writes (`State vN`),
  CI-uploaded plans (`Plan`), and CI-uploaded refresh-only checks (`Drift
  check`). Applied workspace runs derive their resource and output diffs by
  comparing consecutive state versions and have no streaming apply log.

## State history

The **State history** tab lists state versions newest first, with the run and actor
that produced each version (plus the Terraform `serial` on workspaces).

- **Download** saves a JSON copy with all marked secret or sensitive values
  replaced by `[secret]`.
- **Restore…** (available to organization `owner`s) previews how recorded
  resources would be added, changed, or removed against current state before
  writing the chosen version as a new current version. Restoring updates state
  only and does not touch cloud infrastructure; every restore is recorded in the
  audit log as `state.rollback`.
  - Pulumi refuses a restore while an update runs, across a stack rename
    boundary, or across a secrets-provider change.
  - Workspaces refuse a restore while any lock is held, when a newer version has
    arrived since opening the dialog, across different state lineages, or on
    client-side encrypted state; see
    [State and recovery](/docs/terraform/state/#state-history-and-rollback).

## Drift status

<span id="drift-detection"></span>

Each stack and workspace displays a drift badge derived from its latest
completed drift check:

| Status | Meaning |
| --- | --- |
| `In sync` | The latest drift check found no changes (or, on Pulumi, the latest applied `refresh` aligned state with cloud resources). |
| `Drifted (N resources)` | The latest check detected resources or outputs changed outside the CLI. |
| `Unknown` | No drift check has completed within the configured drift window (`7d` by default; see [Drift status in Operate statedb](/docs/operations/#drift-status)). |

The **Drifted** filter on the home page shows only stacks and workspaces with
drift. Select the drift badge on a stack or workspace to view its latest check in
**Resources**: drifted resources, changed properties or attribute paths, drifted
outputs, and a link to the check. Select a drifted resource to inspect its
recorded state. Findings from an older check remain visible under `Unknown`.
Drift on a resource whose type holds data opens with a caution because the next
`pulumi up`, `terraform apply`, or `tofu apply` may revert out-of-band changes
to data it holds.

To run scheduled drift checks from CI, see:

- [Pulumi PR reports and drift checks](/docs/pulumi/ci/#drift-detection)
- [Terraform and OpenTofu drift detection](/docs/terraform/drift/)

## Pull request reports

statedb formats pull request change reports — including destructive-change and
stateful-resource cautions — for both Pulumi previews/updates and CI-uploaded
Terraform or OpenTofu plans. For setup and workflow examples, see:

- [Pulumi PR reports and drift checks](/docs/pulumi/ci/#pull-request-reports)
- [Terraform and OpenTofu GitHub Actions](/docs/terraform/ci/)

## Active locks and Pulumi compaction

Under **Manage → Operations** (visible to site administrators, refreshing every
five seconds), **Active locks** lists both lock types in one table:

| Lock type | Expires | Update | Force-unlock behavior |
| --- | --- | --- | --- |
| Pulumi update lease | Countdown (`5m` TTL from last renewal; expired leases excluded) | Links to the running `Update #N` | Cancels the update and deletes its lease; a running Pulumi CLI fails on its next request. |
| Workspace lock | `When unlocked` | `—` (no update ID) | Deletes the workspace lock row; a running Terraform or OpenTofu CLI fails on its next state write. |

:::caution
Confirm the CLI process has genuinely stopped or hung before using **Force
unlock**. Releasing a lease or workspace lock does not terminate a remote CLI
process.
:::

Below **Active locks**, the **Pulumi compaction** table shows pending, active,
completed, and failed background jobs folding Pulumi journal entries into base
snapshots. Queued compaction jobs never block CLI operations. Terraform and
OpenTofu workspaces do not use journals and do not appear in compaction.

## Organizations, providers, users, and tokens

Site administrators see the full **Manage** group; organization `owner`s manage
members, service tokens, integrations, projects, and audit logs for their own
organizations.

- **Manage → Orgs** creates organizations, manages member roles, and deletes
  empty organizations. Removing a member revokes their organization access on
  the next request, and statedb prevents removing the last `owner`.
- **Manage → Providers** configures OpenID Connect issuers (`openid` scope
  required). Environment-seeded bootstrap providers appear read-only. Enabling
  any provider automatically disables local recovery sign-in.
- **Manage → Users** inspects human and service identities and their
  organization roles. Site administrator status comes from
  `STATEDB_ADMIN_SUBJECTS`.
- **Manage → Service tokens** mints 30-, 90-, or 365-day CI credentials scoped
  by capability (**Preview and plan only** or **Deploy**) and stack/workspace
  name patterns. Each token is shown once for `PULUMI_ACCESS_TOKEN` or
  `TF_TOKEN_<host>`.
- **Tokens** creates a 24-hour personal CLI token carrying your own access. For
  browser approval with `pulumi login` and token paste with `terraform login` or
  `tofu login`, see
  [Sign in from the CLI](/docs/authentication/#sign-in-from-the-cli).

## Audit log

**Manage → Audit log** records sensitive actions newest first across two tabs.
Organization `owner`s see events for their own organizations; site
administrators can also view all organizations at once (including console
sign-ins and personal CLI tokens) and filter by action, credential, actor,
target, or period:

- **Management** logs one row per event (force-unlocks, cancels, imports, forced
  workspace state writes that override serial or lineage checks, deletes,
  renames, project changes and workspace moves, repository links, token creation
  and revocation, membership and organization changes, and console sign-ins).
- **State & secret access** aggregates state exports/downloads, secret
  decryptions, and sensitive workspace output reads in 15-minute windows per
  actor, credential, and target, showing request counts, secret or output
  counts, output and state-version names, and client addresses.

Selecting **Audit log** on an individual stack or workspace filters both tabs to
that target. Recorded fields and retention settings are covered in
[Operate statedb](/docs/operations/#audit-log).
