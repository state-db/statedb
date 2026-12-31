---
title: Migrate Pulumi stacks
description: Move Pulumi checkpoints into and out of statedb with pulumi stack export and pulumi stack import.
---

statedb stores Pulumi deployments in the CLI's native checkpoint format. Moving
a stack in or out uses `pulumi stack export` and `pulumi stack import` with no
conversion step.

Migrate one stack at a time so you can verify each stack before retiring its
source copy. For moving Terraform or OpenTofu local state into statedb, see
[Move local state](/docs/terraform/workspaces/#move-local-state).

:::tip[Coming from Pulumi Cloud?]
Pulumi Cloud keeps the keys for its secrets, so its stacks need a decrypt and
re-encrypt step that the commands below do not cover.
[Migrate from Pulumi Cloud](/docs/migrate-from-pulumi-cloud/) explains the
script that moves a whole repository, including config secrets.
:::

## Before you start

- Back up the source backend.
- Check which secrets provider the stack currently uses.
- Pick a quiet window with no active updates on the stack.
- Keep the source backend untouched until you verify both decryption and
  `pulumi preview` on the destination.

## Secrets providers

Passphrase and cloud KMS secrets providers encrypt on the client; their
configuration and ciphertexts travel inside the exported checkpoint JSON.

Backend-managed secrets providers — including Pulumi Cloud's default secrets
provider and statedb's `service` secrets provider — encrypt with keys held by
that backend. Those keys do not travel with an exported checkpoint file. Before
exporting a stack whose destination cannot reach the source backend's key,
switch the stack to a portable secrets provider (such as a cloud KMS key or
passphrase):

```sh
pulumi stack change-secrets-provider <portable-provider>
```

## Moving a stack into statedb

1. Select the stack on your current backend (switching its secrets provider
   first if it uses a backend-managed key) and export its checkpoint:

   ```sh
   pulumi stack select my-stack
   pulumi stack export --file my-stack.checkpoint.json
   ```

2. Log in to statedb, create the destination stack in your organization, and
   import the checkpoint:

   ```sh
   pulumi login https://statedb.example.com/pulumi
   pulumi stack init acme/my-stack
   pulumi stack import --file my-stack.checkpoint.json
   ```

   statedb validates the checkpoint before replacing stored state. The
   checkpoint omits repository tags; see
   [Repository grouping](#repository-grouping) if the project does not appear
   under its repository.

3. Verify both secret decryption and a clean preview before retiring the source
   stack:

   ```sh
   pulumi stack output --show-secrets
   pulumi preview
   ```

   Check secrets explicitly: a clean `pulumi preview` alone does not confirm
   that every secret value decrypts on the destination.

### Repository grouping

Run `pulumi stack init` from the project's Git checkout so Pulumi can detect the
repository. If `pulumi stack tag ls` shows only a folder or no repository, set
the tags on the destination stack. Set `vcs:kind` to the Git host, such as
`bitbucket.org`, `gitlab.com`, or `github.com`. This example links the project
to the `infra/network` folder in `acme/platform` on Bitbucket:

```sh
pulumi stack tag set vcs:kind bitbucket.org
pulumi stack tag set vcs:owner acme
pulumi stack tag set vcs:repo platform
pulumi stack tag set vcs:root infra/network
```

Omit `vcs:root` for a project at the repository root. The console uses the
newest repository information across the stacks you can see in the project. If
the latest applied version lacks repository information, the console uses the
stack tags. Previews do not affect repository grouping.

## Moving a stack out of statedb

1. Select `acme/my-stack` on statedb. If the stack uses statedb's `service`
   secrets provider, switch to a portable secrets provider with
   `pulumi stack change-secrets-provider` before exporting:

   ```sh
   pulumi stack select acme/my-stack
   pulumi stack export --file my-stack.checkpoint.json
   ```

2. Log in to the destination backend, create the stack, import the checkpoint,
   and verify both secret decryption and `pulumi preview`:

   ```sh
   pulumi login s3://your-bucket
   pulumi stack init my-stack
   pulumi stack import --file my-stack.checkpoint.json
   pulumi stack output --show-secrets
   pulumi preview
   ```

Retire the statedb stack only after both checks pass on the destination.
