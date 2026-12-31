---
title: Kubernetes
description: Install statedb on Kubernetes with the Helm chart.
---

The Helm chart deploys statedb as a stateless `Deployment` against a PostgreSQL
database you already run or provision through your cloud provider.

## Install

Install the chart from a checkout of the release tag you want to deploy
(Terraform and OpenTofu require statedb 0.3.0 or later):

```sh
git clone --branch v{{version}} https://github.com/state-db/statedb
cd statedb
helm install statedb examples/helm/statedb \
  --set database.jdbcUrl=jdbc:postgresql://postgres:5432/statedb \
  --set database.user=statedb \
  --set database.existingSecret=statedb-db \
  --set bootstrap.orgName=acme
```

Store the PostgreSQL password in a Kubernetes `Secret` referenced by
`database.existingSecret` (`database.password` is available for quick cluster
tests, though it records the password in Helm release values).

## Session encryption

Console sessions use a shared key across all replicas and upgrades. By default,
the chart generates a session secret on first install and preserves it across
upgrades. To supply your own key, place it in a `Secret` and set
`sessionExistingSecret`.

## First sign-in

On first install, the chart creates a recovery password in the
`statedb-statedb-break-glass` `Secret`. Read the password and use
`kubectl port-forward` (or your TLS Ingress) to complete initial console setup:

```sh
kubectl get secret statedb-statedb-break-glass \
  -o jsonpath='{.data.password}' | base64 -d
kubectl port-forward svc/statedb-statedb 8080:8080
```

Sign in at `http://localhost:8080`, add an OpenID Connect provider under
**Manage → Providers**, and enable it. Enabling an OIDC provider automatically
turns off recovery sign-in.

Note that `breakGlass.allowRemote` defaults to `true` so recovery sign-in works
through the `Service` or `Ingress` before OIDC is configured. Set
`breakGlass.allowRemote=false` to restrict recovery login to loopback,
`breakGlass.existingSecret` (`password-hash` key by default, or
`breakGlass.existingSecretPasswordHashKey`) when rendering manifests offline
with `helm template` or Argo CD, or `breakGlass.enabled=false` to disable
recovery sign-in altogether.

## Identity provider

You can also seed an OpenID Connect provider directly from Helm values:

```sh
helm upgrade statedb examples/helm/statedb \
  --reuse-values \
  --set oidc.name=okta \
  --set oidc.issuer=https://example.okta.com \
  --set oidc.clientId=0oa1example \
  --set oidc.existingSecret=statedb-oidc \
  --set oidc.adminSubjects='https://example.okta.com:00u1example'
```

Environment-seeded providers are re-enabled on every pod start and appear
read-only in the console (keeping recovery sign-in off across restarts).
`oidc.adminSubjects` takes comma-separated `<issuer>:<subject>` pairs for site
administrators.

## Other settings

Pass `extraEnv` or `extraEnvFrom` for container environment variables not
exposed as top-level chart values, such as `STATEDB_REPORTS_PUBLIC_BASE_URL` or
`QUARKUS_HTTP_LIMITS_MAX_BODY_SIZE`.

## Ingress

Enable one TLS Ingress for the entire hostname. A single origin on port `8080`
serves the web console, Pulumi (`/pulumi/api/*`), and all Terraform and OpenTofu
paths (`/.well-known/terraform.json`, token login, `/tfe/api/v2/*`, `/api/v2/*`,
and `/tfe/uploads/*`), so no path splitting is required:

```sh
--set ingress.enabled=true \
--set ingress.host=statedb.example.com \
--set ingress.tls.enabled=true \
--set ingress.tls.secretName=statedb-tls
```

The chart's Ingress exposes port `8080` only, keeping management port `9000`
(health and Prometheus metrics) private to the cluster network.

## Upgrades

```sh
helm upgrade statedb examples/helm/statedb --reuse-values
```

Pods run pending Flyway migrations under a PostgreSQL lock before reporting
ready; raise `startupProbe.failureThreshold` if your database has slow cold
starts. Stopping pods wait `shutdownDelaySeconds` (`10` by default) for endpoint
removal and use the remainder of `terminationGracePeriodSeconds` (`45` by
default; keep above `shutdownDelaySeconds + 30`) to finish in-flight writes.

## Common values

| Value | Default | Meaning |
| --- | --- | --- |
| `replicaCount` | `2` | Replica pods behind the `Service` |
| `database.jdbcUrl` | none | PostgreSQL JDBC URL (required) |
| `database.existingSecret` | none | `Secret` holding the database password |
| `sessionExistingSecret` | none | `Secret` holding a user-managed session encryption key |
| `bootstrap.orgName` | none | Initial organization created on first boot |
| `oidc.name` | none | Seeds an OIDC provider when set |
| `breakGlass.enabled` | `true` | Enables initial recovery login until OIDC is active |
| `breakGlass.existingSecret` | none | `Secret` holding a bcrypt password hash |
| `breakGlass.existingSecretPasswordHashKey` | `password-hash` | Key inside `breakGlass.existingSecret` |
| `breakGlass.allowRemote` | `true` | Allows recovery login through the cluster `Service` and `Ingress` |
| `extraEnv`, `extraEnvFrom` | `[]` | Extra container environment entries |
| `ingress.enabled` | `false` | Creates an `Ingress` routing the hostname to port `8080` |

See [`values.yaml`](https://github.com/state-db/statedb/blob/main/examples/helm/statedb/values.yaml)
for all chart options, [Self-managed installation](/docs/deployment/) for
database setup, and [Operate statedb](/docs/operations/) for backups and
monitoring.
