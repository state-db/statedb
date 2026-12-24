---
title: Projects and workspaces
description: Organize Terraform and OpenTofu workspaces in projects, group them by repository in the console, and migrate existing local state.
---

Each Terraform or OpenTofu workspace belongs to one organization and one
project. Workspace names are unique across all Terraform projects in an
organization, because the CLIs address a workspace by organization and name.

## Projects

A workspace created without a `project` setting goes into the organization's
default project, named `default`, or `default-terraform` if a Pulumi project is
named `default`. Setting `project` in the `cloud` block creates that project
during `init` if it does not exist:

```hcl
terraform {
  cloud {
    hostname     = "statedb.example.com"
    organization = "acme"

    workspaces {
      name    = "network-prod"
      project = "network" # optional; defaults to "default"
    }
  }
}
```

A workspace's **Settings** tab in the console shows the ready-to-copy `cloud`
block for that workspace.

Terraform projects are separate from Pulumi projects. A project name is unique
in an organization, so a Pulumi project and a Terraform project need different
names. The console serves a workspace at
`/console/<org>/-/workspaces/<name>` and manages the organization's projects at
`/console/<org>/-/projects`.

From `/console/<org>/-/projects` or through the HCP Terraform projects API, you
can create a project, rename a project, or delete a project once it holds no
workspaces. The default project can be renamed, and cannot be deleted.

### Moving a workspace

Move a workspace between projects from **Terraform projects** in the sidebar
(`/console/<org>/-/projects`) or by sending `PATCH` to the workspace API route
with a new `project` relationship. Moving a workspace requires permission to
rename stacks. Its workspace ID, state, history, grants, and
`/console/<org>/-/workspaces/<name>` address stay the same.

### Repository grouping

The console's home page groups workspaces by the repository and directory that
hold their configuration. The [GitHub Action](/docs/terraform/ci/) records both
on each apply. To set or clear them manually, open the workspace's **Settings**
tab and edit **Repository**. Workspaces with no repository are listed by project
under **Not linked to a repository**.

## Move local state

To move an existing local `terraform.tfstate` into statedb:

1. Check prerequisites: Terraform and OpenTofu require statedb 0.3.0 or later,
   and your statedb host must serve trusted HTTPS.
2. Copy your local `terraform.tfstate` to a backup outside the working
   directory.
3. Pause local and CI state writes for the configuration.
4. Sign in with `terraform login <hostname>` or `tofu login <hostname>` (see the
   [Terraform and OpenTofu quickstart](/docs/terraform/)).
5. Add the `cloud` block naming your statedb `hostname`, `organization`, and
   `workspaces` block.
6. Run `terraform init` or `tofu init` in the directory that holds your local
   state, and answer `yes` at the migration prompt to upload the state.
7. Run `terraform plan` or `tofu plan` and confirm that no unexpected changes
   appear before retiring the local state file.

For moving Pulumi checkpoints in or out, see
[Migrate Pulumi stacks](/docs/migration/).

## The `remote` backend and workspace prefixes

The `backend "remote"` block works against the same API with the same
`hostname`, `organization`, and `workspaces` settings:

```hcl
terraform {
  backend "remote" {
    hostname     = "statedb.example.com"
    organization = "acme"

    workspaces {
      prefix = "app-"
    }
  }
}
```

When you use `workspaces { prefix = "app-" }` and no matching workspace exists
yet, the first `init` reports `No existing workspaces`. Create one with
`terraform workspace new <name>` (or `tofu workspace new <name>`), then run
`init` again.
