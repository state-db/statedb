---
title: Use the console
description: Manage organizations, identity providers, users, tokens, locks, and compaction from the web console.
---

The console inspects state and administers the service. It does not deploy
anything: only the Pulumi CLI changes cloud resources, and nothing in these
screens can start an update.

The **Manage** group in the sidebar is visible to site administrators.
Organization owners see a narrower version of it, covering members and service
tokens for the organizations they own.

See [authentication and access](/docs/authentication/) for the model behind
these screens: roles, grants, and how authentication works.

## Organizations and members

**Manage → Orgs** lists every organization with its member count, stack count,
and creation date.

![The Organizations screen in the statedb console](/screens/console-organizations.jpg)

Selecting the member count opens role management for that organization. statedb
does not let you remove the last owner, and an organization can only be deleted
once all its stacks are gone.

Removing someone from an organization is how you revoke their access; their
tokens stop working for that organization on the next request.

## Identity providers

**Manage → Providers** is where OpenID Connect providers are configured. Each
row shows the issuer, client ID, callback URL, and status.

![The OIDC Providers screen in the statedb console](/screens/console-providers.jpg)

Register the callback URL with your identity provider first, then add the issuer
URL, client ID, client secret, and scopes here. Scopes must include `openid`.

A provider seeded from environment variables appears read-only, because its
values are re-applied from the environment at every service start.

:::caution
Configure OpenID Connect before you open statedb to normal users. Recovery
access is meant for an identity-provider outage, not for daily sign-in, and it
switches itself off as soon as a provider is enabled.
:::

## Users

**Manage → Users** finds a user and shows their organization memberships.

![The Users screen in the statedb console](/screens/console-users.jpg)

Access follows from those memberships, so this page is where you check why
someone can or cannot see a stack. Site administrators are the exception: that
status comes from the `STATEDB_ADMIN_SUBJECTS` allow-list, not from anything
editable here.

## Service tokens

**Manage → Service tokens** creates credentials for CI. Each service account is
created with one token, valid for 30, 90, or 365 days.

![The Service tokens screen in the statedb console](/screens/console-service-tokens.jpg)

The token is displayed once and never again, so copy it straight into your CI
system's secret store and set it as `PULUMI_ACCESS_TOKEN` there. The list marks
tokens approaching expiry.

Create one account per automation service per organization. Because an account
carries a single token, rotation means creating a replacement, cutting the
pipeline over, and revoking the old one.

## Locks and compaction

**Manage → Operations** shows live update leases and compaction jobs, refreshing
every five seconds.

![The Operations screen in the statedb console](/screens/console-operations.jpg)

An active lock names the stack, the holder, the update, and when the lease
expires. Leases expire on their own five minutes after their last renewal, so an
interrupted run normally clears itself and force-unlock is for the cases where
you cannot wait.

:::caution
Force-unlock cancels the update that held the lease. If the Pulumi process is
still alive, it will fail on its next request to the backend. Use it only when
that process is genuinely gone or stuck.
:::

Compaction folds journal entries into a new snapshot in the background. The
table lists pending, active, completed, and failed jobs; a failed job shows its
last error and retry count. Compaction does not block the CLI, so queued jobs are no reason to delay an update.

## State history

A stack or workspace's **History** tab lists its state versions newest first,
with the run that wrote each one. Anyone who can read the stack can download a
version, with secrets masked. Organization owners can restore an earlier
version as the new current state; the dialog first shows the resources the
restore adds, removes, and changes. A restore changes state only, not
infrastructure, and is recorded in the audit log as `state.rollback`.

A Pulumi stack cannot be restored while an update runs, to a version written
before the stack was renamed, or to a version whose secrets provider differs
from the current one.

## Audit log

**Manage → Audit log** lists recorded sensitive actions, newest first.
Organization owners see their own organizations; site administrators can also
see every organization at once, including console sign-ins and personal CLI
tokens. **Management** lists one row per action. **State & secret access**
lists state exports and downloads, secret decryption, and sensitive output
reads, with one row per actor, credential, and target for each 15-minute
window: its request count, the secrets or outputs read, the names of the
outputs and state versions read, and the client addresses. Filter by action,
credential, actor, target, or period. **Audit log** on a stack or workspace
page opens both tabs for that target.

