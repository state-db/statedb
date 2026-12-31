# Changelog

Release notes are maintained by hand. Add user-visible changes under `## Unreleased` as they
land; `bin/release` moves that section under the version heading and uses it as the GitHub Release
body.

## Unreleased

## 0.3.0 — 2026-12-31

### Added

- `tools/pulumi/migrate/pulumi-cloud-to-statedb` moves a repository's stacks from Pulumi Cloud to
  statedb. It copies repository tags, re-encrypts state and config secrets, and verifies each
  import. It can resume from a ledger and write a passphrase-encrypted backup to S3 or another
  DIY backend.

- Recent updates link to GitHub pull requests. Stack and workspace headers, **Runs** and run
  details link to pull requests and commits. Run details also link to the repository.

- Terraform and OpenTofu support is in beta. Both store state in statedb through the `cloud` block
  or the `remote` backend. Workspaces belong to statedb organizations, authenticate with statedb API
  tokens, follow stack roles and grants, and appear in the console with their resources, outputs,
  lock, and history. Plans and applies run locally.

- A **State history** tab on every stack and workspace lists its state versions. Anyone who can read the
  stack can download a version with secrets masked, and organization owners can restore an earlier
  one after reviewing the resources it adds, removes, and changes.

- A GitHub Action, `state-db/statedb/actions/terraform`, records Terraform and OpenTofu plans and
  comments them on pull requests. On merge it applies only when a new plan makes the same changes as
  the reviewed one. Sensitive values are masked and the plan itself is not kept.

- Drift status for stacks and workspaces, from `pulumi refresh --preview-only` or the GitHub
  Action's `drift` mode running in your CI. The console lists what changed outside Pulumi or
  Terraform, and statedb never holds cloud credentials.

- The `tfe` provider manages Terraform projects and workspaces in statedb and reads workspace
  outputs. Settings for features statedb does not have are refused with a reason.

- An audit log for organization owners and site administrators, under **Manage → Audit log**: who
  force-unlocked, imported, renamed, or deleted a stack, changed tokens or members, signed in,
  exported state, or decrypted secrets. Management events are kept for 365 days and state and secret
  access for 90 by default.

- Service tokens can be limited to a subset of an organization's stacks and workspaces by name
  pattern: all except those matching patterns such as `prod` or `*-prod`, or only those, such as
  `payments/*`. Stacks outside a token's scope do not exist as far as the token can tell.

- Service tokens can be minted as preview-only, with any stack scope: they run `pulumi preview`
  and `terraform plan` and upload plans for review, but cannot lock, apply, or write state. The
  GitHub Action's `lock: false` input plans pull requests with such a token. Existing tokens keep
  deploy access to every stack.

- A **CLI setup** button in the console header shows how to connect Pulumi, Terraform, or OpenTofu.
  Its commands use `STATEDB_REPORTS_PUBLIC_BASE_URL` when it is set.

### Changed

- The home page filters stacks and workspaces inside each project. Search opens the full result
  list in the table. Back restores the previous search, filters and expanded projects.

- The home page places a Pulumi project under the repository in the `vcs:*` tags of its latest
  applied update, or in the stack's own `vcs:*` tags. It uses the newest among the stacks you can
  see.

- **Runs** lists updates and previews. The drift badge opens check details, where selecting a
  resource opens its inspector. Checks with drift open automatically.

- Deploying the 0.2.0 image returns to 0.2.0 after an upgrade, with no SQL to run. The upgraded
  schema and its data stay in place.

### Fixed

- Terraform breadcrumbs omit the internal `-` route segment.

- Run details show who started the run even when it falls outside the latest 50 runs.

- A browser reloads the console shell on every visit instead of reusing a cached copy for up to
  24 hours after an upgrade. Content-hashed JavaScript and CSS stay cached.

- Deleting a stack from the console works. The request returned 404 for every stack.

