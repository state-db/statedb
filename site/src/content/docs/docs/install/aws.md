---
title: AWS CloudFormation
description: Architecture, parameters, and installation flow of the AWS CloudFormation installer.
---

The AWS CloudFormation package deploys a complete statedb stack: ECS Fargate
tasks behind managed HTTPS, a private RDS PostgreSQL instance, Secrets Manager
secrets, IAM roles, and VPC networking.

## What the stack creates

By default, the stack provisions two 1-vCPU, 2-GiB Fargate tasks behind an
Amazon ECS Express Mode HTTPS endpoint, backed by a private encrypted PostgreSQL
17 RDS instance (`80 GiB` gp3 autoscaling to `500 GiB`, seven-day backup
retention; Single-AZ by default — enable Multi-AZ for production).

Two Secrets Manager secrets hold the shared session secret and initial recovery
password, and a one-time bootstrap task creates the PostgreSQL application role.

## How requests and credentials flow

```text
CLI or browser
      |
      v
ECS Express Mode HTTPS endpoint
      |
      v
Two statedb tasks on Fargate
      |
      v
Private PostgreSQL 17 on RDS
```

Application tasks never store a static database password; their ECS task role
mints short-lived RDS IAM authentication tokens, and the RDS security group
accepts connections only from the statedb task security group.

## Network choices

- `NetworkMode=CreateNew` provisions a VPC with two public application subnets,
  two isolated database subnets, and no NAT Gateway.
- `NetworkMode=UseExisting` deploys into a VPC and four subnets you supply
  (private application subnets require NAT or the appropriate VPC endpoints).

:::caution
Treat VPC and subnet parameters as creation-time choices. Modifying them on an
existing stack can replace network or RDS resources; inspect the CloudFormation
change set carefully before applying network updates.
:::

## Parameters

| Parameter | Default | Meaning |
| --- | --- | --- |
| `NetworkMode` | `CreateNew` | Provision a new VPC or use an existing VPC |
| `ApplicationSubnetType` | `Public` | Public or private application subnet routing |
| `OrganizationName` | `default` | Initial statedb organization name |
| `AppTaskSize` | `1vCPU-2GB` | Fargate CPU and memory per replica |
| `DbInstanceClass` | `db.t4g.small` | RDS instance class |
| `DbAllocatedStorage` | `80` | Initial gp3 storage in GiB |

Released templates pin container images by immutable digest (which operators may
mirror into regional ECR repositories).

## Get the template

Each [GitHub Release](https://github.com/state-db/statedb/releases) attaches
`state-db-X.Y.Z-cloudformation.yaml` with digest-pinned images (Terraform and
OpenTofu require statedb 0.3.0 or later):

```sh
curl -LO https://github.com/state-db/statedb/releases/download/v{{version}}/state-db-{{version}}-cloudformation.yaml
```

Do not deploy `deploy/aws/cloudformation.yaml` directly from a git checkout;
release builds replace its image placeholders with pinned digests.

## Installation flow

1. Create the CloudFormation stack with `CAPABILITY_IAM`:

   ```sh
   aws cloudformation create-stack --stack-name statedb \
     --template-body file://state-db-{{version}}-cloudformation.yaml \
     --capabilities CAPABILITY_IAM
   ```

   Pass `--parameters` to override any defaults above.
2. Wait 15 to 25 minutes for RDS and the ECS service to reach `CREATE_COMPLETE`.
3. Inspect the stack outputs: `ConsoleUrl`, `PulumiLoginCommand`, and
   `BreakGlassPasswordCommand`.
4. Run `BreakGlassPasswordCommand` to retrieve the generated recovery password
   from Secrets Manager, sign in as `admin` at `ConsoleUrl`, and configure an
   OpenID Connect provider under **Manage → Providers** (enabling OIDC
   automatically turns off recovery access).
5. Connect your CLI:
   - **Pulumi**: run the stack's `PulumiLoginCommand` output.
   - **Terraform and OpenTofu**: use the hostname from `ConsoleUrl` (without
     `https://` or a path) with `terraform login <hostname>` or
     `tofu login <hostname>` and in your `cloud` block (requires statedb 0.3.0
     or later); see the
     [Terraform and OpenTofu quickstart](/docs/terraform/).

## How recovery access is protected

During stack creation, a bootstrap Lambda generates a 48-character random
recovery password, writes the password to Secrets Manager for operator retrieval,
and writes only a PBKDF2-SHA256 verifier to an SSM parameter read by the
application tasks. Application tasks cannot read the plaintext password, and
recovery sign-in is honored only while no OIDC provider is enabled.

## Deletion and storage

CloudFormation takes a final RDS snapshot on stack deletion or replacement,
though RDS deletion protection is disabled in the default template — enable
deletion protection before production use. RDS allocated storage can increase
and cannot shrink once raised.
