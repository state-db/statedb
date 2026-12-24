---
title: Plan promotion
description: Promote a recorded Terraform or OpenTofu plan by ID, or apply a pull request's reviewed plan before merge.
---

In addition to [review and apply on merge](/docs/terraform/ci/#review-and-apply-on-merge),
the `state-db/statedb/actions/terraform` action supports promoting a recorded
plan by ID without a pull request and applying an open pull request's reviewed
plan before merge.

In both workflows, statedb enforces plan matching while a protected GitHub
environment owns human approval and holds the deploy token.

## Prerequisites

- Terraform and OpenTofu require statedb 0.3.0 or later.
- Check a matching `cloud` block naming `network-prod` into `infra/network` and
  initialize `network-prod` once with workspace-creation permissions before
  running CI; see [GitHub Actions prerequisites](/docs/terraform/ci/#prerequisites).
- Store `STATEDB_APPLY_TOKEN` (**Deploy**) in a protected GitHub environment. If
  you require reviewer sign-off before apply, configure required reviewers on
  that environment (GitHub Enterprise is required for private and internal
  repositories).

## Promote a plan by ID

A plan recorded without a pull request can be applied later by its ID, such as
from a release tag or manual dispatch:

1. The `plan` job records a plan with `lock: false` and outputs `plan-id`.
2. The `apply` job receives `plan-id`, runs a fresh plan, and verifies it
   against that recorded plan. statedb refuses unless the plan belongs to the
   same workspace, is not bound to a pull request, has not already been applied,
   and matches every resource and output change. No pull request is read.
3. When a promotion verification with changes passes, statedb approves that plan
   for the current CI run (`run-url` without the attempt number). Rerunning the
   same CI run can retry a failed apply; any other run is refused with
   `plan already approved`, so record a fresh plan to start a new run.

| Job | Token | Stacks |
| --- | --- | --- |
| `plan` | Preview and plan only (`STATEDB_PLAN_TOKEN`) | Only `network-prod` |
| `apply` | Deploy (`STATEDB_APPLY_TOKEN`), in a protected environment | Only `network-prod` |

```yaml
name: network release
on:
  workflow_dispatch:
    inputs:
      plan-id:
        description: Plan to apply; empty records a new plan
        default: ""

permissions:
  contents: read

jobs:
  plan:
    if: inputs.plan-id == ''
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: hashicorp/setup-terraform@v3
        with:
          terraform_wrapper: false
      - id: plan
        uses: state-db/statedb/actions/terraform@main
        with:
          mode: plan
          lock: false
          hostname: statedb.example.com
          organization: acme
          workspace: network-prod
          token: ${{ secrets.STATEDB_PLAN_TOKEN }}
          working-directory: infra/network
      - run: |
          echo "Plan ${{ steps.plan.outputs.plan-id }}: ${{ steps.plan.outputs.console-url }}" >> "$GITHUB_STEP_SUMMARY"

  apply:
    if: inputs.plan-id != ''
    runs-on: ubuntu-latest
    concurrency:
      group: statedb-network
      cancel-in-progress: false
    environment: production
    steps:
      - uses: actions/checkout@v4
      - uses: hashicorp/setup-terraform@v3
        with:
          terraform_wrapper: false
      - uses: state-db/statedb/actions/terraform@main
        with:
          mode: apply
          plan-id: ${{ inputs.plan-id }}
          hostname: statedb.example.com
          organization: acme
          workspace: network-prod
          token: ${{ secrets.STATEDB_APPLY_TOKEN }}
          working-directory: infra/network
```

Run the `apply` job on the same commit that `plan` checked out so configuration
changes do not cause a mismatch. You can also record the plan automatically on a
tag push and trigger the `apply` job later via `workflow_dispatch`.

## Apply before merge

Running `mode: apply` against an open pull request applies the plan reviewed for
that pull request's current head commit before merge:

1. The pull request's plans are recorded by the `plan` job in
   [Review and apply on merge](/docs/terraform/ci/#review-and-apply-on-merge).
2. When triggered for an open pull request, the `apply` job reads the pull
   request, plans again, and verifies that the fresh plan matches the newest
   plan recorded for that exact head commit. If commits were pushed after the
   last plan, verification fails with `the head moved after the last review`.
3. A passing before-merge verification with changes approves the reviewed plan
   for that CI run. Before running `apply`, the action re-reads the pull request
   and aborts if its head moved, if it came from a fork, if `pull-request` does
   not match the triggering event's pull request, or if it already merged.
4. After `apply`, the action updates its pull request comment with links to the
   state version and CI run.
5. When the pull request later merges, the default-branch `apply` job sees that
   the reviewed plan was already applied and applies nothing. If the merge
   commit plans no further changes, the merge job succeeds and notes
   `Already applied before merge as state vN by CI run` with links in the pull
   request comment and step summary; if the merge commit introduces unreviewed
   changes, the merge job fails.

The action does not inspect GitHub pull request review approvals. Gate the
`apply` job with a protected GitHub environment whose required reviewers provide
human approval before the job starts.

| Job | Token | Stacks |
| --- | --- | --- |
| `apply` | Deploy (`STATEDB_APPLY_TOKEN`), in a protected environment | Only `network-prod` |

```yaml
name: network apply before merge
on:
  workflow_dispatch:
    inputs:
      pull-request:
        description: Pull request to apply
        required: true

permissions:
  contents: read
  pull-requests: write

jobs:
  apply:
    runs-on: ubuntu-latest
    concurrency:
      group: statedb-network
      cancel-in-progress: false
    environment: production
    steps:
      - uses: actions/checkout@v4
        with:
          ref: refs/pull/${{ inputs.pull-request }}/merge
          fetch-depth: 2
      - uses: hashicorp/setup-terraform@v3
        with:
          terraform_wrapper: false
      - uses: state-db/statedb/actions/terraform@main
        with:
          mode: apply
          pull-request: ${{ inputs.pull-request }}
          hostname: statedb.example.com
          organization: acme
          workspace: network-prod
          token: ${{ secrets.STATEDB_APPLY_TOKEN }}
          working-directory: infra/network
```

### Checkout requirements for apply before merge

Check out the same tree that the pull request `plan` job planned:

- On `pull_request`, `pull_request_review`, and pull request `issue_comment`
  events, the action reads the pull request number directly from the event
  payload; pass `pull-request` only when the triggering event does not carry it
  (such as `workflow_dispatch`).
- On `pull_request` events, `actions/checkout` checks out `refs/pull/<n>/merge`
  by default, and the action binds the apply to `pull_request.head.sha` from the
  event, so the job must check out that event's code.
- On `workflow_dispatch`, `issue_comment`, or `pull_request_review` triggers,
  the action resolves the checked-out commit with `git rev-parse HEAD` in the
  working directory. Checking out `refs/pull/<n>/merge` requires
  `fetch-depth: 2` so the merge commit's parents are available to match the pull
  request head.
- Triggers without a git checkout cannot run apply before merge. Recording a
  plan (`mode: plan`) does not require a git checkout.
