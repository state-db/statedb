---
title: CI API
description: HTTP endpoints for recording plans, verifying applies, linking applied state versions, and uploading drift checks from any CI system.
---

The [GitHub Action](/docs/terraform/ci/) calls statedb's workspace CI endpoints
over HTTPS with a `Bearer` service token. Other CI systems can call the same
endpoints directly.

## Prerequisites

- Terraform and OpenTofu require statedb 0.3.0 or later.
- Authenticate every request with `Authorization: Bearer <token>`.
- Plan and drift endpoints accept JSON extracted from `terraform show -json` or
  `tofu show -json` for a saved plan file (`format_version`,
  `terraform_version`, `resource_changes`, and `output_changes` for plans;
  `format_version`, `terraform_version`, `resource_drift`, and `output_changes`
  for refresh-only drift checks).

## Endpoint summary

Base path: `/tfe/api/v2/organizations/{org}/workspaces/{workspace}`

| Request | Required access | Purpose |
| --- | --- | --- |
| `POST .../plans` | Preview and plan | Record a plan for review. Returns its ID, console link, and Markdown report. |
| `POST .../plans?verify=true&pull-request={n}` | Deploy | Verify a fresh plan on merge against the newest plan reviewed on pull request `n`. |
| `POST .../plans?verify=true&pull-request={n}&head={sha}` | Deploy | Verify a fresh plan before merge against the newest plan reviewed for head commit `sha` on pull request `n`. |
| `POST .../plans?verify=true&plan={id}` | Deploy | Verify a fresh plan for promotion against recorded plan `id` of this workspace (which must not belong to a pull request). |
| `POST .../plans/{id}/apply?prior-state-version={sv}` | Deploy | Link the caller's completed CLI `apply` (which started from state version `sv`, or `none`) to plan `id`. |
| `POST .../drift-checks` | Preview and plan | Record a [drift check](/docs/terraform/drift/) from a refresh-only plan. Returns its ID, console link, drift counts, and Markdown report. |

## Record a plan for review

`POST /tfe/api/v2/organizations/{org}/workspaces/{workspace}/plans`

Records a plan uploaded during code review or release preparation, masks
sensitive values as `[secret]` and values known after apply as `[unknown]`,
computes a keyed digest over all changes, and queues a GitHub pull request
report when the organization's GitHub App is connected. Uploading the same plan
for the same commit, pull request, repository, and CI run again returns the
first upload.

Optional query parameters for `POST .../plans` (review and verification):

| Parameter | Value |
| --- | --- |
| `cli` | `terraform` (default) or `opentofu` |
| `commit` | Full commit SHA that was planned |
| `pull-request` | Pull request number |
| `repository` | Repository as `owner/name` |
| `vcs-host` | Repository host (`github.com` by default); dropped from console tags unless `github.com` or an enabled VCS connection host |
| `message` | Plan title |
| `run-url` | GitHub Actions run URL; retained as a console link only when on `github.com` or an enabled VCS connection host |
| `workflow`, `job` | CI workflow and job names |

## Verify a plan before apply

`POST /tfe/api/v2/organizations/{org}/workspaces/{workspace}/plans?verify=true&...`

Pass one verification target in the query string:

