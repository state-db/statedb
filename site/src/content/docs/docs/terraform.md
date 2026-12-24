---
title: Terraform and OpenTofu
description: Store Terraform and OpenTofu state in statedb with the cloud block.
---

statedb stores Terraform and OpenTofu state beside Pulumi stacks. Workspaces
belong to the same organizations, use the same tokens and access rules, and
appear in the same console.

Plans and applies run on your machine or in CI. statedb stores state.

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
hold their configuration. To set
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

Scripts can list versions with `GET /state-versions`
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
  available.
- The `http` backend is not implemented.
- A single state file can be up to the server's request body limit, 10 MB by
  default. Raise `QUARKUS_HTTP_LIMITS_MAX_BODY_SIZE` for larger states.
