---
title: Choose an installation
description: Compare the ways to deploy statedb and what every installation needs for Pulumi, Terraform, and OpenTofu.
---

statedb runs as a single stateless container service backed by one PostgreSQL
database. Every production installation shares that architecture, with no
separate web tier, message queue, or object store.

## Available paths

| Path | Status | Best for |
| --- | --- | --- |
| [Local Pulumi evaluation (Docker Compose)](/docs/quickstart/) | Available | Trying statedb with Pulumi on `http://localhost:8080` (loopback HTTP; Terraform and OpenTofu require trusted HTTPS) |
| [Kubernetes](/docs/install/kubernetes/) | Available | Existing Kubernetes clusters via the Helm chart |
| [Self-managed](/docs/deployment/) | Available | Any container platform or virtual machine |
| [AWS CloudFormation](/docs/install/aws/) | Available | Managed AWS deployment on ECS Fargate and RDS PostgreSQL |
| [Google Cloud](/docs/install/gcp/) | No packaged installer | GKE via the Helm chart or Cloud Run via the self-managed guide |
| [Microsoft Azure](/docs/install/azure/) | No packaged installer | AKS via the Helm chart or Container Apps via the self-managed guide |

## What every installation needs

- **PostgreSQL 14 or newer, built with LZ4.** Official PostgreSQL images and
  major managed PostgreSQL services include LZ4; statedb checks for it before
  running migrations.
- **One or more stateless statedb replicas** connected to that database.
  Terraform and OpenTofu require statedb 0.3.0 or later.
- **Trusted HTTPS routed to port `8080` across the entire origin.** One origin
  serves the console (`/console/*`, `/api/*`), Pulumi (`/pulumi/api/*`), and
  Terraform or OpenTofu service discovery (`/.well-known/terraform.json`), token
  login, `/tfe/api/v2/*`, `/api/v2/*`, and `/tfe/uploads/*`.
- **Port `9000` kept on the private network** for readiness, liveness, and
  Prometheus metrics.
- **A shared `STATEDB_SESSION_ENCRYPTION_SECRET`** across all replicas so
  encrypted browser sessions work on every pod.
- **An OpenID Connect provider** for human sign-in (local recovery access is for
  identity-provider outages only).

## After it starts

1. Open the console URL reported by your deployment.
2. Configure and enable an OpenID Connect provider under **Manage → Providers**
   before inviting users; see
   [Authentication and access](/docs/authentication/).
3. Connect your CLI:
   - **Pulumi**: follow
     [Connect the CLI in the Pulumi quickstart](/docs/quickstart/#connect-the-cli)
     (`pulumi login https://statedb.example.com/pulumi`).
   - **Terraform or OpenTofu**: follow
     [Connect a configuration in the Terraform and OpenTofu quickstart](/docs/terraform/#connect-a-configuration)
     (`terraform login statedb.example.com` or `tofu login statedb.example.com`).