- `pulumi stack select --create` creates a missing stack instead of failing with `[0] stack not
  found`, and `pulumi stack rm` on a stack with resources prints the CLI's advice to run `pulumi
  destroy` or pass `--force`.

- The stack page and `pulumi stack export` show the Pulumi version of the CLI that last wrote the
  state instead of always `v3.242.0`. A stack no update or import has written shows no version.

- The stack Activity tab and recent updates on the console home page count each replacement once,
  matching the run page, instead of showing "No changes" for a run that only replaced resources.

- Console links to stacks and projects with a dot in their name open directly and survive a reload
  instead of returning 404.

- Opening a console URL for an unknown organization does not leave the home page empty on later
  visits.

- The console shows an error with a retry button when it cannot load your account, instead of a
  blank page.

- Run logs name the resource for diagnostics on resources without a step, instead of listing them
  under the stack. Run changes show **Value not recorded** when the engine reported no values.

- Ordinary properties named `secure` or `ciphertext` are masked only when they hold a string, the
  form of an encrypted config value.

- Signing in with one identity provider works while a session cookie from another is present.

- Saving an identity provider with a name, or an issuer URL and client ID, that another one uses
  returns 400 instead of 500. Invalid GitHub App setup input also returns 400.

- Service accounts and deactivated users cannot be added as organization members.

- The admin users list does not repeat or skip users between pages.

- Creating a stack applies the same tag limits as setting its tags and returns 400 for invalid tags.

- A pull request report that fails in a database transaction records its error and backs off
  instead of retrying on every poll.

- `deploy/aws/deploy.sh` waits for a continued rollback to finish and can deploy a stack whose first
  change set was never executed.

### Compatibility

- Tested with Pulumi CLI `3.234.0` and `3.259.0`. Terraform and OpenTofu support is in beta, tested
  with Terraform `1.10.5` and OpenTofu `1.9.0`.
- Requires PostgreSQL 14 or newer with LZ4; migrations are tested on PostgreSQL 14, 16, and 18.
- Upgrades from 0.1.0 and 0.2.0 run seven schema migrations at startup and need no configuration
  changes. Creating and renaming stacks on a remaining 0.2.0 replica works during the rollout.
- Back up the database before upgrading.
- A Pulumi project and a Terraform project in one organization need different names.
- The upgrade stops if a Pulumi project is named `-`, which is reserved. Rename it with
  `pulumi stack rename` on the earlier release first.
- A database first installed with this release cannot be used with 0.2.0.
- Create Terraform workspaces and limited or preview-only service tokens only after every replica
  runs this release.
- Before a return to 0.2.0, revoke service tokens limited to some stacks. 0.2.0 ignores the limit,
  so such a token can deploy to every stack in its organization.
- After a return to 0.2.0:
  - Terraform workspaces look like stacks, and anyone allowed to delete stacks can delete them with
    their state.
  - A preview-only token fails, and the service tokens page does not load for an organization that
    has one, even a revoked one.

## 0.2.0 — 2026-11-29

### Changed

- Console home and organization screens list projects as a repository explorer and show running
  and recent updates across stacks.

- A stack counts as failed in the console when its latest applied update failed. A failed preview
  no longer marks the stack failed.

### Fixed

- An update whose CLI stopped renewing its lease is marked failed within one lease TTL of its last
  renewal, plus up to `statedb.lock.reap-interval` (default `5m`), instead of staying in progress
  until the next update on the stack. Updates left in progress by an earlier version are failed on
  the first pass after upgrade.

- `pulumi login` from a signed-out browser goes to sign-in, through the default OIDC provider or the
  console sign-in screen, instead of returning 401.

- The console diffs JSON stored in string values structurally.

- The Helm chart now gives a working first sign-in. It generates a recovery password into a Secret
  and accepts it through the Service and Ingress until you enable an OIDC provider. Set
  `breakGlass.existingSecret` to use your own password hash, or `breakGlass.enabled=false` to turn
  it off.

- Helm chart rollouts drop far fewer requests. Pods wait `shutdownDelaySeconds` before shutting down
  and get a 45-second `terminationGracePeriodSeconds`.

### Added

- Helm chart `extraEnv` and `extraEnvFrom` values for settings the chart does not template.

### Compatibility

- Tested with Pulumi CLI `3.234.0` and `3.259.0`.
- Requires PostgreSQL 14 or newer with LZ4; migrations are tested on PostgreSQL 14, 16, and 18.
- No schema migrations since 0.1.0. Upgrading from 0.1.0 needs no configuration changes, and 0.1.0
  and 0.2.0 replicas can serve together during a rolling upgrade.
- Upgrading an existing Helm release turns on the recovery login unless `breakGlass.enabled=false`
  is set. It stays off while an OIDC provider is enabled.

## 0.1.0 — 2026-11-20

First public release. statedb is at version 0.x: a minor release can include breaking changes, and
this file states each one.

### Added

- Pulumi state backend: an unmodified Pulumi CLI stores stacks, checkpoints, update history, and
  engine events in your PostgreSQL database, with stack locking and recovery of interrupted updates.
- Web console for stacks, resources, and update history, and for administering organizations,
  users, identity providers, and service tokens.
- Sign-in through OpenID Connect, service account tokens for CI, and organization roles enforced
  with Cedar policies.
- Pulumi's `service` secrets provider, backed by a keyset stored in the database.
- Optional GitHub App that reports previews and updates on pull requests.
- Native image for `linux/amd64` and `linux/arm64` at `ghcr.io/state-db/statedb`, with build
  provenance and SBOM attestations, and Java and container SBOMs attached to the release.
- AWS CloudFormation template, attached to the release, for two ECS replicas and encrypted RDS
  PostgreSQL with ECS task-role database authentication.

### Compatibility

- Tested with Pulumi CLI `3.234.0` and `3.259.0`.
- Requires PostgreSQL 14 or newer with LZ4; migrations are tested on PostgreSQL 14, 16, and 18.
- This release creates the schema. There is no earlier release to upgrade from.
