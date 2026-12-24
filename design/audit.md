# Audit log

The audit log has two tables. `audit_events` records management actions on
stacks, Terraform workspaces, projects, tokens, memberships, and sign-in: who
broke a lock, who imported or overwrote state, and who changed a token's or
project's scope. `audit_data_access` records every state and secret read, rolled
up into 15-minute buckets.

## Management events

| Action | Recorded by | Detail |
| --- | --- | --- |
| `lock.force_unlock` | Console force-unlock (`StackLockCanceller#forceCancelLock`); TFE `actions/force-unlock` (`TofuWorkspaceLock#forceUnlock`) | `lockId`, `lockedBy`, `updateId` or `own` |
| `update.cancel` | `pulumi cancel` (`StackLockCanceller#forceCancelUpdate`) | `updateId`, `kind`, `status` |
| `state.import` | Pulumi `stack import` and the `state` commands built on it (`StackImporter`) | `updateId`, `version`, `resources` |
| `state.rollback` | A restore of an earlier state version: `TofuStateWriter#restore` from the TFE rollback or the console, `StackImporter#restoreVersion` from the console | `version`, `fromVersion`, `toVersion`; `serial`, `fromSerial`, `toSerial` for Terraform; `updateId` for Pulumi |
| `state.force_write` | A forced Terraform state write that lowers the serial, changes the lineage, or replaces the current serial (`TofuStateWriter`) | `serial`, `previousSerial`, `lineageChanged` |
| `stack.delete` | `StackDeleter`, from the Pulumi API, the TFE API, or the console | `force` |
| `stack.rename` | `StackRenamer` | `from`, `to` |
| `project.create`, `project.rename`, `project.delete` | `TofuProjectWriter` | `from`, `to` |
| `workspace.move` | `TofuWorkspaceMover` | `from`, `to` |
| `workspace.repository_set`, `workspace.repository_clear` | `TofuWorkspaceRepository`, when the link changes | `repository`, `root` |
| `token.create`, `token.revoke` | `ServiceAccountCreator`, `ServiceAccountRevoker`; personal CLI tokens in `CliTokenMinter` and `DELETE /api/tokens/{id}` | access profile, stack scope and patterns, expiry; `kind` and `expiresAt` for personal tokens |
| `member.add`, `member.role_change`, `member.remove` | `OrgMembershipWriter` | `role`, or `from` and `to` |
| `org.create`, `org.delete` | `AdminOrganizationsResource` | |
| `auth.login` | `OidcUserProvisioner`, once per completed OIDC code flow | `provider` |
| `auth.break_glass_login` | `LocalGlassIdentityProvider`; a wrong password is recorded as `denied` | |

Personal CLI tokens belong to no organization, so their events appear only in the site-wide
log.

Not recorded:

- Journal, checkpoint, event, and Terraform state writes of a normal run.
- Console page views. The console renders Pulumi secrets as masked badges and
  Terraform sensitive values as the secret sentinel; it has no reveal path.
- Cedar grant changes. Grants have no application write path; they change
  only through SQL.

Each row holds the action, the outcome (`succeeded` or `denied`), the
organization id and name, the target (kind, id, and name), the actor (user id,
API token id, and credential), the client IP and user agent, and a small JSON
detail. The detail never holds secret values, token material, or state content.

## Data access

| Action | Recorded by | Items | Detail |
| --- | --- | --- | --- |
| `state.export` | Pulumi `GET .../export` and `.../export/{version}`; console export | 0 | `via` (`api` or `console`), `versions` |
| `state.download` | TFE `state-versions/{id}/download`; console download of an earlier version | 0 | `stateVersions`, `serials`; from the console `via`, `versions`, and `serials` for Terraform |
| `secrets.decrypt` | Pulumi `decrypt` (1) and `batch-decrypt` (values returned) | values decrypted | |
| `output.read_sensitive` | TFE `state-version-outputs/{id}` for a sensitive output | 1 | `outputs`, `stateVersions` |

Every read is recorded, including the reads a run makes. The Pulumi CLI exports
state and decrypts secrets during `up`, `preview`, `refresh`, and `destroy`, but
neither request carries an update id or lease token, and `refresh` and
`destroy` read before they create their update, so a read cannot be tied to a
run. The user agent names the CLI command, but the client controls it.
Terraform and OpenTofu lock a workspace without creating a run, so holding the
lock does not mark a download as part of one.

