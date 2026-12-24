---
title: PR reports and drift checks
description: Post Pulumi preview and update reports on GitHub pull requests and run scheduled drift checks in CI.
---

Pulumi runs on your CI runner with your cloud credentials and sends engine
events to statedb over HTTPS. statedb can post pull request change reports from
those events through an optional GitHub App and track stack drift from scheduled
`pulumi refresh --preview-only` runs.

For Terraform and OpenTofu CI workflows, see
[GitHub Actions](/docs/terraform/ci/) and
[Drift detection](/docs/terraform/drift/).

## Pull request reports

When an organization connects the statedb GitHub App on **Manage → Integrations**
(requiring `pull_requests: write` only), statedb comments a report on a pull
request whenever a `pulumi preview` or `pulumi up` runs against the pull
request's head commit and the stack's `vcs:*` tags identify its repository.

- Pulumi records the commit and repository automatically on recognized CI
  systems, or from `PULUMI_CI_*` variables when `PULUMI_CI_SYSTEM` is set.
- Set `STATEDB_REPORTS_PUBLIC_BASE_URL` on the statedb service so links in pull
  request comments point to your console.
- Note that the Pulumi CLI formats GitHub Actions build URLs (`ci.build.url`)
  using `github.com` even on GitHub Enterprise Server runners.

### Destructive-change callouts

When a preview deletes, replaces, or discards resources, both the pull request
report and the preview's console page open with a callout above the change list.
The callout counts each destructive action, names up to ten resources by name,
type, and action (plus any remainder count), and lists up to three properties
forcing each replacement from the engine's replacement keys and replace diffs.

Resources whose type holds data — databases, caches, buckets, disks, queues, key
stores, DNS zones, and Kubernetes volumes and namespaces — are listed first
under a stronger caution. statedb matches these from the type token alone in
[`StatefulTypes`](https://github.com/state-db/statedb/blob/main/modules/persistence/src/main/java/app/statedb/persistence/report/StatefulTypes.java).

### Separating preview and deploy jobs

To keep pull request workflows from running an unreviewed `pulumi up`:

- Give pull request preview jobs a **Preview and plan only** service token
  (see [Service accounts](/docs/authentication/#service-accounts)). It can run
  `pulumi preview` and `pulumi refresh --preview-only` (leasing only its own
  dry-run preview or refresh) and read in-scope state, and cannot lease a
  state-changing update, write state, or lock a Terraform or OpenTofu workspace.
  To keep pull request jobs off production secrets completely, scope the pull
  request token to **All except** `prod, *-prod`.
- Store the **Deploy** token in a protected GitHub environment restricted to
  your default branch, and configure required reviewers on that environment to
  gate `pulumi up`. Required reviewers are available on every GitHub plan for
  public repositories and require GitHub Enterprise for private and internal
  repositories.
- Review destructive-change cautions before approving; back up or snapshot
  stateful resources, or set Pulumi's `protect` resource option, before
  proceeding.

## Drift detection

A Pulumi drift check runs `pulumi refresh --preview-only` in your CI with your
cloud credentials. statedb never runs Pulumi and never receives cloud
credentials; it records the resulting engine events and updates the stack's
drift status without mutating stored state.

A **Preview and plan only** service token can run `pulumi refresh --preview-only`
(an applied `pulumi refresh` writes state and requires a **Deploy** token). When
your pull request token excludes `prod, *-prod`, it is refused on production
stacks. Mint a separate **Preview and plan only** token scoped to the checked
stack (such as `STATEDB_DRIFT_TOKEN` with **Only** `network/prod`), store it as
an environment secret in a GitHub environment restricted to your default branch
(such as `production-drift`) so edited pull request workflows cannot read a
repository-level production secret, and bind the drift job to that environment:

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
    environment: production-drift
    steps:
      - uses: actions/checkout@v4
      - run: |
          curl -fsSL https://get.pulumi.com | sh
          echo "$HOME/.pulumi/bin" >> "$GITHUB_PATH"
      - run: pulumi refresh --preview-only --non-interactive --stack acme/network/prod
        working-directory: infra/network
        env:
          PULUMI_BACKEND_URL: https://statedb.example.com/pulumi
          PULUMI_ACCESS_TOKEN: ${{ secrets.STATEDB_DRIFT_TOKEN }}
```

The runner needs read access to the cloud resources managed by the stack, plus
credentials for the stack's secrets provider if it uses an external KMS or
passphrase rather than statedb's service secrets provider. Leave
`PULUMI_SKIP_CONFIRMATIONS` unset on the drift step so it does not imply `--yes`
alongside `--preview-only`.

:::note
`pulumi preview --refresh` is not recorded as a drift check because its diff
combines infrastructure drift with pending program edits. Partial refreshes with
`--target` or `--exclude` are also excluded because they do not cover the whole
stack.
:::

See [Use the console](/docs/management/#drift-status) for how `In sync`,
`Drifted`, and `Unknown` appear in the console (including stateful-resource
drift cautions when the next `pulumi up` could revert out-of-band data changes),
and [Operate statedb](/docs/operations/#drift-status) for configuring
`STATEDB_DRIFT_WINDOW`.
