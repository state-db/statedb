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

## Authorization

| Route | Action |
| --- | --- |
| Create workspace or project | `stack:Create` on the organization |
| Rename or delete a project | `stack:Create` on the organization; not a scoped token |
| Move a workspace to another project | `stack:Rename`, reaching the workspace in both projects |
| Set or clear a workspace's repository in the console | `stack:Rename` |
| Read workspace, current state version, output list | `stack:Read` |
| Download state, read a sensitive output | `stack:DecryptSecrets` |
| Lock, unlock, upload state, update settings | `stack:Lock` |
| Force-unlock another user's lock | `stack:Unlock` |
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
`WorkspaceRules#consolePath` and `#runConsolePath` build every server-side link.
`-` is reserved as a Pulumi project name.

The stack detail endpoint renders the current state in the console's resource
shape (`TofuStateDocument#consoleResources`): a `tofu:workspace` root that
carries the outputs, a `tofu:module` component per module, and one entry per
resource instance. Values listed in `sensitive_attributes`, and sensitive
outputs, are replaced with the secret sentinel before they leave the server.
Export returns the current state masked the same way (`TofuStateDocument#redacted`).
Compaction is not offered for Terraform workspaces.

The home tree groups Terraform workspaces by root module: a leaf is a
repository and directory from the `vcs:*` tags, and holds workspaces from any
Terraform project. Workspaces with no repository are grouped by Terraform
project under "Not linked to a repository". `WorkspaceDirectoryFinder` builds
these leaves from one row per workspace, matching owner and repository without
case. A leaf lists its projects, and the tree filters by project. An expanded
leaf reads its workspaces 50 at a time from `GET /api/workspaces/terraform-leaf`
(`org`; `vcsKind`, `vcsOwner`, `vcsRepo`, `vcsRoot`, and an optional HCP
`project`, or `project` alone for a leaf with no repository; one-based `page`),
running and failed workspaces first.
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
runs `State vN` and uploaded plans `Plan`.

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
`account/details`. `TerraformCliSmokeIT` in `pulumi-cli-smoke` runs the real
Terraform and OpenTofu CLIs against the application, including `login`.
