---
title: Migrate from Pulumi Cloud
description: Move every stack in a repository from Pulumi Cloud to statedb with one resumable script, secrets included.
---

Stacks on Pulumi Cloud encrypt their secrets with Pulumi Cloud's own keys, and
those keys stay behind when you export a checkpoint. The plain
[export and import](/docs/migration/) therefore needs one more step for these
stacks: decrypt on the way out, then encrypt with statedb's keys on the way in.
The `pulumi-cloud-to-statedb` script does that for every stack in a repository.
It only reads from Pulumi Cloud, and you can stop and re-run it at any point.

The script uses the standard Pulumi CLI and does not call
`pulumi stack migrate`. For each stack it:

1. Exports the checkpoint from Pulumi Cloud with `--show-secrets`.
2. Points the checkpoint's secrets provider at statedb's secret service.
3. Imports it into statedb, which encrypts every secret with statedb's keys.
   It copies the repository owner, name, host, and folder from Cloud stack tags
   when available. If Cloud has no complete owner and name, the destination
   keeps the tags detected by `pulumi stack init`.
4. Sets each secret in `Pulumi.<stack>.yaml` again, so statedb encrypts it.
5. Exports the stack from statedb and checks that resources, secrets, and config
   match what Pulumi Cloud returned.
6. Optionally writes a passphrase-encrypted backup that stock Pulumi can read.

## Before you start

You need:

- `bash`, `pulumi`, and `jq` on your `PATH`. The script runs on Linux and macOS.
- A checkout of the repository that holds the Pulumi projects. Config secrets
  live in its `Pulumi.<stack>.yaml` files, so the script edits them.
- A Pulumi Cloud login that can read the stacks.
- A statedb login that can create stacks in the target organization. An
  organization `member` is enough.

Log in to each backend once. Use a separate `PULUMI_HOME` for statedb so that
your normal Pulumi setup is left as it is:

```sh
pulumi login
PULUMI_HOME=~/.pulumi-statedb pulumi login https://statedb.example.com/pulumi
```

The `/pulumi` suffix is required. The script stops if the URL does not end with
it, because without it `pulumi login` fails with an error that looks like a bad
token.

Pick a time when no one is running updates on the stacks. The script does not
lock Pulumi Cloud stacks, and a change made in Pulumi Cloud after its export is
not copied.

## Get the script

```sh
curl -fsSLO https://raw.githubusercontent.com/state-db/statedb/main/tools/pulumi/migrate/pulumi-cloud-to-statedb
chmod +x pulumi-cloud-to-statedb
./pulumi-cloud-to-statedb --help
```

It is a single Bash file. Read it before you run it with credentials. That
takes a few minutes.

## Do a dry run

Run the script from the repository root with `--dry-run`:

```sh
cd ~/src/infrastructure
~/pulumi-cloud-to-statedb --dry-run
```

A dry run finds the projects, logs in to both backends, and exports and checks
every stack. It writes nothing to statedb or to any YAML file. It starts by
printing the plan, with the source of each detected setting:

```text
Pulumi Cloud to statedb migration

  source   https://api.pulumi.com (default)
           user alice, token from /home/alice/.pulumi/credentials.json
           org  acme-corp (org get-default)
  target   https://statedb.example.com/pulumi (/home/alice/.pulumi-statedb/credentials.json .current)
           user alice, token from /home/alice/.pulumi-statedb/credentials.json
           org  acme (org get-default)
  home     /home/alice/.pulumi-statedb
  ledger   /home/alice/.pulumi-statedb/import-ledger.tsv
  projects 2 (scanned . to depth 3)
  stacks   all
  verify   round trip
  backup   none
  mode     dry run: export and validate only

  - network (/home/alice/src/infrastructure/network)
  - web (/home/alice/src/infrastructure/services/web)
```

