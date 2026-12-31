---
title: Pull request sandboxes
description: Create, update, and tear down an isolated Terraform or OpenTofu workspace per pull request.
---

With `sandbox: true`, the `state-db/statedb/actions/terraform` action creates
and updates a dedicated workspace for each open pull request, and
`mode: destroy-sandbox` destroys its cloud resources and deletes the workspace
when the pull request closes.

## Prerequisites

- Terraform and OpenTofu require statedb 0.3.0 or later.
- Point the workflow's cloud provider credentials at a non-production account.
  Sandbox jobs apply changes directly on every push to an open pull request.

## Configuration and workspace naming

Because each pull request targets its own workspace, omit the `workspaces` block
from the configuration's `cloud` block:

```hcl
terraform {
  cloud {
    hostname     = "statedb.example.com"
    organization = "acme"
  }
}
```

The action creates the sandbox workspace through the API before `init` (neither
CLI creates a workspace named only by `TF_WORKSPACE`), then exports
`TF_WORKSPACE` — and `TF_CLOUD_PROJECT` when `project` is set. Other jobs using
the same configuration set `TF_WORKSPACE` themselves.

By default, `workspace-template` is `pr-{owner}_{repo}-{number}`, which names
sandboxes `pr-<owner>_<repository>-<number>`. Keep `{owner}`, `{repo}`, and
`{number}` in custom templates so two repositories in the same organization do
not share sandbox names. Because the template does not include the VCS host, the
same `owner/repo` name on two hosts in one organization also produces the same
sandbox names unless you add a literal host prefix to `workspace-template` (such
as `pr-ghes-{owner}_{repo}-{number}`).

## Token scope

A service token's stack scope matches every workspace and Pulumi stack in the
organization that fits its patterns, so `Only pr-*` reaches `pr-*` workspaces
and Pulumi stacks across all repositories in the organization. Scope each
repository's sandbox token to its own repository prefix matching
`workspace-template` (and `project`, when set). For repository `acme/infra` with
`project: sandboxes`:

| Job | Token | Stacks |
| --- | --- | --- |
| `sandbox`, `cleanup` | Deploy, with **Allow this token to create and delete stacks** (`STATEDB_SANDBOX_TOKEN`) | Only `sandboxes/pr-acme_infra-*` (or `Only pr-acme_infra-*` without `project`) |

## Workflow

```yaml
name: network sandbox
on:
  pull_request:
    types: [opened, synchronize, reopened, closed]
    paths: [infra/network/**]

permissions:
  contents: read
  pull-requests: write

jobs:
  sandbox:
    if: github.event.action != 'closed'
    runs-on: ubuntu-latest
    concurrency:
      group: statedb-sandbox-${{ github.event.number }}
      cancel-in-progress: false
    steps:
      - uses: actions/checkout@v4
      - uses: hashicorp/setup-terraform@v3
        with:
          terraform_wrapper: false
      - uses: state-db/statedb/actions/terraform@main
        with:
          mode: apply
          sandbox: true
          project: sandboxes
          hostname: statedb.example.com
          organization: acme
          token: ${{ secrets.STATEDB_SANDBOX_TOKEN }}
          working-directory: infra/network

  cleanup:
    if: github.event.action == 'closed'
    runs-on: ubuntu-latest
    concurrency:
      group: statedb-sandbox-${{ github.event.number }}
      cancel-in-progress: false
    steps:
      - uses: actions/checkout@v4
        with:
          ref: ${{ github.event.pull_request.head.sha }}
      - uses: hashicorp/setup-terraform@v3
        with:
          terraform_wrapper: false
      - uses: state-db/statedb/actions/terraform@main
        with:
          mode: destroy-sandbox
          project: sandboxes
          hostname: statedb.example.com
          organization: acme
          token: ${{ secrets.STATEDB_SANDBOX_TOKEN }}
          working-directory: infra/network
```

For OpenTofu, install it with `opentofu/setup-opentofu` and set `cli: tofu`.

## Apply, cleanup, and reopen behavior

- A sandbox's plan is recorded on the pull request and applied immediately; it
  is not verified against an earlier reviewed plan.
- The action refuses any explicit `workspace` value that does not match
  `workspace-template`, pull requests from forks, and `sandbox: true` applies on
  closed pull requests.
- `mode: destroy-sandbox` checks the pull request state first. If the pull
  request was reopened before cleanup ran, it exits without destroying anything.
- Cleanup deletes the workspace through safe delete, which refuses deletion
  while recorded state still tracks resources. If `destroy` fails partway
  through, the workspace and its remaining state stay intact for a retry.
