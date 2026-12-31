---
title: CLI compatibility
description: Tested Pulumi, Terraform, OpenTofu, and PostgreSQL versions, supported workspace operations, and CLI contract, smoke, and fault test coverage.
---

statedb is tested against unmodified Pulumi, Terraform, and OpenTofu CLIs and
against PostgreSQL migration chains. Each backend is verified along its own
protocol, state-write, and failure-recovery paths.

## Tested versions

| Component | Tested versions | Scope |
| --- | --- | --- |
| Pulumi CLI | `3.234.0`, `3.259.0` | Release gate smoke and fault matrix (`.github/workflows/native.yml`). Recorded fixtures and the Go snapshot verifier come from `3.259.0`. Recognized CLIs older than `3.225.0` (before delta-checkpoint journaling) are rejected. |
| Terraform CLI | `1.10.5` | Real-CLI HTTPS smoke suite (`TerraformCliSmokeIT`), plus `hashicorp/tfe` provider `0.84.0`. |
| OpenTofu CLI | `1.9.0` | Real-CLI HTTPS smoke suite (`TerraformCliSmokeIT`), including client-side state encryption. |
| PostgreSQL | `14`, `16`, `18` | Flyway migration chain replay (`bin/generate-db-schema --check`); separate from CLI version checks. |

These versions are tested reference points rather than a blanket guarantee for
untested releases. Before adopting another CLI version, check its release notes
and run `./dev protocol` against it.

## Pulumi

### Recorded CLI sessions and checkpoint integrity

