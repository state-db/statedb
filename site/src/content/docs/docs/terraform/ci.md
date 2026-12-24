---
title: GitHub Actions
description: Plan on pull requests and apply verified plans on merge with the statedb Terraform and OpenTofu GitHub Action.
---

Because Terraform and OpenTofu run on your runner rather than inside statedb,
statedb sees plans and drift checks when CI uploads them. The
`state-db/statedb/actions/terraform` GitHub Action drives these workflows:

- [Review and apply on merge](#review-and-apply-on-merge) — plan on pull
  requests and apply on merge when the fresh plan matches the review.
- [Plan promotion](/docs/terraform/promotion/) — promote a recorded plan by ID,
  or apply a pull request's reviewed plan before merge.
- [Pull request sandboxes](/docs/terraform/sandboxes/) — create and destroy an
  isolated workspace per pull request.
- [Drift detection](/docs/terraform/drift/) — run scheduled refresh-only checks.
- [CI API](/docs/terraform/api/) — call the underlying HTTP routes from any CI
  system.

## Prerequisites

- Terraform and OpenTofu require statedb 0.3.0 or later.
- Your statedb host must be reachable over trusted HTTPS from your GitHub
  Actions runners.
- Each job needs the cloud provider credentials that your configuration uses.
  statedb never receives those credentials.
- Check a matching `cloud` block into `infra/network` naming the same
  `hostname`, `organization`, and `workspace` as the workflow:

  ```hcl
  terraform {
    cloud {
      hostname     = "statedb.example.com"
      organization = "acme"

      workspaces {
        name = "network-prod"
      }
    }
  }
  ```

  Outside [pull request sandboxes](/docs/terraform/sandboxes/), the action uses
  `workspace` for statedb API requests and sets `TF_WORKSPACE` only when
  `sandbox: true`, so `terraform init` and `tofu init` read `network-prod` from
  this `cloud` block.
- Initialize `network-prod` once before running pull request CI. Because
  `STATEDB_PLAN_TOKEN` (**Preview and plan only**) cannot create workspaces, run
  `terraform init` or `tofu init` in `infra/network` once with a credential that
  can create workspaces (a personal CLI token from an organization `owner` or
  `member`, or a service token with **Allow this token to create and delete
  stacks**), or create `network-prod` with the
  [`tfe` provider](/docs/terraform/provider/). Subsequent CI jobs use the scoped
  tokens below.

## Review and apply on merge

1. On a pull request, the action plans the workspace with `-lock=false`, records
   the masked changes and a keyed digest in statedb, and comments the report on
   the pull request.
2. On a push to the default branch, the action finds the merged pull request,
   plans again, and applies only if the fresh plan produces the exact same
   changes as the newest plan reviewed on that pull request, sensitive values
   included. Otherwise the job exits non-zero without applying.
3. After `apply`, the action links the new state version to the pull request,
   commit, and reviewed plan (`Matches review` in the console), and records the
   repository and working directory for home-page grouping.

Mint two service tokens (see
[Service accounts](/docs/authentication/#service-accounts)):

| Secret | Can | Stacks | Used by |
| --- | --- | --- | --- |
| `STATEDB_PLAN_TOKEN` | Preview and plan only | Only `network-prod` | Pull request jobs, which plan with `lock: false` |
| `STATEDB_APPLY_TOKEN` | Deploy | Only `network-prod` | The apply job, stored in a protected GitHub environment |

A preview-only token cannot lock a workspace, write state, verify a merge plan,
or link an apply, so an edited pull request workflow cannot mutate state.
Planning still reads the workspace's state and secrets; to keep pull request
jobs off production state altogether, scope their token to **All except**
`prod, *-prod` and plan non-production workspaces only.

```yaml
name: network
on:
  pull_request:
    paths: [infra/network/**]
  push:
    branches: [main]
    paths: [infra/network/**]

permissions:
  contents: read
  pull-requests: write

jobs:
  plan:
    if: github.event_name == 'pull_request'
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: hashicorp/setup-terraform@v3
        with:
          terraform_wrapper: false
      - uses: state-db/statedb/actions/terraform@main
        with:
          mode: plan
          lock: false
          hostname: statedb.example.com
          organization: acme
          workspace: network-prod
          token: ${{ secrets.STATEDB_PLAN_TOKEN }}
          working-directory: infra/network

  apply:
    if: github.event_name == 'push'
    runs-on: ubuntu-latest
    # Applies for one workspace run one at a time. Cancelling a job mid-apply
    # leaves the workspace locked until `force-unlock`.
    concurrency:
      group: statedb-network
      cancel-in-progress: false
    # Keep the apply token in a protected environment.
    environment: production
    steps:
      - uses: actions/checkout@v4
      - uses: hashicorp/setup-terraform@v3
        with:
          terraform_wrapper: false
      - uses: state-db/statedb/actions/terraform@main
        with:
          mode: apply
          hostname: statedb.example.com
          organization: acme
          workspace: network-prod
          token: ${{ secrets.STATEDB_APPLY_TOKEN }}
          working-directory: infra/network
```

For OpenTofu, install the CLI with `opentofu/setup-opentofu` and pass
`cli: tofu`. Without `lock: false`, `mode: plan` acquires the workspace lock and
requires a deploy token. The action refuses pull requests from forks in every
mode, so workflows on `pull_request_target` or `issue_comment` never execute a
fork's code with your token.

Only `resource_changes` and `output_changes` leave the runner. statedb masks
sensitive values as `[secret]` and values known only after apply as `[unknown]`,
stores the masked changes and keyed digest, and discards the plan payload. When
the organization's statedb GitHub App is connected, statedb posts the pull
request comment and the action skips commenting. Set
`statedb.reports.public-base-url` (or `STATEDB_REPORTS_PUBLIC_BASE_URL`) so
report links resolve to your console.

## Protecting the apply job

Plan matching and human approval are separate controls:

- **Plan matching (statedb)** checks that the apply job's fresh plan produces
  the same resource and output changes as the reviewed plan before `apply` runs.
  It does not check who approved a pull request or deployment on GitHub.
- **Human approval (GitHub environment)** controls who can release the apply job
  and read `STATEDB_APPLY_TOKEN`. Store `STATEDB_APPLY_TOKEN` as an environment
  secret on a protected GitHub environment (such as `production`) restricted to
  your default branch, and configure required reviewers on that environment.
  Required reviewers are available on every GitHub plan for public repositories
  and require GitHub Enterprise for private and internal repositories; without
  them, branch deployment rules on the environment still keep the deploy token
  off pull request branches.
- **Token separation** ensures pull request jobs receive only
  `STATEDB_PLAN_TOKEN` (**Preview and plan only**), which cannot lock or write
  state.

Ask reviewers to check the destructive-changes callout on the pull request
before approving the merge or environment deployment.

## Destructive changes

When a plan deletes, replaces, or forgets resources, the pull request comment
and the plan's console page open with a callout above the change list. It counts
replacements, deletions, and forgets, lists up to ten resources by address,
type, and action (plus any remainder count), and names up to three attributes
from `replace_paths` that force each replacement. Resources moved with a `moved`
block appear as separate `move` entries rather than replacements or deletions.

<figure class="doc-figure">
  <a href="/screens/terraform-plan.webp">
    <img
      src="/screens/terraform-plan.webp"
      alt="The plan replaces demo_router because triggers_replace changed, deletes demo_legacy and moves demo_edge to demo_gateway."
      width="1160"
      height="888"
      loading="lazy"
    />
  </a>
  <figcaption>A move appears separately from a replacement and a deletion.</figcaption>
</figure>

Resources whose type holds data are listed first under a stronger caution:
databases, caches, queues and streams, object, block, and file storage, key and
secret stores, DNS zones, and Kubernetes volumes and namespaces across AWS,
Google Cloud, Azure, Kubernetes, Cloudflare, and DigitalOcean. statedb matches
these by resource type name in
[`StatefulTypes`](https://github.com/state-db/statedb/blob/main/modules/persistence/src/main/java/app/statedb/persistence/report/StatefulTypes.java).
Back up or snapshot stateful resources, or add a `prevent_destroy` lifecycle
rule, before approving destructive changes.

## CI run links

Every plan, apply, and drift check recorded by the action sends its workflow run
attempt URL (`$GITHUB_SERVER_URL/<owner>/<repo>/actions/runs/<id>/attempts/<n>`)
with the workflow and job names. The console shows **Open CI run** on the run
page and links to it from the pull request report. statedb retains a CI run URL
only when it is an `https` GitHub Actions run URL on `github.com` or on an
enabled VCS connection host of the organization.

## GitHub Enterprise Server

The action reads `GITHUB_SERVER_URL` and `GITHUB_API_URL` from the runner
environment, so it posts pull request comments directly to GitHub Enterprise
Server and sends that host with each plan and apply.

Because the built-in GitHub App integration connects to `github.com`, runs from
 a GitHub Enterprise Server host without an enabled VCS connection omit the
console's repository tag and CI run link, and the action posts comments itself
using `GITHUB_TOKEN`. statedb still records the host and CI run identifier for
verification, so plan matching before and on merge works the same way as on
`github.com`.
