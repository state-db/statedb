---
title: Self-managed installation
description: Install and configure statedb on your own container platform or virtual machine.
---

statedb runs as one stateless service against one PostgreSQL database. Route the
entire HTTPS origin to port `8080` — covering the web console, Pulumi API,
Terraform and OpenTofu service discovery (`/.well-known/terraform.json`), CLI
token login, `/tfe/api/v2/*`, `/api/v2/*`, and `/tfe/uploads/*` — and keep port
`9000` (health and metrics) on your private network.

## Get the image

Releases are published to the GitHub Container Registry for `linux/amd64` and
`linux/arm64`:

```sh
docker pull ghcr.io/state-db/statedb:{{version}}
```

| Tag | Meaning |
| --- | --- |
| `X.Y.Z` | Immutable release tag (never repointed) |
| `X.Y` | Latest patch of that minor series |
| `latest` | Latest published release |

Pin a specific release in production rather than `latest` (Terraform and
OpenTofu require statedb 0.3.0 or later). For an immutable digest reference,
inspect the release tag with `docker buildx imagetools inspect` and pin
`ghcr.io/state-db/statedb:{{version}}@sha256:...`. Each
[GitHub Release](https://github.com/state-db/statedb/releases) lists its changes
and attaches SBOM artifacts.

### Verify the image

Each platform image carries signed build provenance and CycloneDX SBOM
attestations. Verify them with the [GitHub CLI](https://cli.github.com/) and
`jq`:

```sh
digest=$(docker buildx imagetools inspect ghcr.io/state-db/statedb:{{version}} \
  --format '{{json .Manifest}}' |
  jq -r '.manifests[] | select(.platform.architecture == "amd64") | .digest')

gh attestation verify "oci://ghcr.io/state-db/statedb@$digest" \
  --repo state-db/statedb \
  --signer-workflow state-db/statedb/.github/workflows/native.yml
```

Substitute `arm64` on ARM hosts, and pass
`--predicate-type https://cyclonedx.org/bom` to verify the SBOM attestation.

## Prepare the database

Use PostgreSQL 14 or newer built with LZ4 support. Official PostgreSQL container
images and major managed PostgreSQL services include LZ4; statedb checks for LZ4
at startup before running migrations and exits with a clear error if it is
absent.

Create a dedicated database and login role (superuser privileges are not
needed):

```sql
CREATE ROLE statedb LOGIN PASSWORD 'replace-this-password';
GRANT CONNECT ON DATABASE statedb TO statedb;
GRANT USAGE, CREATE ON SCHEMA public TO statedb;
```

Flyway creates all schema objects under that role so future startup migrations
can alter them cleanly.

## Configure the service

Configure PostgreSQL connectivity and the shared session secret:

| Variable | Meaning |
| --- | --- |
| `STATEDB_JDBC_URL` | JDBC URL, such as `jdbc:postgresql://db:5432/statedb` |
| `STATEDB_DB_AUTHENTICATION` | `password` (default) or `aws-iam` for RDS IAM authentication |
| `STATEDB_DB_USER` | PostgreSQL login role |
| `STATEDB_DB_PASSWORD` | PostgreSQL password (required when authentication is `password`) |
| `STATEDB_DB_HOST` | RDS endpoint (required for `aws-iam`) |
| `STATEDB_DB_PORT` | RDS port for IAM token signing (`5432` by default) |
| `STATEDB_DB_REGION` | AWS Region (required for `aws-iam`) |
| `STATEDB_SESSION_ENCRYPTION_SECRET` | Shared secret (at least 32 random bytes) encrypting console session cookies across all replicas |

Optionally seed the initial organization on first boot with
`STATEDB_BOOTSTRAP_ORG_NAME` and `STATEDB_BOOTSTRAP_ORG_DISPLAY_NAME` (ignored
once the organization exists).

### AWS IAM database authentication

With `STATEDB_DB_AUTHENTICATION=aws-iam`, statedb obtains credentials from the
ECS task-role endpoint and mints short-lived RDS authentication tokens when the
pool opens connections. Grant `rds-db:connect` to the task role for the database
resource and PostgreSQL user; do not place static AWS access keys in the
container. The [AWS CloudFormation](/docs/install/aws/) template wires this up
automatically.

### First identity provider

Seed an initial OpenID Connect provider from environment variables if you prefer
not to use initial recovery sign-in:

| Variable | Meaning |
| --- | --- |
| `STATEDB_OIDC_BOOTSTRAP_NAME` | Short provider identifier |
| `STATEDB_OIDC_BOOTSTRAP_ISSUER` | OpenID Connect issuer URL |
| `STATEDB_OIDC_BOOTSTRAP_CLIENT_ID` | OAuth client ID |
| `STATEDB_OIDC_BOOTSTRAP_CLIENT_SECRET` | OAuth client secret |
| `STATEDB_OIDC_DEFAULT_PROVIDER` | Provider used by the default sign-in button |
| `STATEDB_ADMIN_SUBJECTS` | Comma-separated `<issuer>:<subject>` pairs granted site administrator access |

Setting `STATEDB_OIDC_BOOTSTRAP_NAME` makes the issuer, client ID, and client
secret required at startup. Environment-seeded providers are re-applied on every
boot and appear read-only in the console; additional providers added under
**Manage → Providers** are stored in PostgreSQL.

## Recovery access

Local recovery login is disabled unless `STATEDB_LOCAL_GLASS_PASSWORD_HASH` is
set. It accepts loopback TCP connections only by default, and disables itself
whenever any enabled OIDC provider exists (including ending active recovery
sessions once OIDC is re-enabled).

:::caution
`STATEDB_LOCAL_GLASS_ALLOW_REMOTE=true` lifts the loopback restriction. Use it
only in an isolated local evaluation setup, never in production.
:::

## Health checks and traffic

| Purpose | Port | Path |
| --- | --- | --- |
| User and CLI traffic | `8080` | Entire HTTPS origin (`/*`: console, `/pulumi/api/*`, `/.well-known/terraform.json`, `/tfe/*`, `/api/*`) |
| Readiness | `9000` | `/q/health/ready` |
| Liveness | `9000` | `/q/health/live` |
| Liveness (public fallback when `9000` is unreachable by the load balancer) | `8080` | `/health/live` |

Prefer `/q/health/live` on port `9000` when your platform can target it, and
configure at least 600 seconds of initial startup grace so cold databases or
startup migrations can finish before liveness checks begin.

## Next steps

- Connect your CLI:
  [Pulumi quickstart](/docs/quickstart/#connect-the-cli) or
  [Terraform and OpenTofu quickstart](/docs/terraform/#connect-a-configuration).
- Configure roles and CI tokens in
  [Authentication and access](/docs/authentication/).
- Review backups, upgrades, and recovery in
  [Operate statedb](/docs/operations/).

## Source code and license

statedb is licensed under `AGPL-3.0-only`. See
[License and notices](/docs/license/) for license terms and attributions.