- **Recorded traffic replay**
  ([`ContractReplayTest`](https://github.com/state-db/statedb/blob/main/modules/app/src/test/java/app/statedb/app/contract/ContractReplayTest.java),
  [`FixtureReplay`](https://github.com/state-db/statedb/blob/main/modules/app/src/test/java/app/statedb/app/contract/FixtureReplay.java),
  [`SecretsFixtureReplayTest`](https://github.com/state-db/statedb/blob/main/modules/app/src/test/java/app/statedb/app/secrets/SecretsFixtureReplayTest.java))
  replays captured HTTP exchanges from real Pulumi CLI sessions individually and
  as chained lifecycle, metadata, and cancellation sequences, checking HTTP
  status codes and selected normalized JSON fields (dynamic IDs and timestamps
  normalized; secret encrypt/decrypt exchanges tested separately).
- **Snapshot integrity verification**
  ([`tools/pulumi/verify/main.go`](https://github.com/state-db/statedb/blob/main/tools/pulumi/verify/main.go),
  [`PulumiDeploymentAssert`](https://github.com/state-db/statedb/blob/main/modules/test-support/src/main/java/app/statedb/testsupport/pulumi/PulumiDeploymentAssert.java))
  passes checkpoints assembled in tests to Pulumi's own
  `snapshot.VerifyIntegrity`. This is a test-suite assertion verifying parent
  links, dependencies, and pending operations, separate from server upload
  validation.
- **Real-CLI smoke suites**
  ([`modules/pulumi-cli-smoke`](https://github.com/state-db/statedb/tree/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke))
  drive unmodified Pulumi CLI containers across stack lifecycle, versioned
  exports, `StackReference` secret handling, tags/graph/history/rename, secrets
  provider migration, `state` edits/moves and version restore, resource import,
  config, watch, scoped preview-only service tokens and dry-run refresh drift
  checks
  ([`PreviewTokenSmokeIT`](https://github.com/state-db/statedb/blob/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/PreviewTokenSmokeIT.java)),
  and `501` responses on unsupported Pulumi Cloud commands.

### Pulumi fault scenarios and State Safety Report

Seven annotated Pulumi fault-injection tests run real CLI containers against
induced failures and write `target/state-safety-report.md` via
[`StateSafetyReport`](https://github.com/state-db/statedb/blob/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/faults/StateSafetyReport.java).
Only these Pulumi fault scenarios feed the State Safety Report.

| Test class | Scenario and verified outcome |
| --- | --- |
| [`CrashRecoveryFaultIT`](https://github.com/state-db/statedb/blob/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/faults/CrashRecoveryFaultIT.java) | Kills the CLI mid-`up` with `SIGKILL` before flush. Committed journal entries and the lease survive, exported state records the in-flight create as a pending operation, concurrent updates are refused until lease expiry, and the next update recovers cleanly. |
| [`ConcurrentUpdateFaultIT`](https://github.com/state-db/statedb/blob/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/faults/ConcurrentUpdateFaultIT.java) | Starts two concurrent `pulumi up` runs on one stack. Exactly one acquires the lease and succeeds; the other exits with a conflict without mutating state. |
| [`LeaseRenewalFaultIT`](https://github.com/state-db/statedb/blob/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/faults/LeaseRenewalFaultIT.java) | Runs `pulumi up` past 2.5 minutes so the CLI renews its lease. Verifies `heartbeat_at` advances, the lease token hash rotates, and the update completes. |
| [`ForcedCancelFaultIT`](https://github.com/state-db/statedb/blob/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/faults/ForcedCancelFaultIT.java) | Runs `pulumi cancel --yes` from a second CLI container against a stuck update. Verifies the lease row is removed and a subsequent preview succeeds. |
| [`FailedDeploymentFaultIT`](https://github.com/state-db/statedb/blob/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/faults/FailedDeploymentFaultIT.java) | Triggers a provider error mid-deployment. Resources created before the failure stay in state, the failed resource does not, the update is marked failed, and a fixed `up` succeeds. |
| [`SecretsDurabilityFaultIT`](https://github.com/state-db/statedb/blob/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/faults/SecretsDurabilityFaultIT.java) | Compacts journal entries into a base snapshot on a stack with secret outputs. Normalized exports match before and after compaction, pass `VerifyIntegrity`, and decrypt from a fresh `PULUMI_HOME`. |
| [`CorruptedImportFaultIT`](https://github.com/state-db/statedb/blob/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/faults/CorruptedImportFaultIT.java) | Runs `pulumi stack import` with a tampered checkpoint (unsupported schema version). The server rejects the import before persistence and preserves prior valid state. |

## Terraform and OpenTofu

Terraform and OpenTofu support is in beta and requires statedb 0.3.0 or later.
Both CLIs connect over HTTPS using the `cloud` block or the `remote` backend.

### Supported commands

| Command or interface | Behavior |
| --- | --- |
| `login`, `logout` | Token login via the console's **Tokens** page and local credential removal |
| `init`, `plan`, `apply`, `destroy`, `refresh` | Execute locally or in CI; statedb locks the workspace and stores each new state version |
| `output`, `terraform_remote_state` | Read workspace outputs; reading sensitive values or raw state requires secret-read permission |
| `state list`, `show`, `pull`, `push`, `mv`, `rm` | Inspect and mutate workspace state versions |
| `force-unlock <org>/<workspace>` | Release your own abandoned workspace lock; site administrators can release another user's lock from **Manage → Operations** |
| `workspace list`, `select`, `new`, `delete` | Supported with `workspaces { prefix = "..." }` on `backend "remote"`, or via `TF_WORKSPACE` |
| [`hashicorp/tfe` provider](/docs/terraform/provider/) | Manages projects and workspaces and reads outputs; see the [provider support matrix](/docs/terraform/provider/#supported-resources-and-data-sources) |

Each state write appears in workspace history as `State vN`, stamped with the
CLI and version that wrote it, and diffs changed resources and outputs against
the preceding version.

### Tested scenarios

| Layer | What the tests exercise | Source |
| --- | --- | --- |
| Both real CLIs over TLS | `login` with a pasted token, `logout`, `cloud` `init`, `apply`, normal and sensitive outputs, saved plan upload and masking, apply and stale-plan rejection, project selection, lock contention, killed `apply`, `force-unlock` and recovery `apply`; `remote` prefix mapping with empty `init`, `workspace new`/`list`/`select`/`delete`, and `apply`. | [`TerraformCliSmokeIT`](https://github.com/state-db/statedb/blob/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/TerraformCliSmokeIT.java) |
| Both CLIs with the action script | Scoped tokens, review and apply on merge, promotion by plan ID, apply before merge, changed plans and moved PR heads, fork rejection, PR comments, and sandbox creation through cleanup (GitHub REST calls run against [`GitHubStub`](https://github.com/state-db/statedb/blob/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/GitHubStub.java)). | [`TerraformCliSmokeIT`](https://github.com/state-db/statedb/blob/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/TerraformCliSmokeIT.java), [`GitHubStub`](https://github.com/state-db/statedb/blob/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/GitHubStub.java) |
| Both CLIs with drift mode | Clean and drifted resources, refusal of partial `-target`/`-exclude` flags, retry deduplication, and unchanged state version count. | [`TerraformCliSmokeIT`](https://github.com/state-db/statedb/blob/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/TerraformCliSmokeIT.java) |
| Terraform-specific smoke | State version rollback via API followed by `plan` and `apply`; `tfe` `0.84.0` provider creating a project and workspace, reading outputs, workspace IDs, and organization data, planning cleanly with zero drift, and destroying managed objects. | [`TerraformCliSmokeIT`](https://github.com/state-db/statedb/blob/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/TerraformCliSmokeIT.java) |
| OpenTofu-specific smoke | Client-side encrypted state storage, decrypted CLI outputs, redacted console rendering with sensitive values removed, updated resource counts after `tofu state rm`, and forced-upload encrypted state restore. | [`TerraformCliSmokeIT`](https://github.com/state-db/statedb/blob/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/TerraformCliSmokeIT.java) |
| API contract | Service discovery, bearer token auth, local execution reporting, workspace and project permissions, locking, state MD5/serial/lineage validation, upload retries, safe delete, Pulumi/TFE isolation, and `/api/v2/` provider alias behavior. | [`TofuCloudBackendContractTest`](https://github.com/state-db/statedb/blob/main/modules/app/src/test/java/app/statedb/app/tofu/TofuCloudBackendContractTest.java) |
| Console and persistence | Version diffs and redacted exports, masked attributes and outputs, plan reports, promotion and apply links, concurrent verification locking, version history, restore refusal rules, `moved` blocks, and refresh-only drift conversion. | [`TofuConsoleRunsTest`](https://github.com/state-db/statedb/blob/main/modules/app/src/test/java/app/statedb/app/console/TofuConsoleRunsTest.java), [`TofuPlanPromotionTest`](https://github.com/state-db/statedb/blob/main/modules/app/src/test/java/app/statedb/app/console/TofuPlanPromotionTest.java), [`TofuStateRollbackTest`](https://github.com/state-db/statedb/blob/main/modules/app/src/test/java/app/statedb/app/console/TofuStateRollbackTest.java), [`TofuStateDocumentTest`](https://github.com/state-db/statedb/blob/main/modules/app/src/test/java/app/statedb/persistence/tofu/TofuStateDocumentTest.java), [`TofuRunChangesTest`](https://github.com/state-db/statedb/blob/main/modules/app/src/test/java/app/statedb/persistence/tofu/TofuRunChangesTest.java), [`TofuRedactedStateTest`](https://github.com/state-db/statedb/blob/main/modules/app/src/test/java/app/statedb/persistence/tofu/TofuRedactedStateTest.java), [`TofuPlanTest`](https://github.com/state-db/statedb/blob/main/modules/app/src/test/java/app/statedb/persistence/tofu/TofuPlanTest.java) |

The interrupted workspace `apply` and `force-unlock` recovery check runs inside
`TerraformCliSmokeIT` rather than the Pulumi-only State Safety Report.

### Limits

- On a hostname with a custom port, the browser URL opened by `terraform login`
  and `tofu login` omits the port. Open the console's **Tokens** page directly
  and paste the token; see
  [Hosts with a custom port](/docs/authentication/#hosts-with-a-custom-port).
- Workspace tags, including `workspaces { tags = [...] }`, are not supported.
- Remote execution, run triggers, server-stored variables, and server-side
  policy checks are not implemented. Plans appear in statedb only when uploaded
  from CI.
- Terraform's `http` backend is not implemented; use the `cloud` block or
  `backend "remote"`.
- Individual raw state uploads are bounded by the server's HTTP body limit
  (`10 MB` by default; configure `QUARKUS_HTTP_LIMITS_MAX_BODY_SIZE` for larger
  states).

## PostgreSQL

Every release build replays the complete Flyway migration chain on PostgreSQL
`14`, `16`, and `18` (`bin/generate-db-schema --check` in
[`.github/workflows/native.yml`](https://github.com/state-db/statedb/blob/main/.github/workflows/native.yml)).
At startup, statedb also verifies that PostgreSQL was built with `LZ4`
compression before applying migrations.
