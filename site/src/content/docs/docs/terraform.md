---
title: Terraform and OpenTofu
description: Store Terraform and OpenTofu state in statedb with the cloud block.
---

statedb stores Terraform and OpenTofu state beside Pulumi stacks. Workspaces
belong to the same organizations, use the same tokens and access rules, and
appear in the same console.

Plans and applies run on your machine or in CI. statedb stores state, and the
plans that CI uploads.

## Connect a configuration

1. Run `terraform login statedb.example.com` or `tofu login statedb.example.com`.
   The CLI opens the console's tokens page; create a token there and paste it
   at the prompt. Skip to step 3.
2. In CI, or without `login`, export a token for the statedb host instead: a
   service account token for CI, or one from the console's tokens page. Replace
   dots in the host name with `_` and dashes with `__`:

   ```sh
   export TF_TOKEN_statedb_example_com=<token>
   ```

   A host with a port, such as `statedb.example.com:8443`, has no such
   variable. Put the token in a `credentials` block in `~/.terraformrc`, or
   `~/.tofurc` for OpenTofu:

   ```hcl
   credentials "statedb.example.com:8443" {
     token = "<token>"
   }
   ```

3. Add a `cloud` block with your statedb host and organization:

   ```hcl
   terraform {
     cloud {
       hostname     = "statedb.example.com"
       organization = "acme"

       workspaces {
         name    = "network-prod"
         project = "network" # optional; defaults to "default"
       }
     }
   }
   ```

4. Run `terraform init` or `tofu init`. statedb creates the workspace on first
   use. To move existing local state, run `init` in the directory that holds it
   and accept the migration prompt.

The `backend "remote"` block works too, with the same hostname, organization,
and workspace settings. With `workspaces { prefix = "app-" }` and no matching
workspace yet, `init` reports `No existing workspaces`; run
`terraform workspace new <name>`, then `init` again.

A workspace's Settings tab in the console shows the `cloud` block for that
workspace.

## Projects

Each workspace belongs to one project. A workspace created without a `project`
goes into the organization's default project, named `default`, or
`default-terraform` if a Pulumi project is named `default`. `init` creates the
project named in the `project` setting if it does not exist; a workspace name
stays unique across the organization's projects. Through the HCP Terraform
projects API, rename a project, or delete it once it holds no workspaces; the
default project can be renamed but not deleted. To move a workspace, send a
`PATCH` to the workspace with a new `project` relationship; its state, history,
and console address stay the same. Moving needs permission to rename stacks.

Terraform projects are separate from Pulumi projects. A project name is unique in
an organization, so a Pulumi project and a Terraform project need different
names. The console shows a workspace at
`/console/<org>/-/workspaces/<name>`, and the organization's projects at
`/console/<org>/-/projects`, where you can create, rename, and delete projects
and move workspaces between them.

The console's home page groups workspaces by the repository and directory that
hold their configuration. The GitHub Action records both on each apply. To set
or clear them by hand, open the workspace's Settings tab and edit
**Repository**. Workspaces with no repository are listed by project under
**Not linked to a repository**.

## Supported commands

| Command | Behavior |
| --- | --- |
| `init`, `plan`, `apply`, `destroy`, `refresh` | Run locally; statedb locks the workspace and stores each new state |
| `output`, `terraform_remote_state` | Read outputs; sensitive values need read access to secrets |
| `state list`, `show`, `pull`, `push`, `mv`, `rm` | Read and write state |
| `force-unlock <org>/<workspace>` | Release your own stuck lock; a site administrator releases another user's lock from the console's Locks page |
| `workspace list`, `select`, `new`, `delete` | With `workspaces { prefix = ... }` on the `remote` backend, or `TF_WORKSPACE` |

Each state write appears in the workspace's activity as a state version
(`State v3`), labeled with the CLI and version that wrote it. Its page lists the
resources and outputs that changed since the previous version.

## The `tfe` provider

