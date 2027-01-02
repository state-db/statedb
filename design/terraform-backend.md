# Terraform and OpenTofu backend

state-db stores Terraform and OpenTofu state through the subset of the HCP
Terraform API that the `cloud` block and the `remote` backend use. An unmodified
CLI points at state-db with:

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

The CLI authenticates with a state-db API token, exported as
`TF_TOKEN_statedb_example_com` or set in the CLI credentials file. The same
tokens authenticate the Pulumi CLI.

Discovery advertises no `login.v1`, so `terraform login` and `tofu login` take
the `tfe.v2` path (`internal/command/login.go`): they open
`https://<host>/app/settings/tokens`, which the console redirects to its tokens
page, read a pasted token, check it with `GET /tfe/api/v2/account/details`, and
store it in `credentials.tfrc.json`. The CLIs build that URL without the port.

The `http` backend is not implemented. The `cloud` block gives workspaces,
locking, and token login without per-workspace URLs, and both CLIs ship it.

## Execution model

state-db stores state and never runs plans. The organization entitlement set
reports `operations: false`, and every workspace reports `execution-mode: local`
and `terraform-version: latest`. Both CLIs therefore run `plan` and `apply` on
the client with any CLI version, and use state-db only to read, lock, and write
state.

### Plans from CI

Because plans run on the client, state-db sees a plan only when CI uploads one.
The `actions/terraform` GitHub Action runs the workflow; its routes are a
state-db addition, as HCP Terraform has no plan upload.

- `POST .../workspaces/{workspace}/plans` needs `stack:RecordPlan`, which a
  preview-only service token holds, so pull-request CI can plan with
  `-lock=false` and a token that cannot lock or write state. It takes the
  `terraform show -json`
  rendering of a saved plan. The action sends only `resource_changes` and
  `output_changes`; variables, prior state and configuration stay on the
  runner. `TofuPlan` converts the plan to the engine events a Pulumi preview
  stores: a `resourcePre` step per resource change (unchanged resources by name
  only; a resource whose only change is its address, from a `moved` block, is
  a `move` step naming its `previous_address`), a `resOutputs` event on the `tofu:workspace` root carrying output
  changes, and a summary. Sensitive values become the secret sentinel and
  `after_unknown` values the unknown sentinel before any event is built. The
  plan body is not stored.
- `TofuPlanRecorder` writes a succeeded `preview` update with `dry_run` set, so
  the console's preview route and `RunChangeDeriver` read it unchanged. Output
  kinds come from the plan's actions (`outputDiffs`), because masked values
  cannot show a sensitive change. `commit`, `pull-request` and `repository`
  fill the same `git.head`, `ci.pr.*` and `vcs:*` keys the Pulumi CLI sends,
  with `vcs:kind` set to `vcs-host` (`github.com` when omitted). A repository
  on a host that `CiRunLinks#host` does not accept, the run-link rule below, is
  dropped. The update is queued for a [PR report](pr-enrichment.md) when the
  organization has a GitHub connection. The response carries the rendered
  report and whether it was queued, so the action comments with the workflow's
  `GITHUB_TOKEN` when no GitHub App is connected. As with Pulumi tags, any
  caller allowed to upload can name the repository.
- `metadata.plan.digest` is an HMAC-SHA256 of the plan's canonical changes:
  for each changing resource and output, its actions, `before`, `after`,
  `after_unknown` and `replace_paths`, unmasked. Its key is derived from the
  service secrets keyset, so the digest is as hard to reverse as a stored
  Pulumi secret is to read, and a changed sensitive value changes it. The
  client request id is built from the digest, commit, pull request, repository
  and run, so a retried upload returns the first, a concurrent duplicate is
  retried into it, and the same plan on two pull requests is recorded for each.
