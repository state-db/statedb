---
title: The tfe provider
description: Manage statedb Terraform projects and workspaces and read workspace outputs with the HashiCorp tfe provider.
---

The [`tfe` provider](https://registry.terraform.io/providers/hashicorp/tfe/latest)
manages Terraform projects and workspaces and reads workspace outputs through
statedb's HCP Terraform-compatible API.

## Prerequisites

- Terraform and OpenTofu require statedb 0.3.0 or later.
- Version `0.84.0` of `hashicorp/tfe` is tested in the CLI smoke suite.
- Configure `hostname` on the provider and supply a statedb token via
  `terraform login`, `tofu login`, or `TF_TOKEN_<host>`. Because `go-tfe` calls
  `/api/v2/*` directly after service discovery, statedb aliases `/api/v2/*` to
  `/tfe/api/v2/*`.

## Example configuration

```hcl
provider "tfe" {
  hostname     = "statedb.example.com"
  organization = "acme"
}

resource "tfe_project" "apps" {
  name = "apps"
}

resource "tfe_workspace" "api" {
  name       = "api"
  project_id = tfe_project.apps.id
}

data "tfe_outputs" "network" {
  workspace = "network"
}
```

## Supported resources and data sources

| Resource or data source | Support and constraints |
| --- | --- |
| `tfe_outputs` | Reads the workspace's current outputs. While evaluating, the provider fetches every sensitive output by ID, so the caller needs permission to read secrets whenever the workspace has any sensitive output — even when reading `nonsensitive_values` only. |
| `tfe_workspace` | Supports `name`, `project_id`, and `force_delete`. Leave remote-execution settings at their schema defaults; non-default values such as `description`, `vcs_repo`, `execution_mode`, `auto_apply`, `agent_pool_id`, `tag_names`, or `tags`, as well as renaming `name`, are refused with `422`. `terraform_version` is accepted on write and reads back as `latest`, so leave it unset to avoid plan drift. |
| `tfe_project` | Supports `name`. `description`, `auto_destroy_activity_duration`, and `tags` are refused with `422`. |
| `tfe_workspace_ids` | Looks up workspaces by `names`, including `*` wildcards. `tag_names` and `tag_filters.include` are refused with `422`; `exclude_tags` and `tag_filters.exclude` exclude nothing. |
| `tfe_organization` (data source) | Reads `name`, `external_id`, and `default_project_id` (empty until the default project exists or when it is outside the caller's visible projects). Creating, updating, or deleting organizations through the API is refused with `422`. |

## Execution defaults, outputs routes, and rejected features

Every workspace reports local execution and global remote state (`true`),
because cross-workspace state reads are governed by statedb roles and grants
rather than a remote-state consumer list.

The API also serves:

- `GET /state-versions/{id}/outputs` and
  `GET /workspaces/{id}/current-state-version-outputs`, which return sensitive
  output values as `null`.
- `GET /state-version-outputs/{id}`, which returns the output value to callers
  with secret-read permission for readable state (for OpenTofu client-side
  encrypted state, sensitive output values are stored as `null` in the redacted
  rendering and can only be decrypted locally by `tofu` with the encryption
  key).

Routes for features statedb does not model — remote runs, variables and variable
sets, configuration versions, VCS OAuth clients, agent pools, policy sets and
checks, run tasks, teams, SSH keys, and private registry modules or providers —
return `422` naming the unsupported feature rather than `404`, so the provider
never misinterprets an unsupported endpoint as a deleted resource.
