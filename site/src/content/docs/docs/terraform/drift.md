---
title: Drift detection
description: Run scheduled refresh-only Terraform or OpenTofu drift checks in CI and upload masked findings to statedb.
---

A drift check compares a workspace's stored state against real cloud resources
and records changes made outside Terraform or OpenTofu. Drift checks run in your
CI with your cloud credentials; statedb never runs the CLI and never receives
cloud credentials.

## Prerequisites

- Terraform and OpenTofu require statedb 0.3.0 or later.
- Check a matching `cloud` block naming `network-prod` into `infra/network` and
  ensure `network-prod` already exists in statedb; see
  [GitHub Actions prerequisites](/docs/terraform/ci/#prerequisites).
- Mint a **Preview and plan only** service token scoped to the workspace (such
  as `STATEDB_DRIFT_TOKEN` with **Only** `network-prod`), and store it as an
  environment secret in a GitHub environment restricted to your default branch
  (such as `production-drift`) so pull request workflows cannot read a
  repository-level production secret.
- Give the CI job read access to the cloud resources that the workspace manages.

## How `mode: drift` works

In `mode: drift`, `state-db/statedb/actions/terraform` runs:

```sh
terraform plan -refresh-only -lock=false -detailed-exitcode
```

(or `tofu plan -refresh-only -lock=false -detailed-exitcode` when `cli: tofu` is
set).

The script extracts `resource_drift` and `output_changes` from the saved plan,
replaces values marked sensitive with `[secret]` on the runner, and uploads the
masked result to statedb. The check neither locks the workspace nor writes a new
state version.

Because a drift check sets the status for the entire workspace, `mode: drift`
refuses `-target`, `-exclude`, and `-exclude-file` in `plan-args`,
`TF_CLI_ARGS`, and `TF_CLI_ARGS_plan`.

## Scheduled workflow and alerting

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
      - uses: hashicorp/setup-terraform@v3
        with:
          terraform_wrapper: false
      - id: drift
        uses: state-db/statedb/actions/terraform@main
        with:
          mode: drift
          hostname: statedb.example.com
          organization: acme
          workspace: network-prod
          token: ${{ secrets.STATEDB_DRIFT_TOKEN }}
          working-directory: infra/network
      - if: steps.drift.outputs.drifted == 'true'
        run: |
          curl -fsS -X POST "$SLACK_WEBHOOK_URL" -H 'Content-Type: application/json' \
            -d "{\"text\": \"Drift in acme/network-prod: $CONSOLE_URL\"}"
        env:
          SLACK_WEBHOOK_URL: ${{ secrets.SLACK_WEBHOOK_URL }}
          CONSOLE_URL: ${{ steps.drift.outputs.console-url }}
```

The action step exits `0` whether or not drift is found, writes its Markdown
report to `$GITHUB_STEP_SUMMARY`, sets `drifted` to `true` when resource or
output drift is detected, and sets `console-url` to the check's console page so
a subsequent step can notify Slack, open an issue, or fail the workflow.

## Reading drift in the console

The check updates the workspace's drift badge (`In sync`, `Drifted`, or
`Unknown`) on the workspace header and home inventory, and lists drifted
resources, changed non-sensitive attribute paths, and drifted outputs on the
workspace's **Resources** tab. Drift on a stateful resource type opens with a
caution because the next `apply` may overwrite out-of-band changes.

See [Use the console](/docs/management/#drift-status) for the shared status
definitions and [Operate statedb](/docs/operations/#drift-status) for the
`STATEDB_DRIFT_WINDOW` setting.
