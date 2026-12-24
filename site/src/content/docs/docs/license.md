---
title: License and notices
description: statedb's AGPL-3.0-only license, network source-code availability, Pulumi protocol attribution, and trademark notices.
---

statedb is open-source software licensed under the GNU Affero General Public
License v3.0 only (`AGPL-3.0-only`).

The repository [LICENSE](https://github.com/state-db/statedb/blob/main/LICENSE)
contains the authoritative license text. This page summarizes key terms and
attributions; the `LICENSE` file controls if this summary differs.

## Source code for network users

Section 13 of the AGPL requires operators who run a modified version of statedb
over a network to offer the corresponding source code to network users of that
modified service.

The complete source code for official statedb releases — including the server,
web console, Flyway migrations, Cedar policies, GitHub Action, and compatibility
suites — is published in the
[state-db/statedb repository](https://github.com/state-db/statedb). If you
deploy a modified build, provide your network users with a clear link to the
exact corresponding source.

Third-party component attributions distributed with the server and web console
are listed in
[`NOTICE`](https://github.com/state-db/statedb/blob/main/NOTICE) and
`THIRD-PARTY-NOTICES.txt` (also served by a running instance at
`/THIRD-PARTY-NOTICES.txt`).

## Pulumi protocol attribution

Pulumi separates the CLI from the state backend protocol. statedb implements the
HTTP state protocol used by the unmodified Pulumi CLI; statedb is not Pulumi
Cloud.

The Pulumi CLI and engine are licensed under the Apache License 2.0. statedb
includes compatibility tooling, recorded protocol fixtures, and API snapshots
derived from public Pulumi source code and API descriptions, with required
notices preserved in the repository:

- [Pulumi state and backend documentation](https://www.pulumi.com/docs/iac/concepts/state-and-backends/)
- [Pulumi source and Apache 2.0 license](https://github.com/pulumi/pulumi)
- [Pulumi-derived material and license in statedb](https://github.com/state-db/statedb/tree/main/third_party/pulumi)
- [statedb NOTICE](https://github.com/state-db/statedb/blob/main/NOTICE)

See [CLI compatibility](/docs/compatibility/) for the supported Pulumi,
Terraform, and OpenTofu interfaces and how they are tested.

## Trademarks

Pulumi is a trademark of Pulumi Corporation. statedb is an independent project
and is not affiliated with, endorsed by, or sponsored by Pulumi Corporation.
This site and documentation refer to CLI and provider names solely to describe
interoperability. See Pulumi's
[trademark guidelines](https://www.pulumi.com/trademark/).
