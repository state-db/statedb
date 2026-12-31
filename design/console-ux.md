# Console

The console lets users inspect Pulumi state and runs, manage credentials, and
administer their organizations. Infrastructure changes still go through the
Pulumi CLI; the console's only writes are operational ones such as tokens,
memberships, unlocks, compaction, and deleting an empty stack.

The React application lives in [modules/web](../modules/web/). TanStack Router
owns navigation, TanStack Query owns server queries, and shared components live
under `src/components`. The application calls the session-authenticated console
API under `/api`.
Components come from `@ui-sdk/react`; [modules/web/AGENTS.md](../modules/web/AGENTS.md)
lists which one to use for each purpose.

## URL space

The [router](../modules/web/src/router.tsx) defines the exact path set. The root
namespace is a compatibility layer for links that the Pulumi CLI prints, and
every console screen lives under `/console`. The CLI builds console links by
replacing the backend URL's path, so they always arrive at the host root in the
shape `/{org}/...`. Keeping product screens under one prefix means a new console
route can never collide with an organization name.

| Root path | Printed by the CLI for | Redirect target |
| --- | --- | --- |
| `/{org}/{project}/{stack}` | `pulumi console`, stack listings | `/console/{org}/{project}/{stack}` |
| `/{org}/{project}/{stack}/updates/{version}` | `up`, `refresh`, `destroy` | same path under `/console` |
| `/{org}/{project}/{stack}/previews/{updateId}` | `preview` | same path under `/console` |
| `/account/tokens`, `/user/settings/tokens` | access-token hints from different CLI versions | `/console/account/tokens` |

`/` redirects to `/console`. A version that is not an integer, a preview ID that
is not a UUID, and any other root path render the not-found page. Redirects do
not check that the target exists; the target screen returns its own not-found
state. `/cli-login` and `/welcome/cli` are server routes in `CliLoginResource`
for browser-based `pulumi login`, not SPA routes.

Because those root shapes start with an organization name, organization creation
rejects a fixed set of reserved names: `api`, `pulumi`, `tofu`, `console`,
`assets`, `cli-login`, `welcome`, `account`, `user`, and `favicon.ico`
(`AdminOrganizationsResource`). The set covers protocol and infrastructure
prefixes only and does not grow with the console's own routes.

For a self-hosted backend, the CLI prints these links only when
`PULUMI_CONSOLE_DOMAIN` names the console host. Pulumi's `CloudConsoleURL`
otherwise derives a console host only from an `api.` hostname or
`localhost:8080`, and omits the link for anything else. The empty stack list,
the tokens page and the header's CLI setup drawer ask users to export
`PULUMI_BACKEND_URL` and `PULUMI_CONSOLE_DOMAIN` from their shell profile, so a
bare `pulumi login` and every later command reach statedb.

CLI setup commands use `STATEDB_REPORTS_PUBLIC_BASE_URL` when it is set
(`GET /api/cli-connection`), and otherwise the address the browser reached the
console on. The Pulumi login URL keeps the configured path prefix; Terraform,
OpenTofu and `PULUMI_CONSOLE_DOMAIN` use its host.

## Console routes

| Route | Screen |
| --- | --- |
| `/console` | Stack inventory, narrowed by the organization switcher |
| `/console/login` | Sign-in, outside the authenticated shell |
| `/console/{org}`, `/console/{org}/{project}` | Organization and project stack lists |
| `/console/{org}/{project}/{stack}` | Stack detail; `?tab=outputs`, `activity`, `history`, or `settings` selects a tab |
| `.../updates/{version}`, `.../previews/{updateId}` | Run detail |
| `/console/{org}/-/workspaces/{name}` | Terraform workspace detail, with the same tabs |
| `.../runs/{version}`, `.../plans/{planId}` | Terraform run and plan detail |
| `/console/{org}/-/projects`, `/console/{org}/-/projects/{name}` | Terraform projects, and a project's workspaces |
| `/console/account/tokens` | The user's CLI tokens |
| `/console/integrations` | GitHub App and organization connections |
| `/console/admin/tokens` | Service accounts |
| `/console/admin/orgs/{org}` | Organization members and guest grants |
| `/console/admin/audit` | Audit log for owners and site administrators, with management and state and secret access tabs; `?org=` and `?targetId=` narrow both |
| `/console/admin/providers`, `orgs`, `users`, `operations` | Site administration |

