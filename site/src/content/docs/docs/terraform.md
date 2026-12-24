---
title: Terraform and OpenTofu quickstart
description: Connect Terraform or OpenTofu to statedb over HTTPS, write a first state version, and inspect it in the console.
---

statedb stores Terraform and OpenTofu state beside Pulumi stacks through the
`cloud` block. Workspaces belong to the same organizations, use the same tokens
and access rules, and appear in the same console.

Plans and applies run on your machine or in CI. statedb never runs Terraform or
OpenTofu and never receives your cloud credentials.

## Prerequisites

- Terraform and OpenTofu support is in beta and requires statedb 0.3.0 or later.
- Use a statedb host with trusted HTTPS and an organization where your account
  can create a workspace. If you need a deployment first, see
  [Choose an installation](/docs/install/).
- Install the Terraform or OpenTofu CLI, and use one CLI throughout this guide.
- Start in an empty directory. Replace `statedb.example.com` and `acme` with
  your hostname and organization, and pick an unused workspace name.

## Connect a configuration

### Sign in

For Terraform:

```sh
terraform login statedb.example.com
```

For OpenTofu:

```sh
tofu login statedb.example.com
```

The CLI opens the console's **Tokens** page. Choose **Create CLI token** and
paste the token into the terminal.

On a host with a custom port, `login` leaves out the port when it opens your
browser; open **Tokens** yourself and follow
[Hosts with a custom port](/docs/authentication/#hosts-with-a-custom-port). For
unattended CI runs, export a `TF_TOKEN_*` service token instead; see
[Sign in from the CLI](/docs/authentication/#sign-in-from-the-cli).

### Save as `main.tf`

Both CLIs use the `cloud` block and the built-in `terraform_data` resource:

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

resource "terraform_data" "network" {
  input = "dev"
}
```

### Initialize and plan

For Terraform:

```sh
terraform init
terraform plan
```

For OpenTofu:

```sh
tofu init
tofu plan
```

`init` discovers the API over HTTPS and creates `network-dev` in the
organization's default project. `plan` runs locally and reports `1 to add`. A
local plan alone does not create a plan entry in statedb; plans appear in the
console when [CI uploads them](/docs/terraform/ci/).

### Write the first state version

Apply the configuration and confirm creation of the single built-in resource.

For Terraform:

```sh
terraform apply
```

For OpenTofu:

```sh
tofu apply
```

Open **Stacks → network-dev → State history** in the console and inspect `State v1`.
The row shows the state serial, the CLI version that wrote it, who ran the
apply, and the resource count.

## Where to go next

- <span id="projects">[Projects and workspaces](/docs/terraform/workspaces/)</span>
  — project organization, repository grouping, `backend "remote"` prefixes, and
  [moving existing local state](/docs/terraform/workspaces/#move-local-state).
- <span id="state-history-and-rollback">[State and recovery](/docs/terraform/state/)</span>
  — <span id="access">[access rules](/docs/terraform/state/#access)</span>,
  workspace locks,
  <span id="encrypted-state">[OpenTofu encrypted state](/docs/terraform/state/#encrypted-state)</span>,
  masked downloads, and version restore.
- <span id="cicd-with-github-actions">[GitHub Actions](/docs/terraform/ci/)</span>
  — <span id="review-and-apply-on-merge">[review and apply on merge](/docs/terraform/ci/#review-and-apply-on-merge)</span>,
  <span id="protecting-the-apply-job">[protecting the apply job](/docs/terraform/ci/#protecting-the-apply-job)</span>,
  <span id="destructive-changes">[destructive-change callouts](/docs/terraform/ci/#destructive-changes)</span>,
  <span id="ci-run-links">[CI run links](/docs/terraform/ci/#ci-run-links)</span>,
  and <span id="github-enterprise-server">[GitHub Enterprise Server](/docs/terraform/ci/#github-enterprise-server)</span>.
- <span id="promote-a-plan-by-id"><span id="apply-before-merge">[Plan promotion](/docs/terraform/promotion/)</span></span>
  — promote a plan by ID or apply a pull request's reviewed plan before merge.
- <span id="pull-request-sandboxes">[Pull request sandboxes](/docs/terraform/sandboxes/)</span>
  — create and destroy an isolated workspace per pull request.
- <span id="drift-detection">[Drift detection](/docs/terraform/drift/)</span>
  — scheduled refresh-only checks from CI.
- <span id="api">[CI API](/docs/terraform/api/)</span>
  — HTTP endpoints for recording plans, verifying applies, and uploading drift checks.
- <span id="the-tfe-provider">[The `tfe` provider](/docs/terraform/provider/)</span>
  — manage projects and workspaces and read workspace outputs.
- <span id="supported-commands"><span id="limits">[CLI compatibility](/docs/compatibility/#terraform-and-opentofu)</span></span>
  — [supported commands](/docs/compatibility/#supported-commands), tested scenarios,
  and [limits](/docs/compatibility/#limits).
