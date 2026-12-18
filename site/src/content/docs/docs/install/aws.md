---
title: AWS CloudFormation
description: Architecture, parameters, and installation flow of the AWS CloudFormation installer.
---

The package is a single CloudFormation stack that owns everything statedb needs
on AWS: the application service, the database, secrets, IAM roles, and network
rules.

## What the stack creates

The default profile provisions two 1-vCPU, 2-GiB tasks on AWS Fargate
behind an Application Load Balancer, with an optional ACM certificate and
Route 53 record for your own domain. Behind them sits a
private, encrypted PostgreSQL 17 RDS instance with 80 GiB of gp3 storage that
grows automatically to 500 GiB, and seven days of backups.

Two Secrets Manager values hold the browser session secret and initial recovery
access. A one-time task creates the PostgreSQL application role during stack
creation.

The database is Single-AZ by default. Multi-AZ is the first change to make for
production.

## How requests and credentials flow

```text
Pulumi CLI or browser
        |
        v
Application Load Balancer (HTTPS with a domain)
        |
        v
Two statedb tasks on Fargate
        |
        v
Private PostgreSQL 17 on RDS
```

The application tasks never hold a database password. Their ECS task role mints
short-lived IAM database tokens instead, and the only component that touches the
RDS administrator secret is the one-time task that creates the application role.

The RDS instance has no public address and accepts traffic only from the statedb
task security group.

## Network choices

`NetworkMode=CreateNew` builds a small VPC with two public application subnets
and two isolated database subnets, and no NAT Gateway.

`NetworkMode=UseExisting` takes a VPC and four subnets you supply. Application
subnets may be public or private; private ones need NAT or the relevant VPC
endpoints.

:::caution
Treat VPC and subnet values as creation-time decisions. Changing them later can
replace network resources or the database itself, so read the CloudFormation
change set before applying any such update.
:::

Without the three domain parameters, the console is served over plain HTTP at
the load balancer's DNS name. Use that only for short-lived tests.

## Parameters

| Parameter | Default | Meaning |
| --- | --- | --- |
| `NetworkMode` | `CreateNew` | Create a VPC or use an existing one |
| `ApplicationSubnetType` | `Public` | Public or private application routing |
| `OrganizationName` | `default` | Name of the first statedb organization |
| `AppTaskSize` | `1vCPU-2GB` | Fargate CPU and memory for each application task |
| `MinTaskCount` | `2` | Minimum running application tasks |
| `MaxTaskCount` | `4` | Maximum tasks under CPU autoscaling |
| `Route53RecordName` | empty | Console domain; also the GitHub reports base URL |
| `Route53HostedZoneId` | empty | Zone that receives the alias record |
| `CertificateValidationHostedZoneId` | empty | Public zone for ACM validation; enables HTTPS |
| `DbInstanceClass` | `db.t4g.small` | RDS instance size |
| `DbAllocatedStorage` | `80` | Initial gp3 storage in GiB |

The stack asks for no credential. It generates the recovery password itself
during creation, so there is nothing to prepare before you launch it.

The released template pins immutable image references. Operators can replace both references with approved regional ECR copies.

## Get the template

Each [GitHub Release](https://github.com/state-db/statedb/releases) attaches
the template as `state-db-X.Y.Z-cloudformation.yaml`, with the image pinned by
digest. Download the release you want to run:

```sh
curl -LO https://github.com/state-db/statedb/releases/download/v{{version}}/state-db-{{version}}-cloudformation.yaml
```

Do not deploy `deploy/aws/cloudformation.yaml` from a checkout. It carries image
markers that the release build replaces with digest-pinned images.

## Installation flow

1. Create the stack with `CAPABILITY_IAM`:

   ```sh
   aws cloudformation create-stack --stack-name statedb \
     --template-body file://state-db-{{version}}-cloudformation.yaml \
     --capabilities CAPABILITY_IAM
   ```

   Add `--parameters` to override any of the defaults above.
2. Wait for RDS and the ECS service to become ready. Expect 15 to 25 minutes,
   most of it RDS.
3. Read `ConsoleUrl`, `PulumiLoginCommand`, and `BreakGlassPasswordCommand` from
   the stack outputs.
4. Run `BreakGlassPasswordCommand` to read the generated recovery password from
   Secrets Manager.
5. Sign in as `admin` with that password and configure an OpenID Connect provider
   immediately. Recovery access disables itself as soon as a provider is
   enabled.

## How recovery access is protected

The stack generates a 48-character random password during creation and stores it
in Secrets Manager, where an operator reads it. The application never receives
that password. It receives only a PBKDF2-SHA256 verifier, held in an SSM
parameter, so a compromised task yields nothing an attacker can sign in with.

The bootstrap Lambda that generates the credential can write both halves and
read the verifier for idempotency, but it cannot read the password or anything
else that would let it reconstruct one. No role in the stack can both obtain the
password and serve the console with it.

Recovery access does not expire. It is honored only while no OpenID Connect
provider is enabled, and disabling that provider row reopens it — which is how
you get back in when an identity provider is unavailable.

## Deletion and storage

CloudFormation snapshots the RDS instance when it deletes or replaces the
database. Deletion protection is off in the template, which suits testing but not
production. Enable it before you rely on the stack.

RDS storage grows but never shrinks, so raising `DbAllocatedStorage` sets a new
floor you cannot walk back.
