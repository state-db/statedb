<div align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/brand/statedb-logo-dark.svg">
    <img src="assets/brand/statedb-logo.svg" alt="statedb, self-hosted state backend" width="460">
  </picture>
</div>

<img src="assets/brand/statedb-mascot.png" alt="The statedb mascot" align="right" width="130">

statedb is a self-hosted state backend and web console for [Pulumi](https://www.pulumi.com/), [Terraform](https://www.terraform.io/), and [OpenTofu](https://opentofu.org/), backed by PostgreSQL.

Point an unmodified Pulumi CLI at your statedb URL:

```sh
pulumi login https://statedb.example.com/pulumi
```

Or connect unmodified Terraform or OpenTofu workspaces over HTTPS with the `cloud` block (beta, requires statedb 0.3.0 or later):

```hcl
terraform {
  cloud {
    hostname     = "statedb.example.com"
    organization = "acme"

    workspaces {
      name = "network-dev"
    }
  }
}
```

Your CLI runs on your machine or CI runner and calls cloud providers directly. statedb stores state, locks, history, and review reports in PostgreSQL; it never runs Pulumi, Terraform, or OpenTofu and never receives your cloud credentials.

## What you get

- **State in PostgreSQL.** Pulumi checkpoints and journals, Terraform and OpenTofu workspace state versions, locks, run history, and access rules live in one PostgreSQL 14+ database (with LZ4) that you back up and restore with your existing database tooling.
- **Per-backend locking and recovery.** Pulumi updates hold renewable 5-minute stack leases (`pulumi cancel` or lease expiry clears interrupted runs). Terraform and OpenTofu workspaces hold persistent locks until released (with CLI `force-unlock` for your own lock and administrator unlock in the console).
- **One web console.** Browse stacks and workspaces, search resources and relationships, compare consecutive state versions or Pulumi engine events, mask secret and sensitive values, and restore prior versions.
- **Shared identity and access.** Sign in through OpenID Connect, approve `pulumi login` in the browser, paste personal CLI tokens for `terraform login` or `tofu login`, and enforce organization roles, per-stack/workspace grants, and scoped CI service tokens (`PULUMI_ACCESS_TOKEN` or `TF_TOKEN_<host>`) with [Cedar](https://www.cedarpolicy.com/).
- **Secrets and client-side encryption.** Pulumi stacks can use statedb's `service` secrets provider, a passphrase, or a cloud KMS. OpenTofu client-side encrypted state round-trips unchanged while sensitive values are stripped from the console's redacted view.
- **Pull request reports and drift checks.** Post Pulumi preview/update reports via an optional GitHub App, verify and promote Terraform or OpenTofu plans with `actions/terraform`, manage projects and workspaces with the `tfe` provider, and track scheduled drift checks across all three CLIs.
- **One container.** A single native executable with the web console built in. Run two or more stateless replicas behind HTTPS with PostgreSQL and nothing else.

statedb is at version 0.x. A minor release can include breaking changes; the [changelog](CHANGELOG.md) states each one.

## Try it

### Local Pulumi evaluation (Docker Compose)

You need Docker and the Pulumi CLI:

```sh
curl -O https://raw.githubusercontent.com/state-db/statedb/main/examples/compose.yml
docker compose -f compose.yml up
```

Sign in at `http://localhost:8080` with any username and password `statedb`, then connect from any Pulumi project:

```sh
pulumi login http://localhost:8080/pulumi
pulumi stack init acme/dev
pulumi preview
```

This Compose file is for local Pulumi evaluation only (it uses loopback HTTP and a fixed password and session secret). See the [Pulumi quickstart](site/src/content/docs/docs/quickstart.md).

### Terraform and OpenTofu

Terraform and OpenTofu support is in beta. It requires statedb 0.3.0 or later and a statedb host with trusted HTTPS for service discovery. Follow the [Terraform and OpenTofu quickstart](site/src/content/docs/docs/terraform.md) to sign in, initialize a `cloud` workspace, and inspect your first state version.

## Documentation

| To do this | Read |
| --- | --- |
| Connect Pulumi or migrate existing Pulumi checkpoints | [Pulumi quickstart](site/src/content/docs/docs/quickstart.md), [Migrate Pulumi stacks](site/src/content/docs/docs/migration.md), and [Pulumi PR reports and drift checks](site/src/content/docs/docs/pulumi/ci.md) |
| Connect Terraform or OpenTofu, migrate local state, or run CI plan verification | [Terraform and OpenTofu](site/src/content/docs/docs/terraform.md), [Projects and workspaces](site/src/content/docs/docs/terraform/workspaces.md), [State and recovery](site/src/content/docs/docs/terraform/state.md), and [GitHub Actions](site/src/content/docs/docs/terraform/ci.md) |
| Install on Kubernetes, AWS, Azure, Google Cloud, or your own host | [Choose an installation](site/src/content/docs/docs/install/index.md) and [Self-managed installation](site/src/content/docs/docs/deployment.md) |
| Set up OIDC sign-in, roles, and scoped service tokens | [Authentication and access](site/src/content/docs/docs/authentication.md) and [Use the console](site/src/content/docs/docs/management.md) |
| Upgrade, back up, size, monitor, and recover locks | [Operate statedb](site/src/content/docs/docs/operations.md) |
| Check tested CLI and PostgreSQL versions and supported operations | [CLI compatibility](site/src/content/docs/docs/compatibility.md) |
| Understand request flows and storage internals | [Architecture](site/src/content/docs/docs/architecture.md) and the [design reference](design/README.md) |

## How it is tested

- **Contract tests.** Recorded HTTP exchanges from real Pulumi CLI sessions (`ContractReplayTest`, `SecretsFixtureReplayTest`) check status codes and normalized JSON responses, while `TofuCloudBackendContractTest` exercises discovery, locking, state validation, retries, permissions, and `tfe` provider routes in CLI request order.
- **Snapshot integrity.** Pulumi checkpoints assembled in tests are verified with Pulumi's own `snapshot.VerifyIntegrity` through [`tools/pulumi/verify`](tools/pulumi/verify).
- **Real-CLI smoke suites.** Unmodified Pulumi, Terraform, and OpenTofu CLI containers run against statedb (`modules/pulumi-cli-smoke`), covering TLS login, `cloud` and `remote` backends, `actions/terraform` merge/promotion/before-merge/sandbox/drift workflows, state rollback, `hashicorp/tfe` provider management, OpenTofu client-side encrypted state, and scoped preview-only tokens.
- **Pulumi fault injection.** Seven fault scenarios (`faults/*FaultIT.java`) test `SIGKILL` mid-update, concurrent update contention, lease renewal past 2.5 minutes, forced cancellation, mid-deploy provider failure, compaction with secrets, and corrupted checkpoint imports, writing a State Safety Report (`target/state-safety-report.md`) on every run.

Release builds repeat the Pulumi CLI matrix and replay the Flyway migration chain across PostgreSQL 14, 16, and 18. See the [CLI test guide](modules/pulumi-cli-smoke/README.md) and [CLI compatibility](site/src/content/docs/docs/compatibility.md).

## Development

The service is Java 21 on Quarkus, the console is React built with Bun, and the Pulumi verification tooling is Go. [mise](https://mise.jdx.dev/) pins all three.

### Set up

```sh
brew install mise lima
mise trust mise.toml
./dev doctor
```

### Verify a change

Builds and tests run through `./dev`, which copies the workspace into a disposable [Lima](https://lima-vm.io/) VM with no host mounts or credentials. A failed run names the failing step and copies its test reports to `artifacts/dev-reports/`.

| Command | Purpose |
| --- | --- |
| `./dev doctor` | Check local prerequisites |
| `./dev quick` | Fast checks while you work |
| `./dev check` | The full gate; run it before you open a pull request |
| `./dev protocol` | Real CLI smoke and Pulumi fault tests |
| `./dev native-contract` | Native-image reachability checks |
| `./dev schema` | Regenerate `design/schema.sql` after a migration |
| `./dev vm-reset` | Delete the verification VM |

### Run it locally

The workbench starts PostgreSQL, a mock identity provider, the service, and the console. It needs Docker and the Pulumi CLI.

| Command | Purpose |
| --- | --- |
| `make pulumi-workbench cmd=app` | Run the built image |
| `make pulumi-workbench cmd=app-dev` | Run from source with hot reload |
| `make pulumi-workbench cmd=fixtures-up` | Populate sample projects and update history |
| `make pulumi-workbench cmd=psql` | Open a database shell |
| `make pulumi-workbench cmd=app-stop` | Stop stray processes and containers |
| `make pulumi-workbench cmd=reset` | Delete all workbench data |

Open `http://localhost:5173` and sign in as `admin`, `developer`, or `viewer`. The [workbench guide](workbench/pulumi/README.md) lists the remaining commands.

### Repository layout

| Path | Contents |
| --- | --- |
| `modules/app` | The Quarkus application |
| `modules/pulumi-api`, `modules/tofu-api`, `modules/console-api` | The Pulumi, HCP Terraform-compatible, and console HTTP APIs |
| `modules/persistence` | Entities and Flyway migrations |
| `modules/vcs` | GitHub integration |
| `modules/web` | The web console |
| `modules/pulumi-cli-smoke` | Real-CLI smoke and Pulumi fault tests |
| `actions/terraform` | GitHub Action for Terraform and OpenTofu plans, applies, sandboxes, and drift checks |
| `tools/pulumi` | Protocol extraction, the session recorder, and the integrity verifier |
| `api-snapshots` | Captured Pulumi wire evidence |
| `workbench` | The local application and soak environments |
| `deploy`, `examples` | AWS templates, the Compose file, and the Helm chart |
| `design` | Design reference |
| `site` | The website and user documentation |

Third-party attributions and trademark notices are in [NOTICE](NOTICE).

## License

statedb is open-source software under the [GNU Affero General Public License v3.0 only](LICENSE), identified as `AGPL-3.0-only`.

If you operate a modified version over a network, the AGPL requires you to offer its corresponding source to network users. The complete source for the official statedb service is available in the [state-db/statedb repository](https://github.com/state-db/statedb).

## Contributing

Contributions are welcome. Pull requests require the applicable [individual](CLA.md) or [corporate](CCLA.md) contributor agreement. See [CONTRIBUTING.md](CONTRIBUTING.md) for the acceptance workflow.
