# Database migrations

Replacing the state-db image is the complete upgrade procedure. The application
validates and migrates PostgreSQL during startup, before it serves traffic. A
deployment needs no init container, migration job, Flyway CLI, or separate
migration bundle.

[Flyway migrations](../modules/persistence/src/main/resources/db/migration/) are
authoritative. [schema.sql](schema.sql) is a generated reference, not a
deployment input.

## Startup contract

Flyway serializes concurrent startup migrations through the shared database;
other replacement tasks wait, then validate the completed schema. Readiness stays
down until migrations and startup provisioning finish, and a migration error
stops the new task with a nonzero exit status.

`StateDbFlywayConfiguration` enforces this path. It rejects configuration that
disables Flyway or migrate-at-start, enables clean, repair, or baseline-on-migrate,
allows out-of-order migrations, or changes the schema, history table, ignore
patterns, or location. After startup it fails if any migration is still pending.

A release accepts applied migrations newer than the ones it packages
(`ignoreMigrationPatterns("*:future")`), so an image can start on a database that
a later release migrated. A changed checksum or a missing earlier migration still
stops startup, and a packaged migration that is not yet applied is still pending.
The pattern also covers a newer migration recorded as failed, on purpose: when an
upgrade fails in a nontransactional migration, the older release must still be able
to restart, while the release that packages that migration refuses to start.

Migration connections set a ten-second lock timeout and a two-minute statement
timeout, so a new task fails instead of waiting indefinitely behind an
application transaction. A task waits up to five minutes for another task to
release the Flyway lock, and connection attempts retry for about a minute to
cover a cold database. The release gate gives a candidate three minutes to become
ready, which bounds the whole startup migration chain.

The `beforeMigrate.sql` callback runs on every startup and checks the PostgreSQL
feature floor. Keep it fast and safe to repeat. Hibernate schema generation stays
disabled.

## History table and rollback

Migrations are recorded in `public.statedb_schema_history`. Releases up to 0.2.0
record them in Flyway's default `public.flyway_schema_history` and refuse to start
when it lists a version they do not package, so a database that a later release
migrated could not return to them without SQL access. Operators often have none.

The `afterConnect.sql` callback runs before Flyway reads its history table. When
`statedb_schema_history` is missing and `flyway_schema_history` exists, it copies
the old table under a transaction-scoped advisory lock, so replicas starting
together copy once. It copies only a complete 0.2.0 history, with V001 to V003
successful and no failed row; otherwise startup fails and creates nothing, because
the earlier release is still migrating under its own Flyway lock and a partial copy
would never be corrected. A later start retries. A fresh database never gets
`flyway_schema_history`, and the old table is never modified: 0.2.0 starts against
it as it left it. A database that already holds migrations in
`flyway_schema_history` beyond 0.2.0's, such as one built from an unreleased
commit, is copied as it is and cannot return to 0.2.0.

Rollback to a release that packages fewer migrations is therefore an image
replacement, provided every migration since that release keeps the previous
schema usable. Two rules follow:

- Add versioned `V*.sql` migrations only. An older image classifies an applied
  repeatable migration it does not package as missing, which fails its startup.
- Keep the [rolling replacement](#rolling-replacement) sequence, because the
  rolled-back image runs against the newer schema.

The callback and the old table can be removed once direct upgrades from 0.2.0 are
no longer supported.

## Migration rules

Never edit a versioned migration after a release contains it. Add a migration
with a new, increasing integer version for each schema change, and never reuse a
version on another branch.

Keep each startup migration short and transactional. A data backfill that can
exceed the startup budget belongs in a resumable background worker that stores
its progress in the database and uses a lock or row-claim protocol across
replicas. Old and new images must stay correct while the backfill is incomplete,
and no migration may mark the conversion finished before the worker completes it.

Do not add repeatable `R__*.sql` migrations; see
[History table and rollback](#history-table-and-rollback).

A nontransactional migration, such as one using `CREATE INDEX CONCURRENTLY`,
contains only nontransactional statements and has a sibling script configuration
file (for example `V010__add_index.sql.conf`) containing
`executeInTransaction=false`. Flyway and the schema generator read the same
declaration.

## Rolling replacement

Old and new images can run at the same time during a deployment. Flyway's lock
serializes migrations but does not make the two images' schema expectations
compatible.

For an incompatible representation change:

1. Add the new schema while keeping the old representation.
2. Deploy code that can use both representations.
3. Backfill existing rows with resumable background work.
4. Switch reads and writes after the backfill finishes.
5. Remove the old representation after the previous image leaves the rollback window.

On populated tables, add columns without a volatile default, add a validated
constraint in a later migration when validation would scan the table under a
blocking lock, and build indexes concurrently when a normal build would block
writes. A short migration on an empty test database does not prove that an
upgrade has a bounded effect on production writes.

## Migration history

Keep every migration after the first supported release. Flyway Community has no
cumulative `B__` baseline migrations, so the chain cannot be squashed while a
supported database carries its history.

## Schema reference

`./dev schema` applies the migrations to a clean, pinned PostgreSQL database and
writes the readable schema with `pg_dump --schema-only`, removing ownership,
grants, and unstable dump metadata. `./dev check` regenerates it and fails when
the committed file is stale.

## Release verification

`bin/release-gate` compares the candidate's `statedb_schema_history` with the
migration files in the release source. It starts two candidate replicas against
one database to verify concurrent startup and migration convergence; both must
become ready and report a successful execution of every packaged migration.

When a previous image is supplied, the gate starts it first, keeps it running
through the candidate's migration, and then requires it to complete an
authenticated Pulumi write lifecycle. While both releases run, it moves the
Pulumi CLI's traffic from one to the other in the middle of a 30-resource
`pulumi up`, through a proxy that picks the release per request, once in each
direction. The update must finish, and the same update must have had successful
journal or checkpoint writes served by both releases before the stack is
destroyed. It then replaces both candidate replicas with
a cold start of the previous image on the migrated database, with no SQL in
between, and requires it to become ready and complete `stack init`, `up`,
`rename`, `destroy`, and `rm`. Finally a candidate starts again on the same
database and both history tables must be unchanged. Without a previous image, the
gate reports the upgrade check as skipped.

Release notes must state the schema changes, migration duration, backup
requirements, and irreversible steps. [Releases](release.md) describes the
publication gate.
