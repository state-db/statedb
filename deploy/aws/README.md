# AWS CloudFormation installer

See the standalone [AWS architecture guide](architecture.html) for a visual explanation of the
request path, database bootstrap, IAM boundaries, and cost posture.

For Microsoft Entra authentication, follow the [Microsoft Entra OIDC guide](microsoft-entra-oidc.md).

This template deploys two state-db replicas as an ECS Fargate service behind an Application Load
Balancer that the stack owns, with optional ACM certificate and Route 53 record for your own domain.
It creates an encrypted, private, Single-AZ PostgreSQL 17 RDS instance
with 80 GiB of gp3 storage by default and storage autoscaling up to 500 GiB. You can deploy into a
small dedicated VPC or supply an existing VPC and four subnets. The application task definition is
explicit so digest-pinned, single-architecture ARM64 and X86_64 candidates can both be tested;
`CpuArchitecture` must match the supplied image.

The long-running state-db tasks do not receive a database password. A one-off Fargate bootstrap task
uses RDS's managed administrator secret to create the `statedb` PostgreSQL login and grant
`rds_iam`; the application tasks then authenticate with short-lived tokens from their ECS task role.
Both task definitions use `CpuArchitecture`. The bootstrap image is pinned to a multi-platform OCI
image index so ECS selects a runnable manifest instead of OCI provenance metadata.

## Before deployment

Released templates contain digest-pinned application and bootstrap images. The source template's
`__VERSION__` and `__IMAGE_DIGEST__` markers are replaced by `bin/package-aws-installer` and must
not be deployed as-is.

The stack needs no credential input. Create it with `CAPABILITY_IAM`. Stack creation can take 15–25
minutes, mostly for RDS. The outputs include the console URL, the correct `pulumi login .../pulumi`
command, and `BreakGlassPasswordCommand`.

GitHub publishing is optional and is configured after deployment from the state-db console. The
console creates a deployment-owned GitHub App, stores its private key encrypted in PostgreSQL, and
guides organization owners through installation and repository binding.

GitHub setup stays disabled until `STATEDB_REPORTS_PUBLIC_BASE_URL` is set, because GitHub's
callbacks need the console's public URL. The template sets it to `https://<Route53RecordName>/`
when a domain is supplied and leaves it empty otherwise. Connections that already exist keep
publishing reports without a console link while it is unset.

## Domain and TLS

ECS Express Mode, which earlier versions of this template used, provisions and owns its load
balancer and returns an AWS-generated endpoint. Its API accepts no domain, certificate, or listener
settings, so a custom name and an ACM certificate cannot be attached. The stack therefore owns the
load balancer, listeners, and target group directly.

| Parameters set | Result |
| --- | --- |
| none | HTTP on port 80 at the load balancer's DNS name (`ConsoleUrl`) |
| `Route53RecordName` + `Route53HostedZoneId` | Alias record to the load balancer, still HTTP |
| all three, including `CertificateValidationHostedZoneId` | DNS-validated ACM certificate, HTTPS on 443, HTTP redirects with 301 |

The validation zone is separate because the record's zone may be private, and ACM validates only
through public DNS. Set it to the same zone when that zone is public. Without a certificate,
passwords and session cookies cross the network unencrypted, so use the HTTP-only modes only for
short-lived tests or behind a network you trust. `LoadBalancerDnsName` is an output for operators
who manage DNS outside the stack.

## First sign-in

The bootstrap Lambda generates the break-glass administrator password during stack creation and
writes it to Secrets Manager. Read it with the `BreakGlassPasswordCommand` output:

```sh
aws secretsmanager get-secret-value --secret-id <BreakGlassPassword> --query SecretString --output text
```

Only the derived PBKDF2 hash reaches the application, through an SSM parameter the task execution
role can read; the password itself is never injected into a container. The Lambda can read the hash
parameter for idempotency, but it cannot read the password back, so no role in the stack can both
obtain the password and serve the console with it.

Break-glass is permanent and has no expiry, but it is only honored while no OIDC provider is enabled
— configure one and the login stops working immediately, including for sessions already open.
Disabling that provider row reopens it, which is how recovery works when an IdP is unavailable.

Rotation asks the stack for a fresh password rather than supplying one — nothing in the stack can
read the password back, so nothing could re-derive the hash from a value you chose. Overwrite the
hash parameter with any non-verifier value:

```sh
aws ssm put-parameter --name <BreakGlassHash> --value rotate --type String --overwrite
```

The bootstrap Lambda regenerates the credential on the stack's next application task definition
update, such as an image upgrade, before the service rolls onto tasks that read the new hash.
CloudFormation only re-invokes the custom resource when the stack actually changes, so clearing
the parameter does not rotate on its own. Until then the previous password keeps working. There is
no standalone rotation command.

For a guided command-line test deployment, run:

```sh
deploy/aws/deploy.sh
```