Check the organizations in particular. If either is wrong, pass
`--source-org` or `--target-org`. If a stack fails in the dry run, it will fail
in the real run as well. See [Failures](#failures).

## Migrate

Run the same command without `--dry-run`. The script prints the plan, warns
that it will rewrite `Pulumi.<stack>.yaml` files, and asks for confirmation:

```sh
~/pulumi-cloud-to-statedb
```

To run without a prompt, for example in a script or over a session with no
terminal, add `--yes`. The output reports each stack as it goes:

```text
== web (/home/alice/src/infrastructure/services/web)
  export acme-corp/web/dev
  export acme-corp/web/prod
  import acme/web/dev
  ok     acme/web/dev
  import acme/web/prod
  ok     acme/web/prod

== Summary
imported 2, skipped 0, failed 0  (ledger: /home/alice/.pulumi-statedb/import-ledger.tsv)
```

The script handles one project at a time. It exports and checks all of a
project's stacks before it imports any of them. It decrypts only one project's
stacks at a time, and it overwrites and deletes those files before it moves to
the next project.

To migrate only some projects, name them:

```sh
~/pulumi-cloud-to-statedb --project-dir network --project-dir services/web
~/pulumi-cloud-to-statedb --projects-root services --stack prod
```

`--stack` takes a bare name such as `prod` and selects that stack in every
selected project.

## After the migration

1. Commit the changed `Pulumi.<stack>.yaml` files. Their `secure:` values are
   now encrypted by statedb. Pulumi Cloud can no longer read them, and the
   timestamped `.bak` copies next to them hold the originals.
2. Run `pulumi preview` on each stack with your provider credentials. It should
   report no changes. The script compares state, but it cannot run your program
   or call your cloud providers, so only a preview confirms the migration
   end to end.
3. Point your team and CI at statedb (see [Authentication](/docs/authentication/)).
4. Keep the stacks in Pulumi Cloud until you trust the copy, then delete them
   there yourself. The script never deletes or changes anything in Pulumi Cloud.

To work with a migrated stack from the same machine:

```sh
export PULUMI_HOME=~/.pulumi-statedb
pulumi -C services/web stack select acme/web/prod
pulumi -C services/web preview
```

## Resuming and re-running

The script appends one line per stack to a ledger
(`~/.pulumi-statedb/import-ledger.tsv` by default):

```text
2026-12-18T09:31:58Z	acme/web/dev	done
2026-12-18T09:31:59Z	acme/web/prod	failed-verify
```

On the next run, stacks marked `done` are skipped and every other stack is
tried again. You can interrupt the script and start it again at any point.
After you fix a failure, run the same command. Use `--redo` to migrate every
stack again, including those marked `done`.

On a re-run, a stack's YAML file may already hold values encrypted by statedb,
which Pulumi Cloud cannot read. The script then reads the Pulumi Cloud config
from the oldest `.bak` copy of the file, and prints a note when it does.

## Failures

By default the script records a failed stack and continues with the others. At
the end it lists the failures and exits with status 1. Pass `--fail-fast` to
stop at the first failure.

| Ledger status | What happened | What to do |
| --- | --- | --- |
| `failed-export` | Pulumi Cloud refused the export | Check the stack name, `--source-org`, and your access |
| `failed-config-read` | Pulumi Cloud could not read the stack's config | Run `pulumi config --show-secrets` against Pulumi Cloud to see the error |
| `failed-ciphertext` | A value was still encrypted after `--show-secrets` | Usually a secret under a provider this machine cannot use. Fix access to that provider and re-run |
| `failed-decrypt` | A secret exported as `null` | See below |
| `failed-tags-read` | Cannot read Cloud stack tags | Check the source login's access to the stack |
| `failed-tags-write` | The checkpoint imported but repository tags failed | Check destination tag permissions and rerun |
| `failed-import` | statedb refused the stack or the checkpoint | Check the statedb login's role in the target organization |
| `failed-config-write` | Imported, but a config secret could not be set | Re-run; the import is repeated safely |
| `failed-verify` | statedb's copy does not match Pulumi Cloud's | Read the reason in the summary, fix it, and re-run |

`pulumi stack export --show-secrets` succeeds even when a secret cannot be
decrypted, and outputs `null` in its place. This happens, for example, with a
stack on a passphrase provider when `PULUMI_CONFIG_PASSPHRASE` is wrong. If the
script imported that checkpoint, the secret would be replaced with `null`, so it
stops the stack instead. If a secret's real value is `null`, pass
`--allow-null-secrets`.

Structured config secrets, which are objects set with `pulumi config set --path`,
are not copied automatically. The script lists them. Set each one again on the
statedb stack with `--path --secret`, then re-run. The stack is marked `done`
once statedb can read all of its config.

The verification compares the resource list, the decrypted value of every
secret, and every config value. If the rest of the state differs, for example in
the metadata Pulumi adds on import, the stack still passes. The script writes the
difference, with secret values removed, to `~/.pulumi-statedb/diff-<stack>.txt`
and mentions it in the summary.

## Optional backup

The script can also write each migrated stack to a separate Pulumi
[DIY backend](https://www.pulumi.com/docs/iac/concepts/state-and-backends/#using-a-diy-backend),
encrypted with a single passphrase. Any stock Pulumi CLI can read that copy
without statedb. Backups run only for stacks that were imported and verified. A
failed backup makes the exit status 1, but it does not undo the migration.

To back up to S3:

```sh
AWS_REGION=us-east-1 ~/pulumi-cloud-to-statedb --s3-backup
```

`--s3-backup` uses a bucket named
`<target-org>-statedb-state-backup-<account-id>-<region>`, or the bucket named
with `--s3-backup-bucket`. If the bucket does not exist, the script creates it
with versioning, public access blocked, SSE-KMS encryption, a 30-day expiry for
old versions, and a policy that rejects requests without TLS. The passphrase
comes from `--backup-passphrase-cmd`, then `PULUMI_BACKUP_PASSPHRASE`, then the
AWS Secrets Manager secret `statedb/backup-passphrase`. If that secret does not
exist, the script generates a random passphrase and creates it.

To back up anywhere else Pulumi can store state, give a URL. The script does not
create anything at that URL:

```sh
PULUMI_BACKUP_PASSPHRASE='…' ~/pulumi-cloud-to-statedb --backup-url gs://acme-pulumi-backup
```

To read the backup:

```sh
export PULUMI_CONFIG_PASSPHRASE="$(aws secretsmanager get-secret-value \
  --secret-id statedb/backup-passphrase --query SecretString --output text)"
PULUMI_HOME="$(mktemp -d)" pulumi login s3://<bucket>/pulumi-state-backup
```

The backup holds checkpoints only. Config stays in your repository's
`Pulumi.<stack>.yaml` files, encrypted by statedb.

## How secrets are handled

- Decrypted exports are written to a private temporary directory with mode
  `0700`. The script overwrites them with `shred` where available and deletes
  them after each project, or at exit. `--keep` leaves them in place for
  debugging and prints a warning.
- Config secret values are passed to `pulumi config set` on standard input, not
  as arguments, so they do not appear in the process list.
- On macOS, APFS does not guarantee that overwriting a file erases its old
  contents. Set `TMPDIR` to a directory on an encrypted disk image if this
  matters to you.
- The script clears `PULUMI_HOME`, `PULUMI_BACKEND_URL`, `PULUMI_ACCESS_TOKEN`,
  and `PULUMI_CONSOLE_DOMAIN` from its environment at startup. It passes the
  Pulumi Cloud credentials only to Pulumi Cloud calls, and the statedb
  credentials only to statedb calls. `PULUMI_CONFIG_PASSPHRASE` is kept, because
  a stack on a passphrase provider needs it for the export.

## Options

The script works out most settings itself and prints where each came from. Use
these options to override them:

| Option | Default |
| --- | --- |
| `--project-dir DIR` (repeatable) | `.` if it holds `Pulumi.yaml`, otherwise a scan of `.` |
| `--projects-root DIR` (repeatable), `--max-depth N` | Scan depth 3; skips `node_modules` and `.git` |
| `--stack NAME` | Every stack Pulumi Cloud lists for each project |
| `--backend URL` | `STATEDB_BACKEND_URL`, then the statedb login in `--pulumi-home`, then the only saved login whose URL ends in `/pulumi` |
| `--source-org ORG` | `PULUMI_CLOUD_ORG`, then `pulumi org get-default`, then your personal account |
| `--target-org ORG` | statedb's default organization, then your first organization |
| `--pulumi-home DIR` | `~/.pulumi-statedb` |
| `--ledger FILE` | `<pulumi-home>/import-ledger.tsv` |
| `--source-backend URL` | `PULUMI_CLOUD_URL`, then `https://api.pulumi.com` |
| `--redo`, `--fail-fast`, `--dry-run`, `--no-verify`, `--keep`, `--yes` | Off |
| `--allow-null-secrets` | Off |
| `--s3-backup`, `--s3-backup-bucket`, `--s3-backup-prefix`, `--s3-backup-kms-key-id` | No backup; prefix `pulumi-state-backup` |
| `--backup-url URL` | `STATEDB_BACKUP_URL` |
| `--secret-name`, `--secret-kms-key-id`, `--backup-passphrase-cmd` | `statedb/backup-passphrase` |

Tokens come from `PULUMI_CLOUD_TOKEN` and `STATEDB_TOKEN` when they are set,
and from the saved logins otherwise. If only a token variable is set, the script
saves the statedb login in `--pulumi-home`, because Pulumi's service secrets
provider reads tokens from `credentials.json` and ignores
`PULUMI_ACCESS_TOKEN`. For Pulumi Cloud in that case, it logs in inside its
temporary directory and does not change your `~/.pulumi`.

## How the script is tested

The tests use statedb in place of Pulumi Cloud. Both serve the same Pulumi
service API and the same `service` secrets provider, and the script depends on
nothing else. `--source-backend` points the script at any backend that serves
that API.

- The [real-CLI test](https://github.com/state-db/statedb/blob/main/modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/CloudMigrationSmokeIT.java)
  creates a stack with a secret output and a secret config value in one statedb
  organization. Separate users and tokens own the two organizations. The test
  then runs the script to copy the stack to a second organization and back it up
  to a DIY backend. It checks that `pulumi preview --expect-no-changes` passes on
  the copy, that the source stack has not changed, and that a second run skips
  the stack.
- A [hermetic suite](https://github.com/state-db/statedb/tree/main/tools/pulumi/migrate/test)
  runs the script against a stand-in `pulumi` command. It covers the ledger,
  every failure status, dry runs, and the isolation between the two sets of
  credentials, with no network access.