`DataAccessLog` keeps one row per 15-minute bucket for each target, action,
actor user, credential, and API token. A read runs one `INSERT ... ON CONFLICT
DO UPDATE` that adds one to `request_count`, adds its items to `item_count`,
moves `last_seen_at`, appends the client IP to `client_ips` if it is new and
the list holds fewer than 16 addresses, and replaces `last_user_agent`. Each
detail key holds a list of the distinct values its reads named, in first-seen
order, so a row names every output read in its bucket.
`audit_data_access_merge_detail` appends a value that is new to its list while
the list holds fewer than 16 values; once the list is full, it counts the read
under `more.<key>` instead, as in `{"outputs": [...], "more": {"outputs": 3}}`.
The bucket
is `date_bin('15 minutes', now(), TIMESTAMPTZ '2020-01-01 00:00:00+00')` on
the database clock, so every replica agrees on it. Concurrent reads in one
bucket serialize on the unique key and both count.

The upsert commits in its own transaction before the response carries any
state or plaintext. A decrypt records only after every value decrypted. If the
write fails, the read fails.

## Actors

The credential is `console_session`, `oidc_cli_token` (personal CLI tokens,
from `pulumi login` or the console), `service_account_token`, or `break_glass`.
A break-glass sign-in opens a console session as the bootstrap administrator;
the audit log records that session as `break_glass`.

Rows carry ids and names rather than foreign keys, so a row outlives the stack,
project, token, or organization it names. A target's name is its name when the
row was written; the id stays the same across renames.

The client IP is the Vert.x remote address, which honors
`QUARKUS_HTTP_PROXY_PROXY_ADDRESS_FORWARDING` like the rest of the request
handling. Sign-in reads it from the login or callback request.

## Integrity

`AuditLog#record` requires the caller's transaction, and every management
action records its event inside the service method that performs it. A
committed action therefore always has its event, and an action that fails or
rolls back has none. Refused attempts that end the request, such as a wrong
break-glass password, use `recordAttempt`. An OIDC sign-in records its event in
the transaction that provisions the user, during code-flow completion and
before Quarkus issues the session cookie. A refused Terraform force-unlock
commits its `denied` event with the transaction that found the lock.

`trg_audit_events_append_only` rejects `UPDATE`, `DELETE`, and `TRUNCATE` on
`audit_events`. `trg_audit_data_access_monotonic` rejects `TRUNCATE` and
`DELETE` on `audit_data_access`, and an `UPDATE` that changes the id, bucket,
`first_seen_at`, organization, action, actor, credential, token, or target,
lowers either count or `last_seen_at`, drops a client IP or a detail key or
list value, or lowers a `more` count. On both tables a
delete passes only in a transaction that set `statedb.audit_purge` with
`set_config(..., true)`, which only the retention job does.

## Reading

`GET /api/orgs/{org}/audit` and `GET /api/orgs/{org}/audit/access` return one
organization's management events and data access rows and require the Cedar
action `audit:Read`, which owners hold. `GET /api/admin/audit` and
`GET /api/admin/audit/access` return rows from every organization, plus site
events such as sign-ins and personal token changes, and require
`audit:ReadSite`, a site-administration action. All four accept `action`,
`actor` (email or display name substring), `credential`, `target` (name
substring), `targetId`, `from`, and `to`, and the site routes also accept
`org`. On the access routes, `from` and `to` keep rows whose 15-minute bucket
overlaps the range.

`AuditEventFinder` pages newest first by keyset on `(created_at, id)`, and
`DataAccessFinder` pages newest bucket first by keyset on `(bucket_start, id)`,
50 rows at a time. A row's bucket never changes, so a read that arrives while
someone pages through the access tab updates its row in place instead of
moving it to another page. A page returns an opaque `nextCursor` and the
filtered total. The console's **Manage → Audit log** page has a **Management**
tab and a **State & secret access** tab, which share the filters and follow
cursors forward when they jump to a page they have not loaded yet. The access
tab shows each detail list's values, followed by "and N more" from the row's
`more` count once the list is full. A stack or workspace page links to the log
filtered to that target on both tabs.

## Retention

`AuditEventPurger` runs every six hours. It deletes management events older
than `statedb.audit.retention` (`STATEDB_AUDIT_RETENTION`, default `365d`) and
data access rows whose bucket ended longer ago than
`statedb.audit.data-access-retention`
(`STATEDB_AUDIT_DATA_ACCESS_RETENTION`, default `90d`), in batches of 1000, one
transaction per batch. The batch query uses
`FOR UPDATE SKIP LOCKED`, so replicas running at once never block on or
delete the same rows, and the job needs no advisory lock.
