---
title: Pulumi quickstart
description: Evaluate statedb locally with Docker Compose or connect an existing host from the Pulumi CLI.
---

For local evaluation, use Docker Compose and a Pulumi project. You need Docker
and the Pulumi CLI.

If you already have a running HTTPS deployment, jump to
[Connect the CLI](#connect-the-cli). For Terraform or OpenTofu workspaces, use
the [Terraform and OpenTofu quickstart](/docs/terraform/) instead.

## Start statedb and PostgreSQL

Download the evaluation Compose file and start it:

```sh
curl -O https://raw.githubusercontent.com/state-db/statedb/main/examples/compose.yml
docker compose -f compose.yml up
```

statedb creates its database schema on first boot and creates an initial
organization named `acme`.

Sign in at `http://localhost:8080` with any username and password `statedb`.

:::caution
The Compose file is for local evaluation on your machine only. It exposes
loopback HTTP (`http://localhost:8080`), hard-codes a password and session
secret, and sets `STATEDB_LOCAL_GLASS_ALLOW_REMOTE=true` for Docker port
forwarding. For shared deployments, [choose an installation](/docs/install/)
with HTTPS and an OpenID Connect provider.
:::

## Connect the CLI

In your Pulumi project, in another terminal, log in to statedb. Keep the
`/pulumi` path suffix, where the Pulumi HTTP protocol is mounted.

Against the local Docker Compose evaluation stack:

```sh
pulumi login http://localhost:8080/pulumi
```

Or against an existing HTTPS deployment:

```sh
pulumi login https://statedb.example.com/pulumi
```

Approve the sign-in request in your browser so the CLI receives a personal
token. Then initialize an unused stack name in your organization (for example,
`acme/dev`) and run a preview:

```sh
pulumi stack init acme/dev
pulumi preview
```

## Inspect the run in the console

Open **Stacks → `<project>` → dev → Runs** in the console and select the
preview you just ran.

A `pulumi preview` records engine events and shows expected resource changes
without modifying the stack's checkpoint. Run `pulumi up` to create the
checkpoint and populate the **Resources** and **Outputs** tabs:

```sh
pulumi up
```

## Stop the local evaluation stack

```sh
docker compose -f compose.yml down
```

`down` stops both containers and retains the PostgreSQL volume for the next
`up`. Pass `-v` to remove the database volume as well.

## Next steps

- [Migrate Pulumi stacks](/docs/migration/) — move existing checkpoints into or
  out of statedb.
- [Use the console](/docs/management/) — explore resource relationships, state
  history, locks, compaction, and organization settings.
- [Choose an installation](/docs/install/) — deploy statedb behind HTTPS with
  OpenID Connect.
