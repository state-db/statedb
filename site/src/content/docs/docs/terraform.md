---
title: Terraform and OpenTofu
description: Store Terraform and OpenTofu state in statedb with the cloud block.
---

statedb stores Terraform and OpenTofu state beside Pulumi stacks. Workspaces
belong to the same organizations, use the same tokens and access rules.

Plans and applies run on your machine or in CI. statedb stores state.

## Connect a configuration

1. Run `terraform login statedb.example.com` or `tofu login statedb.example.com`.
   The CLI opens the console's tokens page; create a token there and paste it
   at the prompt. Skip to step 3.
2. In CI, or without `login`, export a token for the statedb host instead: a
   service account token for CI, or one from the console's tokens page. Replace
   dots in the host name with `_` and dashes with `__`:

   ```sh
   export TF_TOKEN_statedb_example_com=<token>
   ```

   A host with a port, such as `statedb.example.com:8443`, has no such
   variable. Put the token in a `credentials` block in `~/.terraformrc`, or
   `~/.tofurc` for OpenTofu:

   ```hcl
   credentials "statedb.example.com:8443" {
     token = "<token>"
   }
   ```

3. Add a `cloud` block with your statedb host and organization:

   ```hcl
   terraform {
     cloud {
       hostname     = "statedb.example.com"
       organization = "acme"

       workspaces {
         name = "network-prod"
       }
     }
   }
   ```

4. Run `terraform init` or `tofu init`. statedb creates the workspace on first
   use. To move existing local state, run `init` in the directory that holds it
   and accept the migration prompt.

The `backend "remote"` block works too, with the same hostname, organization,
and workspace settings. With `workspaces { prefix = "app-" }` and no matching
workspace yet, `init` reports `No existing workspaces`; run
`terraform workspace new <name>`, then `init` again.

## Supported commands

| Command | Behavior |
| --- | --- |
| `init`, `plan`, `apply`, `destroy`, `refresh` | Run locally; statedb locks the workspace and stores each new state |
| `output`, `terraform_remote_state` | Read outputs; sensitive values need read access to secrets |
| `state list`, `show`, `pull`, `push`, `mv`, `rm` | Read and write state |
| `force-unlock <org>/<workspace>` | Release your own stuck lock; a site administrator releases another user's lock from the console's Locks page |
| `workspace list`, `select`, `new`, `delete` | With `workspaces { prefix = ... }` on the `remote` backend, or `TF_WORKSPACE` |

## Access

Workspaces follow the same roles and grants as Pulumi stacks, and a service
token's stack scope applies to them by workspace name. Downloading state
requires permission to read secrets, because Terraform state holds secret values
in plaintext.

## Encrypted state

OpenTofu [state encryption](https://opentofu.org/docs/language/state/encryption/)
works with both backends. state-db stores the encrypted state unchanged, and
`tofu` decrypts it when it reads state or outputs.

The CLI also sends state-db plaintext renderings of the outputs and, with the
`cloud` backend, of every resource. state-db keeps them with all sensitive
values removed. Values that the configuration or provider does not mark sensitive are stored as
sent.

## Limits

- On a host with a port, the page `terraform login` opens leaves out the port.
  Open the console's Tokens page yourself and paste the token.
- Workspace tags, including `workspaces { tags = [...] }`, are not supported.
- Remote execution, run triggers, variables, and policy checks are not
  available.
- The `http` backend is not implemented.
- A single state file can be up to the server's request body limit, 10 MB by
  default. Raise `QUARKUS_HTTP_LIMITS_MAX_BODY_SIZE` for larger states.