The script defaults to the pinned 0.2.0 release image. It confirms the AWS caller and region,
validates the template, displays a CloudFormation change set, and pauses before execution. It also
verifies that a GHCR image is anonymously pullable because the stack does not inject third-party
registry credentials.
The script sets automated backup retention to one day for test stacks. Override it with
`STATEDB_DB_BACKUP_RETENTION_DAYS`; the template defaults to seven days.
Run `deploy/aws/deploy.sh --help` for image, sizing, domain, network, database, and
non-interactive overrides. On updates, sizing and domain settings keep their previous values unless
set.

To delete the test stack after validation, use the same profile, region, and stack name:

```sh
deploy/aws/teardown.sh
```

Teardown deletes the live resources after confirmation. The database's final RDS snapshot remains
and continues to incur snapshot-storage charges until you delete it separately.

## Topology and cost posture

- `MinTaskCount` Fargate tasks (two, 1 vCPU and 2 GiB each by default, set by `AppTaskSize`) run at
  all times. Target tracking at 60% average CPU scales them up to `MaxTaskCount` (four by default).
- Deployments keep 100% of tasks healthy, surge to 200%, and roll back automatically through the
  ECS deployment circuit breaker. Tasks get 45 seconds after SIGTERM, which outlasts the app's 30s
  drain. Both containers run with a read-only root filesystem and a 64 MiB tmpfs at `/tmp`.
- The load balancer security group accepts 80 and 443 from anywhere; the task security group
  accepts 8080 only from the load balancer, and PostgreSQL accepts 5432 only from the tasks.
- RDS uses isolated subnets, is never public, and snapshots on stack deletion or replacement. The
  template retains seven days of automated backups; the guided test script requests one day.
- At the default 80 GiB, RDS gp3 includes 3,000 IOPS and 125 MiB/s. The template deliberately does
  not provision extra IOPS or throughput; PostgreSQL only supports those gp3 settings at 400 GiB.
- RDS storage can autoscale but cannot shrink. Never reduce `DbAllocatedStorage` after stack
  creation; raise it only when deliberately increasing the storage floor.
- The dedicated VPC has no NAT Gateway. Its application subnets are public, and the one-off
  bootstrap task receives a public IP so it can pull its image, publish logs, and retrieve the
  RDS-managed secret while reaching the private database through the VPC.

Single-AZ RDS is the lowest predictable always-on baseline. Multi-AZ should be the first production
availability upgrade. Aurora Serverless v2 is intentionally not hidden behind a condition in this
template: it deserves a separate profile because it is cheaper only when the application pool
actually becomes idle long enough to pause.

## Network modes

`NetworkMode=CreateNew` is the default. It creates only the network resources that this deployment
needs: one VPC, two public application subnets, two isolated database subnets, one internet gateway,
and one public route table. It does not create a NAT Gateway, VPC endpoints, a network ACL, or a
private application route table. Set `VpcCidr` and all four subnet CIDRs before creation. Choose a
range that does not overlap networks that you might connect through VPC peering, Transit Gateway,
or VPN. The stack outputs the VPC, subnet, and security-group IDs so another infrastructure stack
can consume them.

`NetworkMode=UseExisting` creates none of those VPC, subnet, route, or gateway resources. Supply:

- one VPC with DNS support enabled;
- two application subnets in different Availability Zones;
- two private database subnets in different Availability Zones; and
- `ApplicationSubnetType=Public` or `Private`, matching the application subnet routes.

The two pairs do not have to be four unique subnets. A private deployment can reuse the same two
subnet IDs for application and database placement if that matches the existing network policy;
the stack's security groups still restrict PostgreSQL to state-db tasks.

For public application subnets, each subnet needs a route to an attached internet gateway. The
application and bootstrap tasks receive public IP addresses and the load balancer is internet-facing.
For private application subnets, select `ApplicationSubnetType=Private`. Tasks do not receive a
public IP, and the load balancer is internal. The existing network must then provide outbound access through a
NAT Gateway or the required VPC endpoints for the selected ECR registry, Amazon S3 image layers,
CloudWatch Logs, and Secrets Manager. The template deliberately does not alter existing route
tables, gateways, endpoints, network ACLs, or DNS settings.

Treat the network mode, VPC, and subnet parameters as creation-time choices. Changing them can
replace security groups, the DB subnet group, or the RDS instance. Always inspect a CloudFormation
change set first; the database has snapshot-on-replacement protection, but replacement still causes
an endpoint change and downtime.

CloudFormation checks that all five existing-network identifiers are present. AWS then validates
that the subnets exist, belong to the selected VPC, and satisfy the RDS and load balancer placement
requirements. Check these facts before deployment so a mismatch fails before billable resources
are useful.

See the AWS documentation for [CloudFormation conditions](https://docs.aws.amazon.com/AWSCloudFormation/latest/UserGuide/conditions-section-structure.html).

## Image portability

`ImageReference` and `BootstrapImageReference` let an operator use approved, digest-pinned images
from a regional registry. Validate both images in each deployment region.