Applied runs are addressed by their integer version. Previews use the update ID,
because a dry run does not consume a version.

Terraform pages sit under the `-` project segment, which cannot collide with a
Pulumi project because `-` is reserved as a Pulumi project name. A Terraform
workspace name is unique within its organization, so its address omits the HCP
project and stays the same when it moves between projects.
`components/stack/workspace-kind.tsx` builds every stack, run, and project link
from the kind, and `WorkspaceRules` does the same for server-built links.

The home tree runs repository, folder, then leaf. A Pulumi project appears
once under the newest repository information among visible stacks. Each stack
uses `vcs:owner` and `vcs:repo` from its latest applied state version.
If either is missing or blank, the directory looks for the pair on the stack.
The Git host (`vcs:kind`) and folder (`vcs:root`) come from the same source.
The directory compares update start times for state tags and stack modification
times for stack tags. Previews count toward activity but cannot move a project.

A Terraform leaf is a root module (repository and directory) and may hold
workspaces from several Terraform projects, shown as chips. The sidebar links
to **Terraform projects** when the selected organization has any, so an
organization that only uses Pulumi never sees it. Pulumi projects and Terraform
workspaces without a repository appear under "Not linked to a repository".
With no stacks, the home page asks whether the user runs Pulumi or
Terraform/OpenTofu and shows that tool's setup.

Only providers, organizations, users, and operations sit under the site-admin
route wrapper. The members, service-account, and integrations routes also admit
organization owners, so they live outside it despite their paths; other users
are redirected to `/console` or `/console/{org}`. The organization switcher
lists every organization for a site administrator, because that authority comes
from the `STATEDB_ADMIN_SUBJECTS` allow-list rather than from memberships.

These client-side guards only shape navigation. `WorkspacesResource` supplies
inventory, stack detail, and export, `ConsoleRunsResource` supplies runs and
their events, and each console resource enforces authorization on the server.

## Stack and run data

Stack detail has Resources, Outputs, Runs, State history and Settings tabs.
Runs uses the `activity` URL value and State history uses `history`. The resource
view shows inputs, outputs and dependencies. Back restores the explorer's
filters, search and expanded projects from the in-memory query cache.

The console never decrypts state. It renders Pulumi secret values as a masked
badge and points users to `pulumi stack output --show-secrets` for deliberate
plaintext. [pulumi-secrets.ts](../modules/web/src/lib/pulumi-secrets.ts) mirrors
the server's `SecretSentinel` and also masks the encrypted config shapes
(`secure` and `ciphertext`).

Run detail combines status, attribution, configuration, diagnostics, resource
changes, and stack outputs in log, changes, and configuration tabs. The header
shows the branch and links to the GitHub repository, pull request and commit
when available. Runs lists the pull request and commit beside each run.
Recent updates link to the same pull request. Links use the
run's repository tags or GitHub Actions URL so moving a workspace preserves
the history of earlier runs. Each run includes its actor independently of
the activity page. Git authorship and execution metadata have separate labels
when the actor is unavailable.

An in-progress run polls every three seconds and stops at a terminal status. The
event log pages by sequence number through the `after` cursor, 500 events per
page. `UpdateEventReader` serves both live event rows and the compressed archive
of a finished run, so the console does not depend on which one holds a run's
events.

## Change interpretation

`RunChangeDeriver` converts engine events into the shared change model for
console views and Markdown reports, so renderers never reinterpret raw step
metadata. It reads `resourcePre`, `resOutputs`, and `resOpFailed` events in
sequence order and keeps one row per URN.