- `pull-request={n}` (apply on merge)
- `pull-request={n}&head={sha}` ([apply before merge](/docs/terraform/promotion/#apply-before-merge))
- `plan={id}` ([promote a plan by ID](/docs/terraform/promotion/#promote-a-plan-by-id))

Keep the saved binary plan and its extracted JSON in a private per-run temporary
directory outside the repository checkout, validate inputs up front, require
HTTP `201` and a non-empty plan ID from verification, skip applying on a no-op
plan, apply that exact saved plan file, and link the apply only after the CLI
succeeds (see
[`actions/terraform/statedb-terraform.sh`](https://github.com/state-db/statedb/blob/main/actions/terraform/statedb-terraform.sh)
for the complete implementation; replace `terraform` with `tofu` and add
`cli=opentofu` to `verify_query` for OpenTofu):

```bash
#!/usr/bin/env bash
set -euo pipefail

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

run_q=$(jq -rn --arg v "$RUN_URL" '$v | @uri')
host_q=$(jq -rn --arg v "$VCS_HOST" '$v | @uri')
common="commit=$COMMIT_SHA&repository=$REPO&vcs-host=$host_q&run-url=$run_q"
verify_query="pull-request=$PR_NUMBER&$common"
link_query="pull-request=$PR_NUMBER&$common"
base="$STATEDB_URL/tfe/api/v2/organizations/$ORG/workspaces/$WORKSPACE"

terraform plan -input=false -out="$work/tfplan"
terraform show -json "$work/tfplan" >"$work/show.json"
jq 'with_entries(select(.key | IN("format_version", "terraform_version", "resource_changes", "output_changes")))
    | .resource_changes //= [] | .output_changes //= {}' "$work/show.json" >"$work/plan.json"
rm -f "$work/show.json"

status=$(curl -sS -o "$work/verify.json" -w '%{http_code}' -X POST "$base/plans?verify=true&$verify_query" \
  -H "Authorization: Bearer $STATEDB_APPLY_TOKEN" \
  -H "Content-Type: application/json" \
  --data-binary "@$work/plan.json")
[[ $status == 201 ]] || { jq -r '.errors[0].detail // empty' "$work/verify.json" >&2; exit 1; }
plan_id=$(jq -er '.data.id | select(type == "string" and length > 0)' "$work/verify.json")

if ! jq -e '[(.resource_changes // [])[]
      | (.change.actions | . != ["no-op"] and . != [])
        or .change.importing != null or .previous_address != null]
    + [(.output_changes // {})[] | .actions != ["no-op"]] | any' "$work/plan.json" >/dev/null; then
  exit 0
fi

status=$(curl -sS -o "$work/ws.json" -w '%{http_code}' -H "Authorization: Bearer $STATEDB_APPLY_TOKEN" "$base")
[[ $status == 200 ]] || exit 1
prior=$(jq -er '.data.relationships["current-state-version"].data.id // "none"' "$work/ws.json")

terraform apply -input=false "$work/tfplan"

status=$(curl -sS -o "$work/apply.json" -w '%{http_code}' -X POST \
  "$base/plans/$plan_id/apply?prior-state-version=$prior&$link_query" \
  -H "Authorization: Bearer $STATEDB_APPLY_TOKEN")
[[ $status == 201 ]] || exit 1
```

For apply before merge, add `&head=$HEAD_SHA` to `verify_query`; for promoting a
plan by ID, replace `pull-request=$PR_NUMBER` with `plan=$REVIEWED_PLAN_ID` in
`verify_query` and omit `pull-request` from `link_query`. Do not run a bare
`terraform apply` or `tofu apply` without `"$work/tfplan"`: a bare apply
computes a new plan whose changes were not covered by verification.

`POST .../plans?verify=true` returns `201` with `data.id` set to the verified
plan's ID only when the reviewed plan has not yet been applied and the fresh
plan's keyed digest equals the reviewed plan's digest. When verifying a pull
request plan, include the same `repository` and `vcs-host` in `verify_query`
that were sent when recording the review plan; statedb matches pull request
reviews within that host and repository scope.

A verification for a promotion (`plan={id}`) or before merge (`head={sha}`)
that passes and makes changes approves the plan for its CI run, named by
`run-url` without the attempt. A verification on merge (`pull-request={n}`)
is not limited to one run. A matching plan without changes returns `201`
without approval and writes no state, so test for resource, move, import, or
output changes separately and skip both `apply` and `/apply` linking when there
are none. A refused verification returns `409` with the title
`plan already applied` when the reviewed plan was applied,
`plan already approved` when a verification from another CI run, or from any job
without a `run-url`, was approved for it, and `plan not reviewed` otherwise.

When the reviewed plan was already applied (`plan already applied`), the `409`
response includes `applied-version` and the `applied` console link, plus
`applied-commit` and `applied-ci-run` when the earlier apply recorded a commit
and an accepted CI run URL.

## Link a completed apply

`POST /tfe/api/v2/organizations/{org}/workspaces/{workspace}/plans/{id}/apply?prior-state-version={sv}&pull-request={n}`

Call this request **only after** a non-empty `terraform apply` or `tofu apply`
against the verified plan file succeeds. Pass the verified plan ID (`data.id`
returned by `POST .../plans?verify=true`) as `{id}`, the state version ID that
was current immediately before `apply` ran as `prior-state-version` (or `none`
when the workspace had no prior state), and `pull-request={n}` when linking a
pull request apply. If verification supplied `run-url` (and `vcs-host`), pass
the same `vcs-host` and CI run identity (`run-url` without the `/attempts/{n}`
suffix) on the link request so statedb recognizes it as the approved run.
Optional query parameters are `commit`, `repository`, `vcs-host`, `root`
(configuration directory in the repository, used with `repository` to group the
workspace on the console home page), `run-url`, `workflow`, and `job`. Returns
`201` with the recorded apply's version and console link.

The apply is the state versions written after `sv` under the workspace lock of
the first of them; the CLI writes all of one apply's state versions under one
lock. Approval admits a run to link the apply; the link records it. The link
returns 409 unless plan `id` was recorded for this workspace and for pull
request `n` (or neither names a pull request), and a verified plan was
approved; the apply was made by the caller's identity after
the plan and is not already linked; and neither plan `id` nor the reviewed plan
it was checked against was linked to an earlier apply.

## Record a drift check

`POST /tfe/api/v2/organizations/{org}/workspaces/{workspace}/drift-checks`

Records a refresh-only check without locking the workspace or creating a
linkable plan. Accepts `cli`, `commit`, `repository`, `vcs-host`, `message`,
`run-url`, `workflow`, and `job` as above, plus `run` (a CI run identifier up to
128 characters from `[A-Za-z0-9._:-]`). Re-uploading with the same `run`,
`repository`, and `vcs-host` returns the original drift check; run identifiers
from different repositories or hosts remain distinct.
