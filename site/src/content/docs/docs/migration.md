---
title: Migrate stacks
description: Move Pulumi stack state into statedb, and back out again.
---

statedb stores state in the CLI's own checkpoint format, so migration in either
direction uses `pulumi stack export` and `pulumi stack import`, with no
conversion step or statedb-specific tooling.

Migrate one stack at a time; you do not have to move everything at once.

:::tip[Coming from Pulumi Cloud?]
Pulumi Cloud keeps the keys for its secrets, so its stacks need a decrypt and
re-encrypt step that the commands below do not cover.
[Migrate from Pulumi Cloud](/docs/migrate-from-pulumi-cloud/) explains the
script that moves a whole repository, including config secrets.
:::

## Before you start

- Back up the source backend.
- Note the stack's current secrets provider.
- Keep the source backend available until you have verified the imported stack.
- Pick a window with no active updates on the stack.

## Moving a stack in

Export from wherever the stack lives today:

```sh
pulumi stack select my-stack
pulumi stack export --file my-stack.checkpoint.json
```

Then create the destination stack on statedb and import into it:

```sh
pulumi login https://statedb.example.com/pulumi
pulumi stack init my-stack
pulumi stack import --file my-stack.checkpoint.json
```

The checkpoint omits repository tags. Run `stack init` from the project's Git
checkout so Pulumi can detect the repository. If `pulumi stack tag ls` shows
only a folder or no repository, set the tags on the destination stack.
Set `vcs:kind` to the Git host, such as `bitbucket.org`, `gitlab.com`, or
`github.com`. This example links the project to the `infra/network` folder
in `acme/platform` on Bitbucket.

```sh
pulumi stack tag set vcs:kind bitbucket.org
pulumi stack tag set vcs:owner acme
pulumi stack tag set vcs:repo platform
pulumi stack tag set vcs:root infra/network
```

Omit `vcs:root` for a project at the repository root. The console uses the
newest repository information across the stacks you can see in the project.
If the latest applied version lacks repository information, the console uses
the stack tags. Previews do not affect repository grouping.

Finally, confirm the result:

```sh
pulumi preview
```

A clean preview with no unexpected changes is the signal that the migration
worked. Anything else needs investigation before you delete the source copy.

## Secrets

Passphrase and external KMS providers travel with the checkpoint and need no
attention. A backend-managed secrets provider is the case that requires work,
since the old backend's key does not come with the file. For Pulumi Cloud, use
the [migration script](/docs/migrate-from-pulumi-cloud/).

Use `pulumi stack change-secrets-provider` when the destination cannot use the
current provider, and test decryption on the imported stack before removing the
source. Secrets can fail without any visible error, so verify them explicitly; a clean
preview does not cover them.

## Moving a stack out

Use the same two commands in the other direction:

```sh
pulumi stack export --file my-stack.checkpoint.json
pulumi login s3://your-bucket
pulumi stack init my-stack
pulumi stack import --file my-stack.checkpoint.json
pulumi preview
```

On the way in, state-db validates a checkpoint before it replaces stored state.