- Before an apply, `verify=true` also needs `stack:Lock`, since it gates the
  apply. It records the fresh plan with `metadata.plan.verifies` (the reviewed
  plan) and `matches`, and returns 409 unless the reviewed plan was never
  applied and the digests are equal. A reviewed plan counts as applied when an
  apply is linked to it or to a plan verified against it; that 409 names the
  first such apply (`applied-version`, `applied-commit`, and its console and CI
  run links). What the check compares against, and whether it approves the
  run, depends on the apply:

  | Apply | Reviewed plan | Approval |
  | --- | --- | --- |
  | Promotion, `plan=id` | A review plan of this workspace that names no pull request, so promotion cannot skip a pull request's head and state checks | One CI run per reviewed plan; a check from another run, or from a job without a run, is refused with `plan already approved` |
  | Before merge, `pull-request=n&head=sha` | The newest plan for that commit, so a push after the review is refused | As for promotion |
  | On merge, `pull-request=n` | The newest plan reviewed on the pull request | Not limited to one run: a run before merge that stopped short of applying does not hold back the merge check. When the merge commit plans no further changes, the action's merge job notes the earlier apply on the pull request instead of failing |

  Only a passing check that makes changes is marked approved (`approved`) for
  its CI run (`run`, the run URL without its attempt); a plan with no changes is
  never applied or linked, so it is not approved. Checks lock the reviewed
  plan's row first, so two concurrent runs cannot both be approved for a
  promotion or a head, and a rerun of the approved run can retry a failed
  apply. The request id is the digest, commit, pull request, repository, the
  reviewed plan and the run, so a retry returns the first record and the same
  fresh plan verified against two reviews is two records; without a run there
  is no request id. Each plan stores the repository (`repository`,
  `host/owner/name` as the client named it) and CI run (`run`) the client sent,
  on any host, so plans from a GitHub Enterprise Server host without a
  connection are still matched to their pull request's repository and run,
  though their links are dropped. Applying the saved plan from the review
  instead would need the plan file, which holds secrets, to be kept between
  workflow runs. A verified plan is not reported to the pull request.
