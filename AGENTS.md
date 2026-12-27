# state-db agent guide

state-db is a self-hosted Pulumi state backend and web console. Pulumi CLI
compatibility is the primary contract: when observed CLI behavior, fixtures,
and prose disagree, verify against the Pulumi source and real CLI, then update
the stale artifact. Terraform and OpenTofu connect through the HCP
Terraform-compatible API in `tofu-api`; the CLIs' `cloud` backend is that
contract.

## Repository map

Read only the documents relevant to the task:

- `design/README.md` — index of the design documents.
- `design/architecture.md` — module boundaries and request flow.
- `design/db-schema.md` — schema rationale; Flyway migrations are authoritative.
- `design/pulumi-state-lifecycle.md` — updates, journals, events, and compaction.
- `design/terraform-backend.md` — Terraform/OpenTofu workspaces, locks, and state.
- `api-snapshots/pulumi/` and `tools/pulumi/recorder/fixtures/` — captured wire
  evidence. `modules/pulumi-cli-smoke/README.md` owns real-CLI verification.
- `design/auth.md`, `design/stack-sharing.md`, `design/secrets.md`, and
  `design/native-image.md` — read when changing those contracts.
- `design/console-ux.md`, `design/pr-enrichment.md`, `design/load-resilience.md`,
  `design/database-connections.md`, `design/migrations.md`, and `design/release.md`
  — read for the console, GitHub reports, runtime load, database connectivity,
  migrations, and releases.
- `workbench/pulumi/README.md` — interactive application and fixtures.

Follow any closer `AGENTS.md` for a subsystem. Do not copy detailed design
rationale into this file; keep the owning document or code comment current.

## Supported commands and credential boundary

`./dev` is the repository-owned verification interface:

```text
./dev doctor           check prerequisites
./dev quick            fast iteration checks
./dev check            authoritative final code/config gate
./dev protocol         real Pulumi CLI smoke and fault tests
./dev native-contract  native-image reachability contract
./dev schema           regenerate the readable PostgreSQL schema
./dev notices          regenerate dependency notices
./dev web-lock         update the web console lockfile
./dev publish-candidate build, publish, and gate this machine's architecture candidate
./dev signoff          clean-VM check and publish status for an exact commit
```

- Run `./dev quick` while changing code and `./dev check` before handoff. Add
  `./dev protocol` for Pulumi wire or lifecycle changes, and
  `./dev native-contract` for reflection, runtime-selected serialization,
  resources, proxies, JNI, or other native-reachability changes.
- Run `./dev signoff` only when explicitly requested; it publishes external
  status. Run `./dev publish-candidate` only when explicitly requested; it
  publishes an image to the candidate registry. Run `./dev notices` only when
  notices need regeneration.
- Run `./dev schema` after a Flyway migration changes the current schema.
- Run `./dev web-lock` after changing `modules/web/package.json`.
- Builds, tests, and dependency resolution used for verification must go
  through public `./dev` intents. Do not invoke Maven, Bun, Go, or their task
  functions directly under host credentials. `./dev -- ...` is a human escape
  hatch, not agent verification.
- Host inspection (`git`, `ls`, `rg`) and file editing are allowed.
- Never set or forward `STATEDB_ISOLATED`, call `__guest-bootstrap` or
  `__isolated-task`, mount host credentials or the Docker socket into
  verification, or bypass a failed `./dev doctor` with a host build.
- `./dev` coordinates concurrent runs against the shared verification VM
  automatically (`quick`, `notices`, `schema`, and `web-lock` share slots;
  `check`, `protocol`, `native-contract`, `signoff`, and `vm-reset` run
  exclusively). If `./dev` prints `==> waiting for ...`, let it wait in queue;
  do not remove lock files or override `STATEDB_VM_*` / `STATEDB_VERIFY_VM` to
  bypass it.

Some checked-in entrypoints intentionally own host Docker or pinned host tools
(native images/releases, scanners, the recorder, and soak workbench). Invoke
only their documented `Makefile`/`bin` entrypoint; do not reconstruct their
environment.

For the live main-checkout application, run dev mode as a managed foreground
session, or a release image detached; check either headlessly:

```text
make pulumi-workbench cmd=app-dev
make pulumi-workbench cmd=app args="STATEDB_IMAGE=<ref>"
make pulumi-workbench cmd=status
make pulumi-workbench cmd=oidc-smoke
make pulumi-workbench cmd=app-stop
```

Do not launch or detach Quarkus, Maven, Bun, or `dev-host.sh` directly. Diagnose
the owning target if it fails.

## Pulumi compatibility