The [operations guide](/docs/operations/#audit-log) lists what is recorded and
how long it is kept.

## Pull request reports

When an organization connects the statedb GitHub App on the **Integrations**
page, statedb comments a report on a pull request when a preview or update runs
on its head commit and the stack's `vcs:*` tags name its repository. Pulumi
records the commit when it recognizes the CI system, or from the `PULUMI_CI_*`
variables when `PULUMI_CI_SYSTEM` is set. Terraform and OpenTofu plans are reported through the
[GitHub Action](/docs/terraform/#cicd-with-github-actions).

When a preview deletes, replaces, or discards resources, the report and the
preview's console page open with a callout above the change list. It counts
each kind and names up to ten resources by name, type, and action, then how
many more there are. A replacement lists up to three properties that force it,
from the engine's replacement keys and replace diffs. Resources whose type
holds data, such as databases, buckets, queues, disks, key stores, DNS zones,
and Kubernetes volumes and namespaces, are listed first under a stronger
caution. statedb decides this from the type token alone; the types are listed
in [`StatefulTypes`](https://github.com/state-db/statedb/blob/main/modules/persistence/src/main/java/app/statedb/persistence/report/StatefulTypes.java).

To keep a reviewed preview from turning into an unreviewed `pulumi up`:

- Run pull request previews with a **Preview and plan only** service token,
  which cannot lock or write state.
- Keep the deploy token as a secret of a GitHub environment that only the
  default branch can deploy to, with required reviewers, and run `pulumi up` in
  that environment. Required reviewers depend on the repository's GitHub plan:
  every plan offers them for public repositories, but private and internal
  repositories need GitHub Enterprise.
- Ask reviewers to read the callout before approving. A caution about a
  stateful resource calls for a backup or snapshot, or the `protect` resource
  option, before the change goes ahead.

## Drift detection

A drift check compares a stack's state with the real infrastructure and
records what changed outside Pulumi. It runs in your CI with your cloud
credentials. statedb never holds cloud credentials and never runs Pulumi; it
receives only the masked result.

`pulumi refresh --preview-only` is a drift check. It reads the stack's state and
the cloud resources, sends its findings as engine events, and changes no state.
A **Preview and plan only** service token can run it; a refresh that writes
state needs a deploy token. Run it on a schedule:

```yaml
name: network drift
on:
  schedule:
    - cron: "0 6 * * *"
  workflow_dispatch:

permissions:
  contents: read

jobs:
  drift:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - run: |
          curl -fsSL https://get.pulumi.com | sh
          echo "$HOME/.pulumi/bin" >> "$GITHUB_PATH"
      - run: pulumi refresh --preview-only --non-interactive --stack acme/network/prod
        working-directory: infra/network
        env:
          PULUMI_BACKEND_URL: https://statedb.example.com/pulumi
          PULUMI_ACCESS_TOKEN: ${{ secrets.STATEDB_PREVIEW_TOKEN }}
```

The job needs read access to the cloud resources the stack manages, and the
stack's secrets provider if it is not the statedb service.

Each stack shows a drift status from its latest check:

| Status | Meaning |
| --- | --- |
| In sync | The latest check found no drift, or the latest refresh wrote the real infrastructure into state |
| Drifted (N resources) | The latest check found resources or outputs changed outside Pulumi |
| Unknown | No check or refresh in the drift window, 7 days by default; see [Drift status](/docs/operations/#drift-status) |

The status appears on the stack's header and on the home page, whose
**Drifted** filter keeps the projects with drifted stacks and lists those
stacks first. The stack's **Resources** tab
lists the drifted resources and their changed properties, the drifted outputs,
and a link to the check. A stale check's findings stay listed under the Unknown
status. Drift on a resource whose type holds data opens with a caution, because
the next `pulumi up` may revert changes made to it. `pulumi preview --refresh`
is not a drift check, because its changes mix drift with changes to the
program, and neither is a refresh with `--target` or `--exclude`, which covers
part of the stack.

Terraform and OpenTofu workspaces run drift checks through the
[GitHub Action](/docs/terraform/#drift-detection).

## Personal CLI tokens

**Tokens** creates a personal CLI token for your own use. It lasts 24 hours and
carries your access, which suits a laptop but not a pipeline. Use a service account for anything unattended.

The page gives you the three commands to run:

```sh
export PULUMI_ACCESS_TOKEN=<your-token>
pulumi login https://statedb.example.com/pulumi
export PULUMI_CONSOLE_DOMAIN=statedb.example.com
```

That last variable is optional. Setting it lets the CLI print links back into the
console after previews and updates.
