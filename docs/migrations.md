# Database migrations

Epistola Suite uses [Flyway](https://flywaydb.org/) for schema migrations against
PostgreSQL. This document is the source of truth for **where migrations live**,
**how they are versioned**, and **how to add one**.

## Ownership: migrations live in the module that owns the tables

Migrations are **module-owned**. A module that owns a set of tables also owns
their migrations, under:

```
<module>/src/main/resources/db/migration/<module>/VYYYYMMDDHHMMSS__<module>_<desc>.sql
```

| Module                              | Subfolder                                                                       | Owns                                                                              |
| ----------------------------------- | ------------------------------------------------------------------------------- | --------------------------------------------------------------------------------- |
| `modules/epistola-core`             | `db/migration/core/`                                                            | Everything except the tables below (tenants, templates, documents, …)             |
| `modules/epistola-audit`            | `db/migration/audit/`                                                           | `audit_log`                                                                       |
| `modules/epistola-support`          | `db/migration/support/`                                                         | `support_connections`, `support_sharing_*`, `support_usage_reports`               |
| `modules/epistola-support-requests` | `db/migration/support-requests/`, and `db/migration/feedback/` (released, kept) | `support_request*`; the unused `feedback`, `feedback_comments`, `feedback_assets` |
| `modules/epistola-support-mirror`   | `db/migration/support-mirror/`                                                  | `support_mirror_*`                                                                |
| `modules/loadtest`                  | `db/migration/loadtest/`                                                        | `load_test_runs`                                                                  |

There is one **global Flyway namespace**: at application runtime every module's
`src/main/resources` is merged onto one classpath, so `apps/epistola` sees all
migrations under `classpath:db/migration` (Flyway scans subdirectories
recursively — the per-module subfolder is organisational only, no
`spring.flyway.locations` change is needed). Because the namespace is shared,
**every migration version must be globally unique and globally ordered across
all modules.**

## Versioning: timestamps, not incrementing integers

Filenames are `VYYYYMMDDHHMMSS__<module>_<description>.sql`, e.g.
`V20260515090300__core_tenants.sql`.

Generate the version at the moment you create the file:

```bash
date -u +V%Y%m%d%H%M%S
```

Rules:

- **Immutable once merged to `main`.** Never edit or renumber a migration that
  has been merged. Add a new timestamped file instead. The **only** exception is
  a deliberate, gated consolidation/rewrite while the project is pre-1.0 with no
  production deployments (see below) — editing baseline files in place is then
  acceptable because every database is rebuilt from scratch.
- **Unreleased migrations may be rewritten.** A migration that is on a release
  line under development (none today: 2.0 became `main` on 2026-11-05, and
  its chain is frozen like any other) but not on `main` has run on
  no installation, so it may be edited, merged with others or removed — the
  2.0 migrations were written again this way ([The 2.0 chain](#the-20-chain)). `checkMigrationVersions` allows it
  for any path absent from `main`, and still refuses for anything on `main`.
  Rewriting resets local and test databases that ran the old files.
- **One destructive exception: 1.x versioning.** The 2.0 upgrade drops every
  `catalog_releases` row 1.x wrote (`V20261101001400`). They held no content,
  only a number, a fingerprint and notes, and Exchange was not in use; a
  catalog's draft names the highest as its base, so a release cut in 2.0 is
  numbered after it. It also drops `template_versions`, `contract_versions`,
  `stencil_versions` and `environment_activations`, after keeping what was last
  published, which becomes the draft "Published in 1.x" (`V20261101000900`), and
  a summary of the rest (the `upgrade-1x-history` record in `app_metadata`,
  `V20261101001100`). Decided for 2.0; it is not a precedent.
- **Never reuse a timestamp.** If `./gradlew test` fails with a Flyway
  duplicate-version error, bump your file's seconds by one and retry.
- **Always append after the target branch.** Before opening or updating a PR,
  run `./gradlew checkMigrationVersions`. The guard rejects any new runtime
  migration whose timestamp is not greater than the latest runtime migration in
  the previously committed history (CI uses the PR target branch as that base).
  This catches the out-of-order case where another PR merged a later timestamp
  first; generate a fresh timestamp instead of keeping the stale filename.
- **Cross-module dependency rule.** A migration in a non-core module that
  references a core table (FK, or a core `DOMAIN` type) must have a timestamp
  strictly **after** every core migration it depends on. In practice: ship the
  core migration in the same PR or an earlier one, and give the dependent
  migration a clearly-later time.

## One file per domain; fold ALTERs into the CREATE

Within a module, keep **one file per table or cohesive domain group**. When you
add a column or constraint to a table you own and the change has not yet
shipped, prefer a new timestamped migration with a plain `ALTER TABLE`. Periodic
consolidation — folding accumulated `ALTER`s back into the original `CREATE
TABLE` so the schema reads cleanly — rewrites migration history and is therefore
**no longer permitted**: as of **1.0.0-RC1** the database is stable and is never
reset, so a history rewrite would discard existing data. Past consolidations (all
pre-RC1, when the database could still be wiped):
[#413](https://github.com/epistola-app/epistola-suite/issues/413) (per-module
restructure), the schema-standardization rewrite that established the current
conventions, and the **1.0.0-RC1** pass (the last such clear) — folding
the post-baseline `ALTER`/rename/drop patches back into their `CREATE`s, collapsing
the cluster scheduled-task migrations, and pruning redundant indexes — canonical
`created_at`/`updated_at` and `created_by`/`updated_by`
audit columns (audit FKs to `users(id)` are `ON DELETE SET NULL`, the sole
exception being `feedback.created_by`, which is mandatory `NOT NULL`),
`correlation_id` (not `correlation_key`), `TIMESTAMPTZ`, lowercase boolean
literals, and the `TENANT_KEY` domain for every tenant slug column. Because the
audit FKs are real, every principal that writes must be a `users` row. The
single canonical **`SystemUser`** (all-zeros UUID) is seeded by the `core_users`
baseline migration — a database invariant, the same approach as the
`installation` row — and owns every system-initiated write (background
generation, demo bootstrap, system-catalog install/upgrade). Real users come
from the auth paths (OAuth2 / config-driven local provisioning); integration
tests materialise a row for whatever principal the harness binds via
`TestPrincipalUsers` (no fixed seed list) — see
[`docs/testing.md`](testing.md). When seeding system/identity rows in a
baseline migration, mirror the constant in code (e.g.
`app.epistola.suite.security.SystemUser`) and cross-reference both ways.

When folding an `ADD COLUMN` into a `CREATE TABLE`, place the column at the **end
of the column list** in the order the `ALTER`s originally ran — PostgreSQL
assigns columns in physical (`attnum`) order and `pg_dump` emits them that way,
so column position must be preserved for the consolidated schema to come out
identical to the history it replaces. Cross-table FKs that can't be inlined (the
referenced table is created in a later file) are added with a trailing
`ALTER TABLE … ADD CONSTRAINT` in the file that creates the referenced table.

## How the #413 consolidation was verified

The consolidation was proven correct **before merge** with a one-shot
equivalence check: two PostgreSQL databases were built — one from the historical
`V1..V30` migrations, one from the new per-module baseline — and their
normalised `pg_dump --schema-only` output was asserted **byte-identical**
(`apps/epistola` is the only module whose classpath aggregates core + feedback +
loadtest the way production does, so this also exercised cross-module version
ordering). That harness and the historical snapshot were removed once verified;
they would only ever go from "pass" to a false failure the moment a new
migration legitimately diverged from the frozen history.

A schema-only check cannot catch a regression in a _data_ step (e.g. the
`installation` identity seed). Data-affecting migrations must therefore have
integration-test coverage — `InstallationServiceIT` and
`AppMetadataInstallationStoreIT` guard the `installation` seed.

## Adding a new migration

1. Create `<module>/src/main/resources/db/migration/<module>/` if needed.
2. Name the file `$(date -u +V%Y%m%d%H%M%S)__<module>_<description>.sql`.
3. Write the SQL. If it touches a table created by another module, ensure the
   timestamp sorts after that table's migration (see the cross-module rule).
4. **Declare rollback compatibility** with a `-- rollback-compatible: true|false`
   header — see [Rollback compatibility](#rollback-compatibility).
   `RollbackCompatibilityDeclarationTest` fails the build without one.
5. Run `./gradlew :modules:<module>:test` (or `./gradlew integrationTest`). A
   Flyway duplicate-version error means you collided a timestamp — bump and
   retry.
6. Ensure the normal integration suite passes — a new migration is just appended
   to the history; there is no special gate to satisfy.

## Code migrations

A conversion SQL cannot say well is a Kotlin migration (ADR 0035): a Flyway `BaseJavaMigration` in
`<module>/src/main/kotlin/db/migration/<module>/`, named and ordered like an SQL one, run in the
migration step and recorded in `flyway_schema_history`. Those of the 2.0 upgrade are steps 5 to 10
of [the 2.0 chain](#the-20-chain), from `V20261101000500__core_2_0_legacy_blobs`.

- **Self-contained.** It uses JDBC, a JSON tree (Jackson `ObjectNode`) and frozen code only: no
  suite classes, no mediator, no protocol model that moves on. What it knows (how the columns of its
  time map to the wire form of its time, the content hash) is written into it.
  `CodeMigrationGuardTest` refuses any other import, and any `app.epistola.suite` name.
- **Frozen.** Never edited once merged, like SQL (`checkMigrationVersions`). Each declares a
  `CHECKSUM`, the CRC32 of its file with that number written as `0`, and reports it to Flyway
  (`getChecksum`); `CodeMigrationGuardTest` checks it matches. Recompute it after a change that has
  not merged yet (the guard prints the expected value).
- **Shared logic is a frozen toolkit.** What several code migrations compute alike lives in
  `db/migration/core/frozen/` (canonical JSON and hashes, the envelope of every resource type, the
  reference walker and released forms, data example keys, the 1.x template content in wire v8, and
  how the upgrade writes storage). Each file pins its own `CHECKSUM`, golden vectors
  (`fixtures/storage/v1.json`, `FrozenToolkitGoldenVectorsTest`) pin what it gives, and a migration
  that uses it reports `FrozenToolkit.pinned(CHECKSUM)`, so an installation refuses an edit of the
  toolkit too.
- **Proven both ways.** A conversion that must equal what the suite writes gets a test that runs
  the suite's writer and the migration's conversion over the same data and compares them, as
  `ThemeStorageConversion` does for every bundled and demo theme; `DataPreservationMigrationIT`
  upgrades a 1.x database through it.

## The 2.0 chain

A 1.x database (the last 1.x migration is `V20260923150918`) migrates to 2.0 in one chain of steps,
each doing one thing to it. The 2.0 alphas grew 74 migrations, each adjusting what the one before
left; before 2.0 was released they were written again as these (`checkMigrationVersions` allows it:
none reached `main`). The chain has not changed since 2.0.0-beta.1. A database that 2.0.0-alpha.1
migrated needs a repair script first ([Upgrades](upgrades.md#from-200-alpha1)); one migrated by an
unreleased 2.0 build from before the rewrite cannot migrate on: rebuild it from a 1.x database or
from scratch.

| Step | Migration                                               | What it does                                                                                                              |
| ---- | ------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------- |
| 1    | `V20261101000100__core_2_0_identity`                    | A catalog's registry, namespace and `catalog_id`; the 1.x content tables read only; v8 catalog metadata; namespace grants |
| 2    | `V20261101000200__core_2_0_versions`                    | `catalog_versions`, a catalog's next draft, dependencies and merges                                                       |
| 3    | `V20261101000300__core_2_0_storage_tables`              | JSON storage (ADR 0033), without triggers; one store for files                                                            |
| —    | quality `V20261101000350`, loadtest `V20261101000360`   | The modules re-point their references to template identities, before step 14 drops the 1.x tables                         |
| 4    | `V20261101000400__core_2_0_open_drafts`                 | Every catalog's next draft, on its last 1.x release; default theme and presets                                            |
| 5    | `V20261101000500__core_2_0_legacy_blobs`                | The 1.x content store into its replacements, batched, outside Flyway's transaction                                        |
| 6    | `V20261101000600__core_2_0_settings_to_storage`         | Themes, code lists, attributes, fonts and images, ready                                                                   |
| 7    | `V20261101000700__core_2_0_stencils_to_storage`         | Stencils: their working copy in v8                                                                                        |
| 8    | `V20261101000800__core_2_0_templates_to_storage`        | Templates and their variants, data examples keyed                                                                         |
| 9    | `V20261101000900__core_2_0_published_in_1x`             | The "Published in 1.x" draft of what each authored catalog last published                                                 |
| 10   | `V20261101001000__core_2_0_dependencies`                | Declarations of the catalogs a draft's content names                                                                      |
| 11   | `V20261101001100__core_2_0_history`                     | The 1.x version history, summarised in `app_metadata`                                                                     |
| 12   | `V20261101001200__core_2_0_environments_and_generation` | Environments serve versions; generation history names what it rendered                                                    |
| 13   | `V20261101001300__core_2_0_exchange`                    | Exchange bindings by address                                                                                              |
| 14   | `V20261101001400__core_2_0_drop_1x_tables`              | The 1.x tables go, with `tenant_backups` and the toggles of withdrawn features                                            |
| 15   | `V20261101001500__core_2_0_read_model`                  | Every function and view the read model uses, in its final form                                                            |
| 16   | `V20261101001600__core_2_0_triggers`                    | The triggers and deferred checks, foreign-key indexes, `ANALYZE`                                                          |
| 17   | `V20261101001700__core_upstream_check_names`            | An upstream check's columns named for the release a catalog is on, not an "installed" one                                 |

**1.x migrations after the chain.** The chain is numbered from `V20261101000100`, and Flyway runs
migrations in version order. A 1.x migration numbered after that (any created from 1 November 2026
by date) would sort inside the chain: a database upgraded from that 1.x release finds 2.0 migrations
numbered below one it applied, and a fresh 2.0 install would run it after step 14 dropped the tables
it changes. So the 1.x line takes no schema change once 2.0 is released; one that cannot wait is
numbered below `V20261101000100` by hand, not by date, and reviewed against the chain.

**Decided: 1.x content renders with today's rendering defaults.** A 1.x version kept the rendering
defaults it was published with (`template_versions.rendering_defaults_version`) and a snapshot of its
theme; the chain does not carry either, so a release cut from an upgraded draft renders with the
current defaults and the theme as it is now. Content brought to 2.0 is brought to its standards; a
document may lay out slightly differently than in 1.x.

`TwoZeroChainEquivalenceIT` holds the chain to a golden snapshot of what the chain it replaced
made of a rich 1.x seed (`apps/epistola/src/test/resources/migration-chain/`): the schema statement
for statement, and every row, with what a run generates replaced by labels. Every deliberate
difference is in `intended.txt`, each with its reason: the fixes of the old chain, the drafts' starting
revision, and the hygiene of the rewrite. The snapshot is recorded only from the old chain, from
history (`EPISTOLA_MIGRATION_CHAIN_RECORD`); a test of what the upgrade does to 1.x data seeds the
last 1.x schema (`LAST_1X`) and migrates to the end.

The chain uses one plain type per concept, not domains: every unprefixed SHA-256 (a content's hash,
a file's hash, a ready mark's digest) is `CHAR(64)`; every prefixed fingerprint (`v6:…`) is
`VARCHAR(80)`; every registry and namespace is `TEXT`, without a `CHECK`, so a 1.x namespace the
contract's grammar rejects still migrates (the application validates names). A domain was tried and
dropped: it put a cast into every join on a hash, and a lookup by hash would lose its index. A
`CHAR(64)` column compared with JSON text (`payload ->> 'contentHash'`) is cast to `text` by
PostgreSQL, which also loses the index, so such a comparison casts the JSON side:
`CAST(… AS CHAR(64))`. A bound parameter needs no cast.

## Running migrations: embedded vs separated

A single knob — `epistola.migration.mode` (env `EPISTOLA_MIGRATION_MODE`),
branched in `FlywayConfig`'s `FlywayMigrationStrategy` (Spring Boot's only
run-instead-of-`migrate()` seam) — has three unambiguous values:

- **`embedded` (default — local/dev).** The app runs `flyway.migrate()` at boot,
  exactly as before. Idempotent: a no-op when the schema is at head.
- **`migrate` (the dedicated migration step).** `main()` detects this env value
  before Spring starts and hands off to `MigrationLauncher` (isolated context,
  migrate, exit). Reserved for the migration step and never an `application.yaml`
  default, so `embedded` can never accidentally trigger the launcher.
- **`validate` (separated app pods — set by the `prod` profile and the Helm
  chart in `job`/`initContainer` modes).** The app **never migrates or cleans**.
  It validates the schema and fails fast (non-zero exit) if the database is
  behind, so pods refuse to serve traffic until the separate migration step has
  run.

The separate migration step is the **same image** launched with
`EPISTOLA_MIGRATION_MODE=migrate` (or `--migrate`). `main()` detects this before
Spring starts and hands off to `MigrationLauncher`, which boots an isolated context
importing only the datasource + Flyway auto-config + `FlywayConfig` (no web
server, schedulers, demo loader or catalog bootstrap — nothing to gate), runs
`flyway.migrate()`, and exits 0 on success / 1 on failure. The same
`application.yaml` loads, so `spring.flyway.locations` and the
`SPRING_DATASOURCE_*` config are identical to the embedded path — no Flyway-config
duplication, no migrate/runtime drift. The migration step always forces
`clean-disabled: true` (a failed migration must surface as a non-zero exit, never
a destructive reset). The isolated runner (`MigrationLauncher.migrationApplication()`,
shared by production and the migration tests) deliberately excludes Spring Boot's
`LoggingApplicationListener` so it never initialises or cleans the JVM-global
Logback context — it logs at Logback's default formatting and never disturbs the
app's shared logging/turbo-filter state.

In `validate` mode the app pods never migrate; a behind schema throws
`SchemaBehindException` (a Spring Boot `ExitCodeGenerator`) so the process exits
non-zero through Spring Boot's own failure handling — `main()` is a bare
`runApplication`, no `try/catch`/`exitProcess`.

Kubernetes wiring is the Helm `migration.mode` value (`job` default /
`initContainer` / `embedded`) — see [`deployment.md`](deployment.md).

## Preflight checks

Some data a migration cannot carry over, and finding that out halfway leaves a database that
neither version can read. An upgrade therefore checks first: `FlywayConfig` runs every check in
`UpgradePreflights.checks` (`modules/epistola-core/.../migration/preflight/`) on a plain connection
right before `flyway.migrate()`, in `migrate` and `embedded` mode, and refuses with their report
before a single migration has run.

A check is an `UpgradePreflightCheck`:

- `id`, kebab-case and stable: the report names it, and `epistola.migration.preflight.skip` (a
  comma-separated list) skips it;
- `upgrade`, the upgrade it guards (`1.x to 2.0`), for the report;
- `appliesTo`, whether the database is at that point — check the schema's shape rather than a
  version number, so a check stays right as releases add migrations;
- `run`, the problems it finds, each with a summary, the fix and the resources involved.

Facts several checks read go through `UpgradePreflightContext.shared` and are computed once per run
(the 1.x catalog references, for instance). A check that throws refuses the upgrade rather than let
it through unchecked. Add a check to `UpgradePreflights.checks`, test it on a database at the point
it is about (migrate to that version, seed as the old version wrote), and list it in
[`upgrades.md`](upgrades.md) with what it refuses and how to fix it.

## Rollback compatibility

Every migration says, in its own file, whether code that predates it can still
run against the schema it leaves. That decides whether an installation can be
rolled back past it, and whether an upgrade can replace pods one at a time while
older ones still serve ([`upgrades.md`](upgrades.md#the-two-kinds-of-upgrade)).

```sql
-- rollback-compatible: true
-- reason: Adds a nullable column that code predating it never reads.
```

The header goes in the leading comment block. The version comes from the
filename, and the header is part of Flyway's checksum, so it is as
immutable as the SQL below it.

- **`true`** — the previous release keeps working on the new schema: a new table,
  a nullable column or one with a default, a new index, seeded rows old code
  ignores.
- **`false`** — it does not: a dropped or renamed column or table that old code
  reads, a changed type, a `NOT NULL` column without a default (old code's
  `INSERT`s fail), a new constraint old code's writes can violate, a data rewrite
  old code misreads. A widened column counts here too when the newer build will
  write values the old code's own validation rejects.

**What `true` does not cover: content an older build ignores.** The header is about the schema. A
new resource type, or a new member inside a JSON payload (`resource_contents.payload`), breaks no
statement of an older build, which reads the types and members it knows and rewrites content without
the rest: a rollback then loses it without an error. A migration may not even be involved. When a
release adds such content, either

- declare the migration that brings it `false`, so the rollback is refused; or
- keep `true`, so an installation can go back in the first days, and say in the changelog and in
  [`upgrades.md`](upgrades.md#rollback) that this holds only until the feature is used, with what the
  older build does to it, how to see whether it was used, and how to recover. Establish that by
  running the older build on such content, not by reading it. Data types were first described as
  something 2.2 refuses to read; it leaves them out
  ([Rolling back to 2.2](upgrades.md#rolling-back-to-22)).

The `reason` of `V20261205185136` (data types) still says the first. It cannot be corrected: it is
part of the checksum of a migration that databases have already applied.

When unsure, choose `false`. A wrong `true` lets an old build start on a schema
it cannot read; a wrong `false` only blocks a rollback.

What the declaration drives, all in `FlywayConfig`'s migration strategy, so it
covers `embedded`, `migrate` and `validate` alike (`SchemaRollbackGuard`):

- **Recording.** After a migration step — also one that fails partway — the build
  copies each applied migration's declaration into `flyway_rollback_compatibility`.
  An older build does not ship the newer migration files, so the recorded rows
  are all it can read. Each row carries the migration's `version` and the
  `installed_rank` of its row in `flyway_schema_history`, so it joins to Flyway's
  history. That is not a foreign key: Flyway writes its history row on a second
  connection while the migration's transaction is open, and a migration that
  creates a foreign key to `flyway_schema_history` blocks that write forever.
  Rows are written once and never changed. The step logs the
  result as the _rollback floor_: the newest applied migration that is not
  rollback-compatible.
- **The startup check.** Before Flyway touches the schema, the build compares the
  applied migrations with the ones it ships. Every applied migration it does not
  ship must be recorded as rollback-compatible; otherwise it throws
  `SchemaAheadException` and exits non-zero. `SchemaAheadFailureAnalyzer` makes
  Spring Boot log that as an "APPLICATION FAILED TO START" report whose action is
  to restore a PostgreSQL backup taken before the upgrade. When they all are, it starts and logs
  a warning that it is running on a newer schema.
- **Default deny.** A migration without the header counts as `false`, and so does
  an applied migration with no recorded row. A [code migration](#code-migrations)
  has no file to carry one, so it counts as `false` too: the 2.0 chain's are
  breaking anyway. `RollbackCompatibilityDeclarationTest`
  requires the header on every migration from `V20261104203220` (the one that
  created the table) onward. Earlier migrations cannot gain one without changing
  their checksum; they count as `false`, which costs nothing, because every build
  that performs the check ships all of them.

Releases that predate `V20261104203220` do not perform the check: rolling back to
one of them is not guarded.

## The application never resets a database

`FlywayConfig` has **no `flyway.clean()` call** — a reset is not a capability the
running app has, in any profile or build. `migrate` runs `flyway.migrate()` (a
no-op when already at head); `validate` fails fast if the schema is behind.
Either way, a validation failure (a previously applied migration was modified, or
data diverged) **fails the boot** — it is never "recovered" by wiping data. This
is the hard mechanism behind the RC1 guarantee that data persists across
versions: no config, profile, env var, or datasource URL can make a deployed app
drop tables, because the code to do so does not exist.

`spring.flyway.clean-disabled: true` remains in `application.yaml` as a
belt-and-suspenders default only.

The one schema DDL the running app does perform — monthly partition
create/drop — goes through `SECURITY DEFINER` functions
(`epistola_create_partition` / `epistola_drop_partitions_before`), never bare
`CREATE`/`DROP`. That lets the runtime DB role hold no DDL privileges; see
[Running with a DDL-less runtime role](deployment.md#running-with-a-ddl-less-runtime-role).

## Local dev: resetting your database

Because the app won't wipe data, resetting local dev (e.g. after editing a
not-yet-applied migration, whose checksum then no longer matches the applied row)
is an explicit developer action. The local Postgres from
[`apps/epistola/docker/docker-compose.yaml`](../apps/epistola/docker/docker-compose.yaml)
stores its data on **tmpfs**, so recreating the container gives an empty
database and the app re-migrates from scratch on next start (`DemoLoader`
repopulates demo data):

```bash
./gradlew :apps:epistola:resetLocalDb
# equivalently:
docker compose -f apps/epistola/docker/docker-compose.yaml up -d --force-recreate --wait postgres
```

Tests are unaffected — they use throwaway Testcontainers databases.