Property changes come from the most precise source available. A `detailedDiff`
wins over the coarse `diffs` list, and without either the deriver compares old
and new inputs. For a detailed diff, `inputDiff` selects old inputs or old
outputs as the baseline; new values always come from inputs, so provider-only
outputs do not appear as removed inputs. Paths under a resource's `hideDiffs`
are dropped, and paths with a `__`-prefixed segment are marked internal.
Replacement substeps collapse into one replacement.

Refresh needs care because Pulumi reports it in two ways. In a standalone
`pulumi refresh`, a final `update` or `delete` result supersedes the initial
`refresh` step, and so does a final `same` unless the refresh carried a property
diff. In `preview --refresh` and `up --refresh`, the refresh is
a preliminary phase, and a later `same` from the program diff does not relabel
it. A refresh step with a property diff counts as a change; one without a diff
is refresh activity. The changes tab lists real changes first and puts unchanged
resources and refresh activity behind one checkbox, so they cannot bury a
meaningful change. A completed refresh that found nothing reports "No drift
detected".

A drift check (a dry-run refresh, from either CLI) shows its status as a badge
on the stack header and in the home page tree and table, where a **Drifted**
filter shows only matching stacks and workspaces. The header badge toggles
the drift section in Resources. Drift and expired checks open automatically.
A finding links to its inspector when the resource exists in the current state. The drift callout follows the destructive-changes callout: drift on a
stateful type raises it to a caution, because the next deployment may revert it.
Kind-specific copy, such as how to run a check or keep drifted changes, lives in
[workspace-kind.tsx](../modules/web/src/components/stack/workspace-kind.tsx).

Stack output changes compare the old and new outputs of the
`pulumi:pulumi:Stack` resource. When the stack had no prior outputs, every
output is reported as unchanged.

The deriver redacts secrets before any renderer sees a value. `SecretSentinel`
detects secrets structurally: it recognizes Pulumi's secret wrapper, output-value
wrappers marked `secret: true` (whose inner value is plaintext), and treats an
unrecognized signature as secret. A property name never decides whether a value
is secret. The [report package](../modules/persistence/src/main/java/app/statedb/persistence/report/)
and its tests own these rules.

## Management surfaces

| Surface | Authority and behavior |
| --- | --- |
| Account tokens | Users mint, list, and revoke their own CLI tokens |
| Organization members | Owners and site administrators manage human members and inspect guest grants |
| Service accounts | Owners and site administrators mint and revoke organization-scoped CI credentials |
| Integrations | Site administrators create the deployment's GitHub App; owners connect installations |
| Providers, users, organizations | Site administrators |
| Operations | Site administrators inspect live locks and compaction jobs and force-unlock stacks |

Membership is checked on every request and tokens belong to the account, so
removing a member revokes that user's access to the organization's stacks on
their next request while their token keeps working for other organizations. The
server refuses to remove or demote an organization's last owner
(`OrgMembershipWriter`). An organization can be deleted only when it has no
stacks, because deleting it cascades to everything it owns. Service-account
profiles and lifecycle are described in [Authentication and authorization](auth.md).

Force-unlock sends the lock ID the operator saw. If that lease has already been
released or replaced, the API returns 409 instead of cancelling a newer update.
On success it removes the lock and cancels the update that held it.

The stack settings tab shows metadata, lock state, and compaction state. For site
administrators it also offers force-unlock, compaction, and stack deletion.
Deletion goes through `StackDeleter`, which removes the stack's backend state
and history but not its infrastructure, rejects stacks that still have resources
or an active update, and remains subject to Cedar `stack:Delete`.

The organization members page lists guest grants read-only. The console has no
controls to create or revoke grants or to change stack visibility;
[Stack visibility and grants](stack-sharing.md) describes that model.

## Errors and verification

The API returns authorization and validation errors to the caller. On a 401 the
client returns the browser to login. A stack the user cannot read returns 404,
the same response as a stack that does not exist and consistent with its absence
from the filtered inventory.

Route and component tests live beside the web source, and application tests
exercise the API and authorization rules. `./dev check` runs the web and backend
verification in the isolated build environment.
