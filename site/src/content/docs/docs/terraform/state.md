---
title: State and recovery
description: Workspace access rules, locking, OpenTofu client-side encrypted state, version history, masked console downloads, and restoring state.
---

statedb stores each uploaded state file by version and keeps full state version
history in PostgreSQL. Every write requires the caller's workspace lock and a
matching MD5 checksum, and checks embedded `serial` and `lineage` headers when
both are present in JSON state. Ordinary writes reject a different known
lineage, a lower serial, or the current serial with a different checksum, while
a retry with the current serial and identical MD5 reuses the existing state
version. Forced writes (`force`) permit overriding those serial and lineage
checks and record an audit event only when a write lowers the serial, changes a
known lineage, or replaces the state at the current serial.

## Access

Workspaces follow the same organization roles and grants as Pulumi stacks, and a
service token's stack scope applies by workspace name or `project/name`; see
[Authentication and access](/docs/authentication/).

Raw state files can contain secret values in plaintext. Reading raw state with
`terraform state pull`, `tofu state pull`, `terraform_remote_state`, or the
state download API requires permission to read secrets.

In the browser, the console masks sensitive resource attributes and sensitive
outputs. The **Download state** button on a workspace or history row downloads a
copy with every marked sensitive value replaced by `[secret]`.

## Workspace locks

A Terraform or OpenTofu lock persists until the CLI unlocks the workspace. While
a workspace is locked, concurrent state writes and conflicting locks are refused
with `409`.

- To release your own abandoned lock after confirming the CLI process has
  stopped, run `terraform force-unlock <org>/<workspace>` or
  `tofu force-unlock <org>/<workspace>`, such as
  `terraform force-unlock acme/network-dev`.
- To release another user's lock, a site administrator can use **Force unlock**
  under **Manage → Operations → Active locks** in the console.

Releasing a workspace lock does not stop a running CLI process; if one is still
running, it fails on its next state write. See
[Locked workspaces](/docs/operations/#locked-workspaces) for recovery steps.

## Encrypted state

OpenTofu [state encryption](https://opentofu.org/docs/language/state/encryption/)
works with both the `cloud` block and the `remote` backend. statedb stores the
encrypted state bytes unchanged, and `tofu` decrypts them on the client when
reading state or outputs. Keep custody of your OpenTofu encryption keys
independently of the statedb database.

Alongside the encrypted state, the CLI uploads plaintext renderings of the
outputs and, with the `cloud` block, of every resource. statedb removes all
values marked sensitive before storing that rendering, so the console lists the
workspace's resources and outputs while keeping marked secrets masked. Values
that the configuration or provider does not mark sensitive are stored as sent.

With the `remote` backend, the CLI sends output renderings only, so the console
lists outputs without resources.

<figure class="doc-figure">
  <a href="/screens/opentofu-outputs.webp">
    <img
      src="/screens/opentofu-outputs.webp"
      alt="The Secrets filter shows private_label with a lock and the command tofu output -json."
      width="1160"
      height="212"
      loading="lazy"
    />
  </a>
  <figcaption>The console masks the output and shows the local OpenTofu command.</figcaption>
</figure>

## State history and rollback

The workspace's **State history** tab lists every state version newest first, with its
Terraform serial, the run that wrote it (`State v3`), who wrote it, and its
resource count.

- **Download** / **Download state** in the console saves a masked JSON rendering
  with marked sensitive values replaced by `[secret]`. For client-side encrypted
  state, the console export contains that masked rendering rather than the
  stored ciphertext and cannot recover encrypted state. A state version with
  neither readable format-4 state nor a redacted rendering has no console
  download.
- `terraform state pull` and `tofu state pull` read the current state (`tofu
  state pull` decrypts client-encrypted state locally and writes plaintext
  JSON), while each version's authenticated `hosted-state-download-url`
  (`GET /tfe/api/v2/state-versions/{id}/download`, listed by
  `GET /tfe/api/v2/state-versions?filter[organization][name]={org}&filter[workspace][name]={workspace}`)
  returns the raw stored bytes of that version — ciphertext for client-side
  encrypted state — to callers with secret-read permission.

### Restore

**Restore…** on an earlier version writes that version's state as a new current
state version with the next serial and the same lineage. Before confirming, the
dialog compares the chosen version against current state and shows how many
recorded resources would be added, changed, or removed.

<figure class="doc-figure">
  <a href="/screens/workspace-restore.webp">
    <img
      src="/screens/workspace-restore.webp"
      alt="Restoring demo-network-prod to version 2 would add one resource to state, change one and remove two."
      width="592"
      height="284"
      loading="lazy"
    />
  </a>
  <figcaption>Check how the recorded resources would change before restoring a version.</figcaption>
</figure>

Restoring a state version does not change cloud infrastructure; infrastructure
changes only on the next `terraform apply` or `tofu apply`.

- The console acquires and releases the workspace lock in one transaction, so it
  refuses a restore while any lock is active — including your own — or if a
  newer version was written after you opened the dialog.
- Versions from another lineage cannot be restored.
- Client-side encrypted state cannot be restored from the console or rollback
  API, and readable state cannot be restored over encrypted state through those
  paths; see [Restore encrypted state](#restore-encrypted-state).
- Scripts and the [`tfe` provider](/docs/terraform/provider/) can list versions
  with `GET /tfe/api/v2/state-versions?filter[organization][name]={org}&filter[workspace][name]={workspace}`
  and roll back readable state with
  `PATCH /tfe/api/v2/workspaces/{id}/state-versions` while holding the workspace
  lock. Restoring requires the organization `owner` role.

### Restore encrypted state

To restore an encrypted state version, or to restore a readable state version
over encrypted state, lock the workspace and upload the target version's raw
bytes through the state-versions API. `tofu state push` cannot do either, with
or without `-force`.

Because `tofu state pull` writes plaintext, back up the current state first by
downloading its raw bytes from `GET /tfe/api/v2/state-versions/{id}/download`.
Then:

1. Read the workspace `{id}` from
   `GET /tfe/api/v2/organizations/{org}/workspaces/{workspace}` and lock the
   workspace with `POST /tfe/api/v2/workspaces/{id}/actions/lock`.
2. Read the target version's `serial`, `lineage`, and `md5` from
   `GET /tfe/api/v2/state-versions/{id}`, and download its raw bytes from
   `GET /tfe/api/v2/state-versions/{id}/download`.
3. `POST /tfe/api/v2/workspaces/{id}/state-versions` with `data.type` set to
   `"state-versions"` and `data.attributes` containing `serial`, `lineage`,
   `md5`, `force: true`, and `state` set to the base64 of the raw bytes, and
   confirm a `201` response. For encrypted state only, also set
   `json-state-outputs` to the base64 of a JSON object mapping each output name
   from every page of `GET /tfe/api/v2/state-versions/{id}/outputs` to
   `{"sensitive": ..., "value": ...}`, omitting `value` for sensitive outputs;
   without it, `tofu output` finds no outputs through the `cloud` block. The
   restored version has no resource listing in the console until the next state
   write.
4. Unlock the workspace with `POST /tfe/api/v2/workspaces/{id}/actions/unlock`
   (including if an earlier step fails).

A readable version restored over encrypted state is stored unencrypted and stays
readable in the workspace history. With state encryption configured, OpenTofu
reads it only when the `state` block has a fallback to the `unencrypted`
method; the next state write encrypts the current state again. A forced write is
audited only when it lowers the serial, changes the lineage, or replaces the
state at the current serial.
