---
title: Authentication and access
description: OpenID Connect sign-in, Cedar roles and grants, personal CLI tokens, and scoped service tokens for Pulumi, Terraform, and OpenTofu.
---

People sign in to statedb through your OpenID Connect provider and receive an
encrypted browser session or a 24-hour personal CLI token. Automation
authenticates with an organization-scoped service token. Every request — across
the web console, Pulumi stacks, and Terraform or OpenTofu workspaces — is
authorized by the same [Cedar](https://www.cedarpolicy.com/) policy set.

For the console screens where you manage organizations, providers, users, and
tokens, see [Use the console](/docs/management/).

## How access is decided

Every identity belongs to one or more organizations with a role:

| Role | Intent |
| --- | --- |
| `owner` | Full control of the organization, its memberships, service tokens, and state restores |
| `member` | Day-to-day read and write access to the organization's stacks and workspaces |
| `viewer` | Read-only access (excluding secret decryption and raw workspace state downloads) |
| `guest` | Organization membership only; all access comes from explicit per-stack or per-workspace grants |
| `service` | Machine identity for CI, held by service accounts |

`owner`, `member`, `viewer`, and `guest` form a hierarchy. `guest` grants no
stack or workspace permissions on its own, making it suited to collaborators who
should access only specific granted targets without seeing the rest of the
organization.

`service` uses a separate Cedar policy set so narrowing CI permissions never
alters human roles. Per-stack and per-workspace grants layer read or write
access on top of roles; policy files live in
`modules/persistence/src/main/resources/policies/`. Unreadable stacks and
workspaces return `404`.

Site administrators are configured separately through the
`STATEDB_ADMIN_SUBJECTS` allow-list rather than organization roles.

## Sign in from the CLI

### Pulumi

Interactive login opens a browser approval screen, signs you in through OpenID
Connect, and returns a 24-hour personal token to the CLI:

```sh
pulumi login https://statedb.example.com/pulumi
```

Set `PULUMI_CONSOLE_DOMAIN=statedb.example.com` so the CLI prints direct console
links after previews and updates.

In CI, export a service token as `PULUMI_ACCESS_TOKEN`:

```sh
export PULUMI_ACCESS_TOKEN='<token>'
pulumi login https://statedb.example.com/pulumi
```

### Terraform and OpenTofu

Interactive login opens the console's **Tokens** page in your browser, where you
choose **Create CLI token** and paste the 24-hour personal token at the terminal
prompt:

```sh
terraform login statedb.example.com
```

or:

```sh
tofu login statedb.example.com
```

In CI, export a service token using `TF_TOKEN_<host>`, replacing each dot (`.`)
in the hostname with a single underscore (`_`) and each hyphen (`-`) with a
double underscore (`__`):

```sh
export TF_TOKEN_statedb_example_com='<token>'
```

For example, `state-db.example.com` becomes `TF_TOKEN_state__db_example_com`.

#### Hosts with a custom port

When your statedb hostname includes a port (such as
`statedb.example.com:8443`), two CLI quirks apply:

1. `terraform login` and `tofu login` omit the port from the browser URL they
   open. Open `https://statedb.example.com:8443/console` → **Tokens** yourself,
   mint a CLI token, and paste it into the waiting prompt.
2. `TF_TOKEN_*` environment variables cannot encode a port. Configure a
   `credentials` block in `~/.terraformrc` (or `~/.tofurc` for OpenTofu)
   instead:

   ```hcl
   credentials "statedb.example.com:8443" {
     token = "<token>"
   }
   ```

## OpenID Connect

statedb works with standard OpenID Connect issuers including Okta, Microsoft
Entra ID, Keycloak, and Google. Configured scopes must include `openid`.

Providers added in **Manage → Providers** are stored in PostgreSQL and can be
added or rotated without restarting statedb. An initial provider seeded via
`STATEDB_OIDC_BOOTSTRAP_*` environment variables is re-applied at startup and
appears read-only in the console; see
[First identity provider](/docs/deployment/#first-identity-provider).

## Service accounts

A service account is an organization-pinned machine identity independent of any
human user, so pipelines keep running when team membership changes.

Each service account is minted with one token valid for 30, 90, or 365 days
(stored only as a SHA-256 hash). Give each pipeline or workload its own account;
rotate by minting a replacement account, updating CI secrets, and revoking the
old account. Revoking the account or removing its membership takes effect on the
next request.

### Token permissions and stack scope

When minting a service token under **Manage → Service tokens**, select both what
it can do and which stacks or workspaces it can reach:

| Setting | Options |
| --- | --- |
| Can | **Preview and plan only**: `pulumi preview`, `pulumi refresh --preview-only`, `terraform plan -lock=false`, `tofu plan -lock=false`, reading outputs and stack references, and uploading workspace plans or drift checks. It leases only its own dry-run Pulumi preview or refresh, and cannot lease a state-changing Pulumi update, lock a Terraform or OpenTofu workspace, write state, verify a merge plan, import, destroy, or create stacks or workspaces. **Deploy**: full deployment operations, with an optional checkbox to create and delete stacks and workspaces. |
| Stacks | **All stacks** in the organization, **All except** targets matching your patterns, or **Only** targets matching your patterns. |

A **Preview and plan only** token can read state and secrets for the stacks and
workspaces within its scope (because planning and previewing evaluate current
state). For Terraform and OpenTofu workspaces, pass `-lock=false` (or
`lock: false` in the GitHub Action) when planning with a preview-only token,
since locking requires **Deploy**.

Patterns match a stack or workspace name (`prod`) or `project/name`
(`payments/*`), using case-sensitive `*` wildcards separated by commas. A
Terraform or OpenTofu workspace matches `project/name` through its Terraform
project, and patterns are tool-agnostic: `net*/*` covers a Pulumi project
`network` and a Terraform project `net-edge`. Before minting, the form previews
how many existing stacks and workspaces the token reaches and lists examples it
excludes; any new stack or workspace matching a pattern is covered as soon as it
is created.

| Goal | Can | Stacks |
| --- | --- | --- |
| Pull request previews and plans kept off production | Preview and plan only | All except `prod, *-prod` |
| Deploy non-production environments | Deploy | All except `prod, *-prod` |
| Release pipeline for one workspace | Deploy | Only `network-prod` |
| Pull request sandboxes for `acme/infra` | Deploy (with create and delete) | Only `sandboxes/pr-acme_infra-*` (or `Only pr-acme_infra-*`) |

Targets outside a token's scope are omitted from listings and return `404`, so
an out-of-scope pull request job cannot read their state, secrets, or stack
references. Scope and permission settings are fixed at creation time. Service
tokens cannot move workspaces between Terraform projects (moving requires
stack-rename permission, which service tokens do not hold). Scoped service
tokens also cannot rename or delete Terraform projects, and can create a
Terraform project only when a pattern can match a workspace in it.

:::caution
Service tokens minted before permissions and stack scopes existed keep **Deploy**
access across **All stacks** in their organization, and replicas running an
older statedb image ignore permission and stack-scope restrictions. Complete
rolling upgrades across every replica before minting scoped or preview-only
tokens, replace older CI tokens with scoped tokens, and revoke tokens that still
carry organization-wide access.
:::

## Recovery access

Local recovery login is disabled unless `STATEDB_LOCAL_GLASS_PASSWORD_HASH` is
configured. It is intended strictly for recovering console access during an
identity provider outage:

- By default it accepts loopback TCP connections only and ignores
  `X-Forwarded-For`.
- It disables itself automatically whenever any enabled OIDC provider exists,
  ending open recovery sessions on the next request.
- It signs in as the reserved bootstrap administrator rather than creating a new
  user.

:::caution
`STATEDB_LOCAL_GLASS_ALLOW_REMOTE=true` removes the loopback check and exposes
password-based administrator sign-in over the network. Enable it only in an
isolated local evaluation environment.
:::