- `POST .../plans/{id}/apply` (`stack:Lock`) links an apply to plan `id`,
  writing `metadata.plan.applied`, `matches`, and the commit and pull request.
  `prior-state-version` names the state version the apply started from
  (`none` for none), which the action reads just before `apply`; a write after
  it would make the saved plan stale. `TofuStateWriter` stores the workspace
  lock each state version was written under (`metadata.lock`), and the CLI
  writes all of one apply's snapshots under one lock, so the apply is the writes
  after the prior version under the first one's lock; another job's later apply
  with the same token is never linked. Planning and applying use different
  tokens, so the link checks the plan and the apply instead of the token: the
  plan was uploaded for this workspace and for the same pull request as the
  call (or neither names one, as for a promoted plan), and a verified plan was
  approved; the apply was started by the caller's identity, finished after the
  plan, and is linked once; and neither plan `id` nor the plan it verifies was
  linked before. Approval admits a run to link; the link is what records the
  apply, and a reviewed plan is linked once. A 409 names the failed check. The console shows the link on the run page; the digest is
  never returned. When the call names `repository` (and `root`, the
  configuration's directory in it), `TofuWorkspaceRepository` sets the
  workspace's `vcs:kind`, `vcs:owner`, `vcs:repo` and `vcs:root` tags, which
  place it in the console's tree; `vcs-host` is accepted as for a plan, and a
  console edit keeps the workspace's host. A plan upload never sets them, so a pull
  request cannot move a workspace in the tree.
- Plan, verify, apply-link and drift-check calls take `run-url`, `workflow` and
  `job`. `CiRunLinks` keeps the URL only when it is an `https` GitHub Actions
  run (`/{owner}/{repo}/actions/runs/{id}[/attempts/{n}]`) on `github.com` or
  an enabled `vcs_connections` host of the organization, rebuilt from those
  parts; anything else is dropped without failing the upload. The action
  builds the URL from `GITHUB_SERVER_URL`, so GitHub Enterprise Server runs
  link once their host is a connection; `VcsAppRegistry` creates only the
  `github.com` connection. The Pulumi CLI always reports a `github.com` URL
  (`ci.build.url`), so a Pulumi run from GitHub Enterprise Server links to
  `github.com`. Reports are queued only for a connection a `ReportPublisher`
  supports, so the action comments itself for any other host. It is stored as
  `ci.build.url`, the key the Pulumi CLI fills from its CI detection, beside
  `ci.workflow` and `ci.job`. `WorkspaceRules#ciRun` revalidates it on read
  for both kinds, and the run response's `ciRun` and the reports' link come
  from it.
- Pull request sandboxes are ordinary workspaces. The action creates one
  through `POST /organizations/{org}/workspaces` before `init`, because the
  `cloud` backend does not create a workspace that only `TF_WORKSPACE` names
  (`validWorkspaceEnvVar`), and deletes it with `actions/safe-delete` after
  `destroy`. A `stack_lifecycle` token scoped to the sandbox name pattern is
  what keeps sandbox jobs off other workspaces; the server has no sandbox
  marker. The default name, `pr-{owner}_{repo}-{number}`, holds the repository
  (an owner has no `_`, so no two repositories on one host share a name), and
  `destroy-sandbox` reads the pull request and leaves an open one's sandbox.

### Drift checks from CI

Drift detection runs in the user's CI with the user's cloud credentials;
state-db receives only the masked result and never holds cloud credentials.
The action's `drift` mode runs `plan -refresh-only -lock=false
-detailed-exitcode`, replaces values marked sensitive with `[secret]` on the
runner, and uploads `resource_drift` and `output_changes` to
`POST .../workspaces/{workspace}/drift-checks` (`stack:RecordPlan`). A changed
sensitive attribute therefore still marks its resource drifted but is not
listed by path. `-target`, `-exclude`, and `-exclude-file` are refused in
`plan-args`, `TF_CLI_ARGS`, and `TF_CLI_ARGS_plan`, since a partial check would
read as the whole workspace's status.

- `TofuPlan.parseRefreshOnly` reads the same resource-change objects as a plan
  from `resource_drift`, and `driftEvents` builds events through the same
  masking. A deposed object keeps its deposed key in the event.
- `TofuPlanRecorder.recordDriftCheck` writes a succeeded dry-run `refresh`
  update with its events, the shape of a Pulumi `refresh --preview-only`, so
  both kinds share the console route, `RunChangeDeriver`, and drift status. It
  sets `drifted_resources` (drift entries whose action is not `no-op`) and
  `drifted_outputs` (output changes with an action other than `no-op`). Its
  metadata has no `plan` key, so a drift check cannot be linked to an apply.
- `run` names the CI run and becomes the client request id `drift:{run}`; a
  retried upload returns the first check, and a concurrent duplicate is
  retried into it. Without `run`, each upload is a new check.
- The rendered report lists resources only, so a check with output drift alone
  reads "No resource drift."; the response's counts carry the outputs.

Drift status is derived per stack by `DriftStatusFinder` from the latest
succeeded `refresh` with counts; see
[the Pulumi lifecycle](pulumi-state-lifecycle.md#drift-checks). The list
filter and the directory count drifted stacks from the count columns, without
reading events.

## Request flow

```text
CLI → /.well-known/terraform.json        service discovery (public)
    → /tfe/api/v2/ping                     TFP-API-Version: 2.6 (public)
    → /tfe/api/v2/*  Bearer token ─→ Cedar (stack actions) ─→ persistence/tofu
```

`TfeTokenAuthFilter` resolves the bearer token with the same lookup as the
Pulumi token filter. `/tfe/uploads/` is outside the filter; see State writes. The CLIs require `TFP-API-Version` 2.5 or newer;
`TfeApiVersionHeader` sets it on every `/tfe/api/v2/` response.

## Data model

A Terraform workspace is a `stacks` row whose `workspaces.kind` is `tofu`. It
lives in a Terraform project: `projects.kind` and `stacks.kind` repeat the
workspace kind, and composite foreign keys keep all three equal. A project name
is unique in the organization across both kinds; a Pulumi project with no stacks
gives its name up to a Terraform project. It reuses stack visibility, grants, Cedar policies, locks, update history, and the
console without a parallel model.

Behavior that depends on the kind lives in one place per layer. On the server,
`WorkspaceRules` answers deletion (resources and locks), the console's current
state and export, run changes and metadata, and report and client labels;
`PulumiWorkspaceRules` and `persistence/tofu/TofuWorkspaceRules` implement it,
and `WorkspaceRulesLookup` resolves one from `workspaces.kind`. In the console,
`components/stack/workspace-kind.tsx` holds console links and the labels, deletion eligibility, and
which Pulumi-only controls a workspace shows. Each CLI's entity loader still
selects its own kind, so the two APIs stay isolated.

| HCP Terraform | state-db |
| --- | --- |
| Organization | Organization |
| Project `prj-<id>` | `projects` row with kind `tofu` |
| Default project | The organization's `is_default` Terraform project |
| Workspace `ws-<stack id>` | Stack with a `tofu` workspace |
| Workspace lock | `stack_locks` row with no update |
| State version `sv-<id>` | `tofu_state_versions` row plus a completed `update` |

The CLI addresses a workspace by organization and name, so a workspace name is
unique among an organization's `tofu` stacks across projects
(`stacks_tofu_name_per_org`). Every name lookup filters by kind: the Pulumi API
resolves only Pulumi stacks and the TFE API only workspaces.

### Projects

Terraform projects are explicit. The organization's default project is named
`default`, or `default-terraform` if a Pulumi project has that name, and is
created the first time the organization's projects are listed
or a workspace is created; it can be renamed but not
deleted. A workspace created without a project goes into it. Other projects are
created through `POST /organizations/:org/projects` or the CLI's `project`
setting, may be empty, can be renamed, and can be deleted only when empty (409
otherwise). `TofuProjectWriter` and `TofuWorkspaceCreator` serialize project
and workspace writes under the per-organization advisory lock. Workspace
creation checks the token's stack scope under that lock, against the project as
it is then, so a concurrent rename cannot carry a new workspace out of scope.

A workspace moves through `PATCH /workspaces/:id` (or by organization and name)
with `relationships.project`. The move keeps the workspace id, state, history,
and grants. `POST /projects/:id/relationships/workspaces` is not implemented.

`tofu_state_versions` keeps the uploaded bytes unchanged. The MD5 the CLI sent
stays valid, and OpenTofu client-side encrypted state round-trips.

### Encrypted state

A state that does not parse as format 4, such as OpenTofu client-side encrypted
state, is stored and served unchanged. Beside every state the `cloud` and
`remote` backends upload plaintext renderings of it: the root outputs
(`json-state-outputs` in the create request) and, from `cloud` only, the
`show -json` rendering (`json-state`, PUT to the JSON upload URL or sent
inline). OpenTofu builds both from the decrypted state
([`internal/cloud/state.go` L217-L247, L288-L345](https://github.com/opentofu/opentofu/blob/v1.13.11/internal/cloud/state.go#L217-L247),
[`internal/backend/remote/backend_state.go`](https://github.com/opentofu/opentofu/blob/v1.13.11/internal/backend/remote/backend_state.go)).

For unreadable state, `TofuRedactedState` keeps those renderings in
`redacted_state` as a format-4 shaped document, after removing every value the
CLI marks sensitive: outputs flagged `sensitive` and attribute paths in
`sensitive_values`. The console lists resources and outputs from it. Readable
state keeps no copy.

- The JSON rendering may arrive before or after the state. The upload row
  collects parts that arrive first and drops them when the state is written; a
  later part is merged into the version. Both PUTs take the `stack_state` and
  `stacks` row locks, then the upload row.
- Only the first full rendering counts. A replayed or later JSON PUT does not
  change a version's resources or `resource_count`, and a rendering without
  `format_version` is dropped.
- An announcement that repeats the current serial and MD5, as when the CLI
  retries after a failed upload, reuses the current version's id. go-tfe reads
  that id back after its PUTs, and a rendering missing from the first attempt
  is added to the version.
- `resource_count` is set only from a full `json-state` rendering. With outputs
  alone, as from the `remote` backend, it stays null and safe-delete refuses
  the workspace. (OpenTofu's `remote` backend deletes by name without
  safe-delete; the CLI checks the decrypted state itself first.) In `cloud` mode the CLI also sends the rendering from state
  commands such as `state rm` when it can load provider schemas.
- Redacted outputs have no type, so the outputs API reports no `detailed-type`.
  The `cloud` backend's `output` then reads values from the state it downloads
  and decrypts
  ([Terraform `output.go` L92](https://github.com/hashicorp/terraform/blob/v1.17.3/internal/command/output.go#L92),
  [OpenTofu `state.go` L528-L580](https://github.com/opentofu/opentofu/blob/v1.13.11/internal/cloud/state.go#L528-L580)).
  `terraform_remote_state` and the `remote` backend always read
  the full state. Callers that hold the key get sensitive values.
- A rendering that does not parse is accepted and dropped. A sensitivity mask
  whose shape does not fit its value masks the whole value.
- Attributes the provider does not mark sensitive are stored as sent.

The current state version is the one with the highest `version`, which is the
version of its `update` row. Versions are assigned under the stack row lock, so
the order matches commit order even when a forced write lowers the serial.

Each state upload also inserts a succeeded `update` row whose runtime is the CLI
and version (`opentofu 1.9.0`). Console history, latest-run status, and actor
attribution read those rows unchanged. The CLI writes state when it finishes,
so the row starts when the lock was taken, or at the previous write under the
same lock, whichever is later.

## Locking

A Terraform lock lasts until the CLI unlocks it. It is a `stack_locks` row with
`update_id` null, `locked_by = user:<id>`, and an expiry far in the future. The
console's lock badge and administrator force-unlock act on it as on a Pulumi
lease.

- `lock` fails with 409 when any live lock or active Pulumi update exists.
- `unlock` succeeds only for the user who locked. Another user's lock returns
  409 with `is locked by User`, which go-tfe reports as such.
- `force-unlock` releases the caller's own lock with `stack:Lock`, and another
  user's lock only with `stack:Unlock`, which only platform administrators
  hold; without it the request returns 403.
  The check and the delete run under the `stack_state` row lock, so a lock
  taken in between is never released.
- The administrator Locks page lists Terraform locks with no update or expiry.
  Its force-unlock deletes the lock row and cancels nothing.

## State writes

`POST workspaces/{id}/state-versions` follows HCP Terraform's rules:

- The caller must hold the workspace lock.
- `serial` must not be negative and `md5` must be 32 lowercase hex characters.
- The state must match the request's MD5. When the state carries a top-level
  `serial` and `lineage`, they must match the request's; mismatches return 422.
- Unless `force` is set, the lineage must match the current state and the
  serial must not go backwards. An omitted lineage does not match a current
  lineage. Re-sending the current serial with the same MD5 returns the existing
  version.

The CLIs upload in two steps. The create request carries the metadata without
`state`; state-db checks the lock and serial, records a `tofu_state_uploads`
row, and answers 201 with status `pending` and two URLs under `/tfe/uploads/`.
The CLI then PUTs the raw state and its JSON rendering to those URLs without
its API token. Each URL carries the upload id and a random token; the row
stores only the token's hash, expires after an hour, and writes the version as
the user and token that announced it. The JSON rendering is kept only in
redacted form for unreadable state (see [Encrypted state](#encrypted-state)).
A repeated state PUT returns the version already written. A create
request that carries `state` inline is written at once.

Raw state is limited by `quarkus.http.limits.max-body-size` (10 MB by
default). Operators with larger states raise that limit.

Writes take the `stack_state` and `stacks` row locks through `StackRowLocks`,
in the same order as other state writers. Terraform workspaces have no journal, so `CompactionJobEnqueuer`
never queues them.

## State history and rollback

`GET state-versions` lists a workspace's versions newest first: announced
uploads whose state has not arrived (`pending`), then stored versions
(`finalized`). It requires `filter[organization][name]` and
`filter[workspace][name]` (422 without them), pages with `page[number]` and
`page[size]` (default 20, at most 100), and filters by `filter[status]`; any
other status lists nothing. A hidden workspace is a 404. One statement pages
both tables, so an upload that finalizes during the read is listed once. Each
item reads the state's size and its first kilobyte, which holds the format and
Terraform versions, rather than the whole state.

`PATCH workspaces/{id}/state-versions` with a `rollback-state-version`
relationship is HCP Terraform's rollback. `TofuStateWriter#restore` writes the
chosen version's state as a new version:

- The caller must hold the workspace lock (409 otherwise).
- The new serial is the current serial plus one; the lineage stays. The
  top-level `serial` in the state bytes is rewritten and every other byte is
  kept, then the MD5 and resource count are recomputed.
- A version of another lineage, the current version, state that cannot be
  parsed (client-side encrypted), and any version while the current state cannot
  be parsed are refused with 422; the last would replace encrypted state with
  plaintext. Those restore through a forced state upload, below.
- An unknown version, or one of another workspace, is a 404.

The new version's run records `restoredFrom` in its metadata, and the write
records `state.rollback` in the same transaction. go-tfe and the CLIs do not
call either endpoint; the `tfe` provider and scripts can.

Encrypted state, and readable state over encrypted state, is restored with a
forced upload of the chosen version's own bytes. `tofu state push` cannot do it:
it reads its input without the encryption config, refuses an older serial, and
with `-force` uploads at the current serial, which state-db rejects; the failed
push also leaves the workspace locked. With the workspace locked by the caller:

1. `GET state-versions/{id}` gives the chosen version's `serial`, `lineage` and
   `md5`; `GET state-versions/{id}/download` gives its raw bytes.
2. `POST workspaces/{id}/state-versions` with those three attributes,
   `force: true`, and `state` set to the base64 of the bytes. For encrypted
   state, also set `json-state-outputs` to the base64 of a JSON object mapping
   each output name from `GET state-versions/{id}/outputs` (every page) to
   `{"sensitive": ..., "value": ...}`, leaving `value` out for sensitive
   outputs. The API reads outputs from that rendering, not from ciphertext, and
   without it `tofu output` reports none; with it, `tofu output -json` matches
   what it printed when that version was current. The version has no resource
   rendering, so its resource count is unknown until the next write.
3. Unlock the workspace.

Restoring readable state stores the workspace unencrypted, and the restored
version stays readable in the history. With state encryption configured,
OpenTofu reads it only when the `state` block has a fallback to the
`unencrypted` method, and its next state write makes the current state
encrypted again. Restoring encrypted state over readable state needs no
fallback. A forced write that lowers the serial, changes the lineage, or
replaces the state at the current serial is audited as `state.force_write`.

The console's restore takes the lock and releases it in the same transaction.
It refuses with 409 when anyone holds the lock, the caller included, since the
caller's lock may be an apply whose next write the restore would overtake. It
names the workspace and the current version the restore was reviewed against,
and refuses with 409 when a newer version has been written since.

## Authorization

| Route | Action |
| --- | --- |
| Create workspace or project | `stack:Create` on the organization |
| Rename or delete a project | `stack:Create` on the organization; not a scoped token |
| Move a workspace to another project | `stack:Rename`, reaching the workspace in both projects |
| Set or clear a workspace's repository in the console | `stack:Rename` |
| Read workspace, current or listed state versions, output list | `stack:Read` |
| Download state, read a sensitive output | `stack:DecryptSecrets` |
| Upload a plan for review or a drift check | `stack:RecordPlan` |
| Lock, unlock, upload state or a merge plan, update settings | `stack:Lock` |
| Force-unlock another user's lock | `stack:Unlock` |
| Roll back to an earlier state version | `stack:Rollback` and `stack:Lock` |
| Delete workspace | `stack:Delete` |

Deletion has four routes. `actions/safe-delete` by id or by organization and
name refuses a locked workspace, and one whose current state has resources or
cannot be read, with 409. `DELETE` by id or by name removes it regardless.

The workspace `permissions` object is computed for the caller from the same
actions, so the CLI does not offer operations the caller cannot perform. A
guest's or scoped token's project list holds only projects with a workspace
visible to them. The CLI creates a project it does not find listed, so creating
a project that exists but is hidden returns the existing project. A scoped
token whose patterns can match no workspace in the project gets the same 403
whether or not the project exists. A project filter naming an unknown project
lists no workspaces.

Terraform state holds secret values in plaintext, so a raw download needs
`stack:DecryptSecrets`. `TofuWorkspaceEntityLoader` resolves workspace, state
version, and output ids to the stack and applies `StackReadAuthorizer`, so a
hidden workspace is a 404. Pulumi routes use `PulumiStackEntityLoader`, which
does not resolve `tofu` stacks.

Cedar names a workspace `org/-/name`, the same address the console uses, so a
grant survives a move between projects and never collides with a Pulumi stack
in any project.

## Console

Terraform pages live under `/console/{org}/-/`: a workspace at
`workspaces/{name}`, its applied runs at `runs/{version}`, and plans at
`plans/{id}`. The console API addresses a workspace as `/api/workspaces/{org}/-/{name}`.
`WorkspaceRules#consolePath` and `#runConsolePath` build every server-side link,
including PR reports and the plan API's console link. `-` is reserved as a
Pulumi project name.

The stack detail endpoint renders the current state in the console's resource
shape (`TofuStateDocument#consoleResources`): a `tofu:workspace` root that
carries the outputs, a `tofu:module` component per module, and one entry per
resource instance. Values listed in `sensitive_attributes`, and sensitive
outputs, are replaced with the secret sentinel before they leave the server.
Export returns the current state masked the same way (`TofuStateDocument#redacted`).
Compaction is not offered for Terraform workspaces.

The History tab lists state versions with their serial, run, actor, and
resource count. Downloads are masked like the export; a version with neither
readable state nor a redacted rendering has no download. A restore first shows
the resources it adds, removes, and changes against the current state, from
the same comparison as applied runs.

The home tree groups Terraform workspaces by root module: a leaf is a
repository and directory from the `vcs:*` tags, and holds workspaces from any
Terraform project. Workspaces with no repository are grouped by Terraform
project under "Not linked to a repository". `WorkspaceDirectoryFinder` builds
these leaves from one row per workspace, matching owner and repository without
case. A leaf lists its projects, and the tree filters by project. An expanded
leaf reads its workspaces 50 at a time from `GET /api/workspaces/terraform-leaf`
(`org`; `vcsKind`, `vcsOwner`, `vcsRepo`, `vcsRoot`, and an optional HCP
`project`, or `project` alone for a leaf with no repository; one-based `page`),
running, failed, and drifted workspaces first.
`WorkspaceDirectoryFinder#terraformLeaf` narrows by repository or project in SQL
and matches the leaf key as the directory groups it, so without a project
filter a leaf's total equals its directory count. Projects are
managed at `/console/{org}/-/projects`, where a workspace can be moved; the
console API is `/api/orgs/{org}/terraform-projects` and
`PUT /api/workspaces/{org}/-/{name}/project`. Callers with `stack:Rename` set
or clear a workspace's repository from its settings (`PUT .../repository`); the
stack detail response reports that permission as `canRename`.

The CLIs send no apply events, so an applied run's changes are the difference
between its state version and the one before it (`TofuRunChanges`). Values are
compared unmasked, so a changed sensitive value is reported, and returned
masked. Runs have no log, configuration, or options; the console names applied
runs `State vN` and uploaded plans `Plan`, and PR reports title them
`Terraform plan` or `OpenTofu plan`.

## The `tfe` provider

The `tfe` provider (v0.84.0, go-tfe v1.112.0) manages projects and workspaces
and reads outputs through the same routes. It discovers `tfe.v2.2` but passes
go-tfe only the host, and go-tfe always calls `/api/v2/`
(`internal/client/client.go`, `tfe.go` `NewClient`), so `TfeApiPathAlias`
rewrites `/api/v2/` to `/tfe/api/v2/` before routing. The console API's paths
under `/api/` never start with `v2/`. The provider makes these calls:

| Provider use | Calls |
| --- | --- |
| Configure | Discovery (`tfe.v2.2`), `GET ping` |
| `tfe_outputs` | `GET organizations/:org/workspaces/:name?include=outputs`, then `GET state-version-outputs/:id` per sensitive output |
| `tfe_workspace` | `POST organizations/:org/workspaces`, `GET workspaces/:id?include=effective_tag_bindings`, `PATCH workspaces/:id`, `POST workspaces/:id/actions/safe-delete` or `DELETE workspaces/:id` |
| `tfe_project` | `POST organizations/:org/projects`, `GET projects/:id?include=effective_tag_bindings`, `PATCH projects/:id`, `DELETE projects/:id` |
| `tfe_workspace_ids` | `GET organizations/:org/workspaces`, every page |
| `tfe_organization` data source | `GET organizations/:org` |

`include=outputs` relates `workspace-outputs` resources and returns them in
`included`. They share the id of the current state version's output, because
the provider reads a sensitive value with that id; their sensitive values are
null, as in `current-state-version-outputs` and `state-versions/:id/outputs`.
Other `include` values are ignored, so the provider reads no tag bindings.

`TfeWorkspaceSettings` holds the remote-run settings a workspace reports. They
are the provider's schema defaults, so a `tfe_workspace` that leaves them unset
plans no changes after it is read back. A create or update sending another
value returns 422, as does a `description`, `vcs-repo`, agent pool, SSH key,
source, legacy `tags` relationship, or a `name` other than the workspace's:
state-db does not store them, and accepting them would drift on the next plan.
`terraform-version` is the exception. The CLIs send it to pin a new workspace's
version, so it is accepted, and a workspace reports `latest`.
`global-remote-state` is reported true because state reads follow stack grants,
so the provider never lists remote state consumers. Projects refuse a
description, auto-destroy duration, tag bindings, and an execution mode other
than `local`, and agent pools. The organization reports `external-id`
(`org-<id>`), which the data source uses as its id, and relates its default
project only when it exists and the caller's project list would show it.

`tfe_outputs` reads every sensitive output by id while it evaluates, so a
caller without `stack:DecryptSecrets` cannot read a workspace with any
sensitive output, even through `nonsensitive_values`.

Routes of features state-db does not model (runs, plans and applies,
configuration versions, variables and variable sets, notification
configurations, run triggers, agent pools, OAuth clients and tokens, policy
sets and checks, run tasks, teams and team access, SSH keys, and registry
modules and providers) return 422 with the feature's name. A 404 would tell the provider
that a resource it manages was deleted. Creating, updating, or deleting an
organization through the API returns 422.

## Not implemented

- `login.v1` OAuth login; `terraform login` uses the tokens page instead.
- Workspace tags and tag bindings; the `tags` workspace mapping, `search[tags]`,
  and `filter[tagged]` return 422. `search[exclude-tags]` excludes nothing.
- Remote and agent execution, runs, policy checks, and variables.
- The `http` backend.

## Verification

`TofuCloudBackendContractTest` replays the request sequence of `init`, `plan`,
`apply`, `output`, `force-unlock`, and workspace listing as the `cloud` backend
in Terraform and OpenTofu makes it (`internal/cloud`, go-tfe v1.101.0 and
v1.112.0). `TofuStateDocumentTest` pins the console rendering and secret
masking, and `TofuConsoleRunsTest` the run changes, redacted export, and
`account/details`, plan uploads, verification, and their PR report.
The same test replays the `tfe` provider's calls, including refused settings and
routes. `TofuPlanTest` pins plan conversion and masking, and `TofuPlanPromotionTest`
promotion by plan id, head-commit matching, the apply-link checks and run-link
validation. `TerraformCliSmokeIT` in `pulumi-cli-smoke` runs the real Terraform and
OpenTofu CLIs against the application, including `login`, applying a saved
plan, and the action's script planning, verifying and applying on merge, by
plan id and before merge (including a push while the job plans and a merge
that plans further changes), refusing fork pull requests, running a sandbox
from creation to deletion, and the
`tfe` provider creating a project and a workspace, reading another workspace's
outputs with `tfe_outputs`, planning no changes, and destroying them.
`GitHubStub` stands in for the GitHub REST calls the script makes; they are
not exercised against GitHub itself. `bin/release-gate` runs an OpenTofu
`init`, `apply`, `output`, and `destroy` lifecycle with `terraform_data`, plus
the `/api/v2/ping` alias, against the native image over TLS.