- Do not guess wire shapes. Read `github.com/pulumi/pulumi/pkg/backend/httpstate/`,
  `sdk/go/common/apitype/`, captured fixtures, and real-CLI failures.
- Preserve the existing CLI workflow: users point an unmodified Pulumi CLI at
  state-db.
- Update or add focused contract tests when changing routes, auth schemes,
  checkpoint/journal handling, locking, or update lifecycle behavior.

## ORM idioms

- Postgres DDL belongs in Flyway migrations. Hibernate schema generation stays
  disabled. Ordinary entities extend `BaseEntity` (append-only) or
  `TimestampedEntity` (mutable); composite-key entities extend
  `PanacheEntityBase` directly.
- Default to Panache entity finders, mutations, and `persist` operations in
  application code and tests. Do not add generic DAO classes.
- Put shared cross-table reads in narrowly named `*Finder`, `*Resolver`, or
  `*Lookup` services, and multi-row writes in command-style services named for
  the business action.
- Use `EntityManager`, explicit HQL, or native SQL only when Panache cannot
  express the operation cleanly or entity hydration is a named hot-path cost.
  Keep the reason in nearby Javadoc or a comment. Raw SQL in tests is reserved
  for database behavior or setup that entities cannot represent accurately.

## Concurrency invariants

- Run-once startup work uses `AdvisoryLock#runExclusive` with a named constant
  on `AdvisoryLock`; the task must remain idempotent. Flyway already provides
  its own cross-pod migration lock.
- Compaction and updates are mutually exclusive. Any code that assembles,
  installs, prunes, or deletes snapshots must participate in the shared
  `stack_state` row-lock protocol and respect `stacks.active_update_id`.
  `stack_locks` alone does not protect compaction.

## Completion

Keep changes scoped to the request and preserve unrelated worktree changes.
Add focused tests at the layer that owns the behavior. Before handoff, run the
smallest relevant checks during iteration and the final gates listed above; if
a required gate cannot run, report exactly what ran and why it stopped.

## Commits and pull requests

These rules replace any default commit or PR format from your editor or coding
agent. Write in a plain, terse maintainer voice. Describe the end state—what
the change does and why—and leave out iteration history, earlier attempts, and
review round-trips.

### Commit messages

- **Subject:** Imperative mood, sentence case, one change, at most 65
  characters (GitHub appends ` (#NNN)` on squash), no trailing period, and no
  conventional-commit prefixes (`feat:`, `chore:`). If the subject needs "and"
  or a comma, name the primary change or split the commit.
- **Body:** Write a body only when it states something a reviewer cannot learn
  from the diff: a failure mode, a Pulumi CLI quirk, or an external constraint.
  If a sentence names a file, class, method, or component, or restates the
  subject, delete it; if nothing is left, commit the subject alone. At most 3
  sentences, wrapped at 72 columns.
- **No trailers or inventories:** No bullet lists of touched files or symbols,
  no run-on sentences listing every edit, and no `Co-Authored-By` or
  "Generated with" lines.
- **Review fixes and squash merges:** Prefer a single clean commit on the PR
  branch (amend or rebase review fixes) so squash merges do not concatenate a
  `* commit 1 / * commit 2` list onto `main`. If a branch keeps multiple
  commits, supply a single clean commit message when squash-merging.

Good — subject only:

    Return the default org in the shape the Pulumi CLI reads

Good — subject + why:

    Cap the native heap at 60% of container memory

    Unset, the Serial GC heap can grow to 80% of the container, leaving too
    little room for off-heap memory before the task is OOM-killed. A
    percentage in the entrypoint scales with every deployment's limit.

Avoid — narrating the diff:

    Centralize 401 and 404 handling in the web QueryClient

    Configure QueryCache and MutationCache onError handlers to redirect to
    login on UnauthorizedError, skip query retries on UnauthorizedError and
    NotFoundError, guard and deduplicate login redirects in redirectToLogin,
    handle UnauthorizedError in useRunEvents, and remove redundant per-route
    retry lambdas and useUnauthorizedRedirect.

Write the reason instead:

    Centralize 401 and 404 handling in the web QueryClient

    Routes each handled 401s differently, so a session expiring mid-mutation
    could flash an error toast before redirecting to sign-in.

### Pull request descriptions

- **Title:** Same rules as a commit subject.
- **Body:** Follow `.github/pull_request_template.md`. Keep `## Summary` to
  1–3 sentences stating the problem and the change (plus screenshots for UI
  changes or non-obvious trade-offs when relevant).
- **No diff inventories or log dumps:** Do not list every touched file,
  component, or helper as bullets under `## Summary`, and do not paste raw
  test output.