The [`tfe` provider](https://registry.terraform.io/providers/hashicorp/tfe/latest)
manages projects and workspaces and reads outputs through the same API. Point it
at statedb with `hostname` and a statedb token; statedb serves the provider's
`/api/v2/` paths. Version 0.84.0 is tested.

```hcl
provider "tfe" {
  hostname     = "statedb.example.com"
  organization = "acme"
}

resource "tfe_project" "apps" {
  name = "apps"
}

resource "tfe_workspace" "api" {
  name       = "api"
  project_id = tfe_project.apps.id
}

data "tfe_outputs" "network" {
  workspace = "network"
}
```

| Resource or data source | Support |
| --- | --- |
| `tfe_outputs` | Reads the workspace's current outputs. If any output is sensitive, the provider reads its value, so the caller needs permission to read secrets even for `nonsensitive_values` |
| `tfe_workspace` | `name`, `project_id`, and `force_delete`. Other settings keep their defaults; a value other than the default, such as `description`, `vcs_repo`, `execution_mode`, `auto_apply`, `agent_pool_id`, `tag_names`, or `tags`, is refused with 422. A changed `name` is refused. `terraform_version` is accepted but reads back as `latest`, so leave it unset |
| `tfe_project` | `name`. `description`, `auto_destroy_activity_duration`, and `tags` are refused with 422 |
| `tfe_workspace_ids` | By `names`, including `*` wildcards. `tag_names` and `tag_filters.include` are refused with 422; `exclude_tags` and `tag_filters.exclude` exclude nothing |
| `tfe_organization` (data source) | `name`, `external_id`, and `default_project_id`, which is empty until the default project exists or when you cannot see it. The resource cannot create, change, or delete organizations |

Every workspace runs locally and allows global remote state, since access to
state follows statedb grants. Routes for runs, variables and variable sets,
configuration versions, VCS OAuth clients, agent pools, policy sets, teams, and
SSH keys return 422 with the reason.

The API also serves `GET /state-versions/{id}/outputs` and
`GET /workspaces/{id}/current-state-version-outputs`, which return sensitive
values as `null`, and `GET /state-version-outputs/{id}`, which returns the value
to callers who can read secrets.

## State history and rollback

The workspace's **History** tab lists every state version with its serial, the
run that wrote it, who wrote it, and its resource count. **Download** saves a
version with sensitive values masked; `terraform state pull` and the API return
raw state.

**Restore…** writes an earlier version as a new current version with the next
serial and the same lineage, after showing the resources it adds, removes, and
changes. Infrastructure changes only on the next `terraform apply`. The console
locks the workspace for the restore, so it refuses while any lock is held,
including your own, and while a newer version has been written since the
dialog opened. Versions of another lineage cannot be restored, and nothing can
be restored over or from client-side encrypted state. `tofu state push` cannot
restore it either, so restore it through the API as described below.

Scripts and the `tfe` provider can list versions with `GET /state-versions`
and roll back with HCP Terraform's `PATCH /workspaces/{id}/state-versions`
while holding the workspace lock. Restoring needs the organization owner role.

To restore encrypted state, or readable state over encrypted state, lock the
workspace and write the old version's own bytes again; `tofu state push` cannot
do it:

1. Read the version's `serial`, `lineage` and `md5` from
   `GET /state-versions/{id}`, and its raw bytes from
   `GET /state-versions/{id}/download`.
2. `POST /workspaces/{id}/state-versions` with `serial`, `lineage`, `md5`,
   `force: true`, and `state` set to the base64 of the bytes. For encrypted
   state, also set `json-state-outputs` to the base64 of a JSON object that maps
   each output name from `GET /state-versions/{id}/outputs` (every page) to
   `{"sensitive": ..., "value": ...}`, leaving out `value` for sensitive
   outputs. Without it, `tofu output` reports no outputs through the `cloud`
   block. The restored version has no resource listing until the next write.
3. Unlock the workspace.

Restoring readable state stores the workspace unencrypted, and the restored
version stays readable in the history. With state encryption configured,
OpenTofu reads it only when the `state` block has a fallback to the
`unencrypted` method, and its next state write makes the current state
encrypted again.

## CI/CD with GitHub Actions

The `state-db/statedb/actions/terraform` action runs these workflows:

- [Review and apply on merge](#review-and-apply-on-merge): plan on pull
  requests, apply on merge.
- [Promote a plan by id](#promote-a-plan-by-id): apply a recorded plan without
  a pull request.
- [Apply before merge](#apply-before-merge): apply a pull request's reviewed
  plan behind an environment gate.
- [Pull request sandboxes](#pull-request-sandboxes): a workspace per pull
  request.
- [Drift detection](#drift-detection) on a schedule.

### Review and apply on merge

1. On a pull request it plans the workspace, records the plan in statedb, and
   comments the plan on the pull request.
2. On a push to the default branch it finds the merged pull request, plans
   again, and applies only if the new plan makes the same changes as the last
   plan reviewed on that pull request, sensitive values included. Otherwise
   the job fails without applying.
3. After the apply it links the new state version to the pull request, commit,
   and plan, and the state version's page shows `Matches review`. It also
   records the repository and the working directory, which place the workspace
   on the console's home page.

Use two service tokens (see [Service accounts](/docs/authentication/#service-accounts)):

| Secret | Can | Stacks | Used by |
| --- | --- | --- | --- |
| `STATEDB_PLAN_TOKEN` | Preview and plan only | Only `network-prod` | Pull request jobs, which plan with `lock: false` |
| `STATEDB_APPLY_TOKEN` | Deploy | Only `network-prod` | The apply job, in a protected environment |

A preview-only token cannot lock, write state, verify a merge plan, or record
an apply, so a pull request job cannot change a workspace even if its workflow
is edited. Planning reads the workspace's state and secrets; to keep pull
request jobs away from production entirely, give their token
**All except** `prod, *-prod` and plan only the other workspaces.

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

For OpenTofu, install it with `opentofu/setup-opentofu` and set `cli: tofu`.
Without `lock: false`, the plan job takes the workspace lock and needs a deploy
token. Each job needs whatever cloud credentials the configuration uses. The
action refuses pull requests from forks in every mode, so a workflow on
`pull_request_target` or `issue_comment` never plans a fork's code with the
token.

Only the plan's change sections leave the runner. statedb masks sensitive
values as `[secret]` and values known only after apply as `[unknown]`, keeps
those masked changes and a keyed digest of the plan, and discards the plan.
When the organization's statedb GitHub App is connected, statedb posts the
comment itself and the action does not. Set `statedb.reports.public-base-url`
so the comment links to the plan's page.

### Promote a plan by id

A plan recorded without a pull request can be applied later by its id, for
example after a release tag or a manual approval. The plan job records the
plan and outputs `plan-id`; the apply job takes it as `plan-id`, plans again,
and applies only if the new plan makes the same changes. The plan must belong
to the same workspace, must not be a pull request's plan, and must not have
been applied already. No pull request is read. One CI run applies a plan:
rerunning that run retries a failed apply, and any other run is refused with
`plan already approved`, so record a new plan to try again.

| Job | Token | Stacks |
| --- | --- | --- |
| `plan` | Preview and plan only | Only `network-prod` |
| `apply` | Deploy, in a protected environment | Only `network-prod` |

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

Run the apply job on the same commit as the plan job, or the new plan is likely
to differ. A tag push can record the plan instead, and a later
`workflow_dispatch` applies it.

### Apply before merge

`mode: apply` on an open pull request applies the plan reviewed for the pull
request's current head commit before the pull request merges. The action reads the
pull request, plans again, and applies only if the new plan makes the same
changes as the newest plan recorded for that head commit. If commits were
pushed after the last plan, it refuses with `the head moved after the last
review`; it reads the pull request again before applying, and refuses if the
head is no longer the commit the job checked out. It refuses pull requests from
forks, a `pull-request` input that is not the event's pull request, and a pull request
that merged before the job read it, which the push of its merge commit
applies. After the apply it adds the result, with links to the state version
and the CI run, to the pull request comment it maintains.

The action does not check approvals. Gate the job with a protected environment
whose required reviewers approve each apply; required reviewers on private and
internal repositories need GitHub Enterprise. The plan job from the review
workflow above records the plans. On merge, the apply job finds the reviewed
plan already applied and applies nothing. If the merge commit plans no further
changes, it succeeds and adds "Already applied before merge as state vN by CI
run", with both links, to the pull request comment and to the job's step
summary. If it plans further changes, it fails, since nobody reviewed them.

| Job | Token | Stacks |
| --- | --- | --- |
| `apply` | Deploy, in a protected environment | Only `network-prod` |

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

Check out what the plan job planned: on `pull_request` events,
`actions/checkout` checks out the merge commit `refs/pull/<n>/merge`. A
`pull_request_review` or `issue_comment` trigger works the same way; the
action reads the pull request number from the event.

The apply is bound to the commit the job checked out. On a `pull_request`
event that is the event's `pull_request.head.sha`, so the job must check out
the event's code. On any other trigger, such as `workflow_dispatch` or
`issue_comment`, the action reads `git rev-parse HEAD` in the working
directory. A checkout of `refs/pull/<n>/merge` counts as the head it merges,
which needs `fetch-depth: 2` so that the merge commit's parents are present.
The action reads the pull request before planning and again before applying,
and refuses if its head is not the checked-out commit. Any other trigger
that checks out no git repository cannot apply before merge. Plans need no git
checkout.

### Pull request sandboxes

With `sandbox: true`, each pull request plans and applies into its own
workspace, `pr-<owner>_<repository>-<number>` by default, and
`mode: destroy-sandbox` destroys its resources and deletes it when the pull
request closes. In `workspace-template`, `{number}` is the pull request number
and `{owner}` and `{repo}` name the repository; a template without them gives
two repositories in one organization the same sandbox names, and so does one
repository name on two hosts. The action creates the
workspace before `init`, because the CLI does not create a workspace that only
`TF_WORKSPACE` names, and then sets `TF_WORKSPACE` (and `TF_CLOUD_PROJECT` with
`project`). The configuration's `cloud` block must name no `workspaces`; other
jobs on the same configuration set `TF_WORKSPACE` themselves.

```hcl
terraform {
  cloud {
    hostname     = "statedb.example.com"
    organization = "acme"
  }
}
```

A sandbox's plan is recorded on the pull request and applied as made; it is not
checked against a review. The action refuses a `workspace` that is not the name
`workspace-template` gives the pull request, pull requests from forks, and a
pull request that is no longer open. The token is the boundary that keeps sandbox jobs away from other
workspaces:

| Job | Token | Stacks |
| --- | --- | --- |
| `sandbox`, `cleanup` | Deploy, with **Allow this token to create and delete stacks** | Only `pr-*` |

`destroy-sandbox` reads the pull request first and leaves the sandbox while
the pull request is open, so a cleanup that runs after a reopen does nothing.
It deletes through safe delete, which refuses while the workspace's state still
tracks resources, so a failed destroy leaves the workspace for a later run.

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

The sandbox applies with the cloud credentials the job has; point them at a
non-production account.

### CI run links

Every plan, apply, and drift check the action records carries a link to its
workflow run attempt
(`$GITHUB_SERVER_URL/<owner>/<repo>/actions/runs/<id>/attempts/<n>`), with the
workflow and job names. The run's console page shows **Open CI run**, and the
plan comment links to it. Pulumi runs show the same link when the Pulumi CLI
reports one from GitHub Actions (`ci.build.url`). statedb keeps a link only when
it is an `https` GitHub Actions run URL on `github.com` or on the host of an
enabled VCS connection of the organization.

### GitHub Enterprise Server

The action takes the repository's host from `GITHUB_SERVER_URL` and calls the
GitHub API at `GITHUB_API_URL`, which GitHub Enterprise Server runners set, so
it posts its pull request comments on that server. It sends the host with each
plan and apply. statedb records the workspace's repository and the CI run link
only for `github.com` and the hosts of the organization's enabled VCS
connections. The GitHub App connection is for `github.com`, so plans and applies
from GitHub Enterprise Server are recorded without the repository or a CI run
link, and statedb posts no reports for them. statedb still matches each plan to
its repository and CI run, so applies before and on merge work as on
`github.com`.

The Pulumi CLI reports a GitHub Actions run as a `github.com` URL even on
GitHub Enterprise Server, so a Pulumi run from those runners links to
`github.com`.

### Destructive changes

When a plan deletes, replaces, or forgets resources, the pull request comment
and the plan's console page open with a callout above the change list. It
counts replaces, deletes, and forgets, and names up to ten resources by
address, type, and action, then how many more there are. A replacement lists up
to three attributes that force it, from the plan's `replace_paths`.

Resources whose type holds data are listed first, and the callout becomes a
caution: databases, caches, queues and streams, object, block, and file
storage, key and secret stores, DNS zones, and Kubernetes volumes and
namespaces, for AWS, Google Cloud, Azure, Kubernetes, Cloudflare, and
DigitalOcean. statedb decides this from the resource type name alone; the
types are listed in [`StatefulTypes`](https://github.com/state-db/statedb/blob/main/modules/persistence/src/main/java/app/statedb/persistence/report/StatefulTypes.java).

### Protecting the apply job

- Store `STATEDB_APPLY_TOKEN` as a secret of a GitHub environment, such as
  `production`, that only the default branch can deploy to, and add required
  reviewers to it. Only jobs in that environment can read the deploy token, and
  each apply waits for a reviewer to approve it. Required reviewers depend on
  the repository's GitHub plan: every plan offers them for public
  repositories, but private and internal repositories need GitHub Enterprise.
  Without them, the environment still limits which branches can read the
  token.
- Give pull request jobs `STATEDB_PLAN_TOKEN`, a preview-only token. It cannot
  lock or write state, so an edited workflow on a pull request cannot apply.
- Ask reviewers to read the destructive-changes callout on the pull request
  before approving the merge and the apply. A caution about a stateful
  resource calls for a backup, a snapshot, or a `prevent_destroy` lifecycle
  rule before the change goes ahead.

### API

The action calls these routes; other CI systems can call them directly with a
Bearer token. Each takes the output of `terraform show -json` for a saved plan.

| Route | Access | Purpose |
| --- | --- | --- |
| `POST /tfe/api/v2/organizations/{org}/workspaces/{workspace}/plans` | Preview and plan | Records a plan for review. Returns its id, console link, and Markdown report |
| `POST .../plans?verify=true&pull-request={n}` | Deploy | Records a plan made before an apply. Returns 409 unless it makes the same changes as the newest plan reviewed on pull request `n` and that plan was not applied |
| `POST .../plans?verify=true&pull-request={n}&head={sha}` | Deploy | The same, against the newest plan reviewed for head commit `sha`, for an apply before merge |
| `POST .../plans?verify=true&plan={id}` | Deploy | The same, against recorded plan `id` of this workspace, which must not be a pull request's plan |
| `POST .../plans/{id}/apply?prior-state-version={sv}&pull-request={n}` | Deploy | Links the caller's apply that started from state version `sv` (`none` for a workspace without state) to plan `id`. Call it after `apply` |
| `POST .../drift-checks` | Preview and plan | Records a [drift check](#drift-detection) from a refresh-only plan. Returns its id, console link, drift counts, and Markdown report |

A verification for a promotion (`plan={id}`) or before merge (`head={sha}`)
that passes and makes changes approves the plan for its CI run, named by
`run-url` without the attempt. A verification on merge (`pull-request={n}`)
is not limited to one run. A plan without changes is not approved. A refused
verification returns 409 with the title `plan already applied` when the
reviewed plan was applied, `plan already approved` when a verification from
another CI run, or from any job without a `run-url`, was approved for it, and
`plan not reviewed` otherwise.

The apply is the state versions written after `sv` under the workspace lock of
the first of them; the CLI writes all of one apply's state versions under one
lock. Approval admits a run to link the apply; the link records it. The link
returns 409 unless plan `id` was recorded for this workspace and for pull
request `n` (or neither names a pull request), and a verified plan was
approved; the apply was made by the caller's identity after
the plan and is not already linked; and neither plan `id` nor the reviewed plan
it was checked against was linked to an earlier apply.

`plans` takes these optional query parameters:

| Parameter | Value |
| --- | --- |
| `cli` | `terraform` (default) or `opentofu` |
| `commit` | The full SHA of the commit that was planned |
| `pull-request` | The pull request number |
| `repository` | The GitHub repository, as `owner/name` |
| `vcs-host` | The repository's host, `github.com` by default; the repository is dropped unless the host is `github.com` or an enabled VCS connection's |
| `message` | A title for the plan |
| `run-url` | The CI run, as a GitHub Actions run URL; dropped unless it is one statedb accepts |
| `workflow`, `job` | The CI run's workflow and job names |

Uploading the same plan for the same commit, pull request, repository, and CI
run again returns the first upload. The apply link takes `commit`, `repository`, `vcs-host`, `root`, `run-url`,
`workflow`, and `job`.

When the reviewed plan was already applied, the 409 also carries
`applied-version` and `applied-commit` attributes and `applied` and
`applied-ci-run` links for the apply that applied it.

`drift-checks` takes `cli`, `commit`, `message`, `run-url`, `workflow`, and
`job` as above, and `run`, a name for the CI run of up to 128 letters, digits,
`.`, `_`, `:`, or `-`. Uploading again with the same `run`, `repository`, and
`vcs-host` returns the first check; run names from another repository or host
are different runs.

## Drift detection

A drift check compares a workspace's state with the real infrastructure and
records what changed outside Terraform. It runs in your CI with your cloud
credentials. statedb never holds cloud credentials and never runs Terraform; it
receives only the masked result.

In `mode: drift` the action runs `plan -refresh-only -lock=false
-detailed-exitcode`, keeps the plan's `resource_drift` and `output_changes`
sections, replaces sensitive values with `[secret]`, and uploads the result. A
preview-only token is enough, and the check neither locks the workspace nor
writes state. A check covers the whole workspace, so drift mode refuses
`-target`, `-exclude`, and `-exclude-file` in `plan-args`, `TF_CLI_ARGS`, and
`TF_CLI_ARGS_plan`.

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
          token: ${{ secrets.STATEDB_PLAN_TOKEN }}
          working-directory: infra/network
      - if: steps.drift.outputs.drifted == 'true'
        run: |
          curl -fsS -X POST "$SLACK_WEBHOOK_URL" -H 'Content-Type: application/json' \
            -d "{\"text\": \"Drift in acme/network-prod: $CONSOLE_URL\"}"
        env:
          SLACK_WEBHOOK_URL: ${{ secrets.SLACK_WEBHOOK_URL }}
          CONSOLE_URL: ${{ steps.drift.outputs.console-url }}
```

Use a preview-only token, such as `STATEDB_PLAN_TOKEN`; its stacks must include
the workspace. The job needs read access to the cloud resources the
configuration manages.
The step succeeds whether or not it finds drift. Its `drifted` output is
`true` when it does, and `console-url` links to the check, so a following step
can alert Slack, open a ticket, or fail the job. The check's report is written
to the job summary.

Each workspace shows a drift status from its latest check:

| Status | Meaning |
| --- | --- |
| In sync | The latest check found no drift |
| Drifted (N resources) | The latest check found resources or outputs changed outside Terraform |
| Unknown | No check in the drift window, 7 days by default; see [Drift status](/docs/operations/#drift-status) |

The status appears on the workspace's header and on the home page, whose
**Drifted** filter keeps the projects with drifted workspaces and lists those
workspaces first. The workspace's **Resources**
tab lists the drifted resources and their changed attributes, the drifted
outputs, and a link to the check. A stale check's findings stay listed under
the Unknown status. Drift on a resource whose type holds data opens with a
caution, because the next apply may revert changes made to it.

## Access

Workspaces follow the same roles and grants as Pulumi stacks, and a service
token's stack scope applies to them by workspace name. Downloading state
requires permission to read secrets, because Terraform state holds secret values
in plaintext. The console masks sensitive attributes and outputs, and its
Download state button saves the state with sensitive values replaced by
`[secret]`.

## Encrypted state

OpenTofu [state encryption](https://opentofu.org/docs/language/state/encryption/)
works with both backends. state-db stores the encrypted state unchanged, and
`tofu` decrypts it when it reads state or outputs.

The CLI also sends state-db plaintext renderings of the outputs and, with the
`cloud` backend, of every resource. state-db keeps them with all sensitive
values removed, so the console shows the workspace's resources and outputs.
Values that the configuration or provider does not mark sensitive are stored as
sent.

With the `remote` backend the console shows outputs only.

## Limits

- On a host with a port, the page `terraform login` opens leaves out the port.
  Open the console's Tokens page yourself and paste the token.
- Workspace tags, including `workspaces { tags = [...] }`, are not supported.
- Remote execution, run triggers, variables, and policy checks are not
  available. Plans are recorded only when CI uploads them.
- The `http` backend is not implemented.
- A single state file can be up to the server's request body limit, 10 MB by
  default. Raise `QUARKUS_HTTP_LIMITS_MAX_BODY_SIZE` for larger states.
