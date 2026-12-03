# MySQL schema migrations

Flyway is the only schema owner for new deployments. The migration image embeds this directory and runs `migrate` with naming validation, checksum validation, out-of-order execution disabled, automatic baseline disabled, and `clean` disabled.

Validation boundary verified against Flyway 13.2.0: `validate` rejects changed applied `V` migrations,
but does **not** reject changes to the applied `B` baseline itself. The baseline and released pre-cutover
files are frozen by the SHA-256 checks in `tests/test_infra_config_contract.py` and immutable migration
image digests. Do not describe Flyway validation alone as baseline integrity verification.

## Versioning

- `B20260810_99__baseline_schema.sql` is the immutable clean-install snapshot at the Flyway cutover. Never edit it after release.
- `VyyyyMMdd__description.sql` is the first migration for a day.
- Additional same-day migrations use `VyyyyMMdd_NN__description.sql`, but every migration added after this cutover must have a numeric Flyway version strictly greater than `20260810.99`; the first permissible date-only version is `V20260811`.
- Every schema change after the baseline requires a new `V` migration; do not update the baseline or depend on MySQL entrypoint initialization.
- Repeatable migrations are reserved for idempotent views, procedures, and reference-data refreshes.

A clean database selects the highest `B` migration and ignores lower `V` migrations. A post-cutover migration at `V20260810_01`, for example, would be lower than `B20260810_99` and would be skipped permanently on clean installations.

## Clean installations

The MySQL database and principals must exist first. An empty `crypto_analysis` schema is then initialized by the latest `B` migration. Compose creates or reconciles the application principal through the required one-shot principal service before the migrator and API start. Kubernetes assumes the database, TLS trust, `crypto_app`, and the dedicated DDL principal are provisioned by the platform.

## Existing-schema adoption

Never enable `baselineOnMigrate`. Baseline only an exact, verified snapshot; Flyway's `baseline` command records a marker and does not prove the schema matches that version.

The only pre-Flyway snapshot supported by the current adoption chain is:

- source commit: `2a90ba13fa6118e529d06b9baef519da5e1d5aa6`
- archived test fixture: `crypto-api-service/src/test/resources/db/mysql/legacy-20260807/V20260807__released_schema.sql`
- fixture SHA-256: `dc371a02b6c57dcdebf4a6593e844ae7de8cae3c264c7a7b4ad5f5e954c80cdf`
- approved baseline version after schema/data parity verification: `20260807`

For each existing environment:

1. Stop all schema writers, take a verified backup, and restore it into an isolated clone.
2. Compare the clone's tables, columns, generated expressions, indexes, routines, and required reference rows with the archived `20260807` fixture. Do not baseline an approximate or date-guessed schema.
3. Reconcile any unrecognized objects or drift on the clone. If exact state cannot be established, stop; do not stamp a higher version to bypass migrations.
4. Ensure the root/admin credential actually authenticates against the existing volume, create the dedicated schema-scoped DDL principal, and reconcile the `crypto_app` principal before application startup.
5. Inventory routine privileges. `V20260811` must drop and recreate the procedures because MySQL cannot alter a routine `DEFINER` in place, so procedure-scoped `EXECUTE` grants are not a supported persistent contract across this cutover. Before migration, convert governed cleanup callers to schema-scoped `EXECUTE ON crypto_analysis.*`; stop if an unknown procedure-scoped grantee cannot be reconciled. The integration suite grants schema-scoped `EXECUTE` before migration and proves it survives recreation while direct `DELETE` remains denied.
6. Check connectivity, the dedicated migration principal, available migration files and the absence of existing Flyway history **before** changing objects. A backup file's existence does not verify schema parity.
7. As the administrator, explicitly execute `adoption/release-legacy-definers.sql` against the verified clone to release only `v_unread_alerts_summary`, `sp_cleanup_old_alerts` and `sp_cleanup_storage_data`. MySQL requires `SYSTEM_USER` to drop routines owned by a system user; do not grant this global privilege permanently to the migration principal. This step removes three schema objects, not business records. They are recreated in the normal migration chain; keep writers stopped throughout and recover manually from the verified backup on failure.
8. Run the pinned migration image with `baseline -baselineVersion=20260807` only after the exact-snapshot check and object handoff are approved. Retain any previous ledger read-only.
9. Run `validate`, then `migrate`, and compare the resulting schema and stable reference data with a clean migrated installation rooted at `B20260810_99` before restarting writers.

The privilege requirement is documented in the [MySQL DROP PROCEDURE contract](https://dev.mysql.com/doc/refman/8.0/en/drop-procedure.html).

The local `deploy/scripts/Invoke-LegacyMysqlFlywayAdoption.ps1` helper requires a nonempty explicit
`-BackupPath`, `-VerifiedReleasedSnapshot`, and PowerShell confirmation; `-WhatIf` performs no database
operation. It supports only `20260807`, checks Flyway history before releasing objects, derives the
loopback JDBC port from the same `crypto-mysql` container and restores process credentials on exit.
The unsafe `UnversionedCumulative` mode has been removed. This is not a general repair tool, and the
approval switch does not replace a human comparison of schema and data.

`V20260917__normalize_schema_object_collations.sql` fixes a separately reproduced parity defect:
clean installs inherited the baseline's connection collation while adopted installs inherited JDBC's
default. The forward-only migration explicitly sets `utf8mb4_unicode_ci` before recreating the three
objects, without changing business records or granting global privileges. Object-creating migrations
must declare their required session charset/collation rather than depend on a previous script's state.
`V20261104__backtest_jobs.sql` adds the `backtest_jobs` table behind the asynchronous backtest endpoints
(`POST/GET/DELETE /api/backtests/jobs`). It is `CREATE TABLE IF NOT EXISTS`, so re-running it is a no-op.

The current migration head is `20261104`, and it is also the API readiness floor: the API cannot accept
backtest jobs without `backtest_jobs`, so an older head (including `20260917`) is not ready. The floor
still does not prove that every later migration has run. Release qualification must check Flyway's
pending migrations and clean/adopted parity, including view and routine creation collations.

`V20260811__normalize_schema_object_definers.sql` is the first post-cutover migration. It recreates the persistent alert view and cleanup procedures as `CURRENT_USER`, so both clean and adopted schemas are owned by the dedicated DDL principal rather than retaining a legacy root definer. The procedures intentionally remain `SQL SECURITY DEFINER`; a dedicated cleanup caller needs only schema-scoped `EXECUTE`, not direct table `DELETE`. Both procedures reject null, zero, and negative retention periods before deleting data. The API schema-readiness gate requires at least `20261104`, verifies the backtest-jobs table, the alert receipt/outbox and nullable-price contracts, and also checks the complete fencing, provenance, audit, and non-root common-owner object contract. A baseline-only or pre-normalization schema is not ready.

Use `20260810.99` only when the schema and required reference data are independently verified to match the immutable cutover baseline exactly. Do not baseline at `20260808`, `20260809`, or `20260810` based only on the presence of selected columns. The Argo Sync job never performs baseline automatically.

### Existing-volume credentials

`MYSQL_ROOT_PASSWORD` initializes a new MySQL data directory; changing the environment value does not rotate the root password stored in an existing volume. During adoption, supply the credential that already belongs to that volume. If rotation is required, perform an explicit, audited `ALTER USER` during the maintenance window, verify a new connection, and only then update the deployment secret. Deleting the volume is destructive and is not a credential-rotation procedure.

The Compose principal one-shot uses the admin credential to reconcile the dedicated migration principal, `crypto_app`, and their schema-local grants on every startup, including existing volumes. Flyway authenticates only as the migration principal. Kubernetes principal creation and grant verification remain a platform prerequisite and must use separate application, migration, and admin credentials.

## Failed MySQL DDL

MySQL DDL can commit before a later statement fails. Flyway records the failed migration, but `repair` does not undo partial objects. Do not automate repair. Inspect the failed version and every partially committed object, reconcile the data or object definition, verify the migration remains restart-safe, run an explicitly approved `repair`, then rerun `migrate` and repeat clean-versus-adopted parity checks.

Credentials are supplied through `FLYWAY_USER` and `FLYWAY_PASSWORD`; never pass passwords on the command line. Production publishes the project migration image once and deploys it by digest.

## Image qualification boundary

The migration image explicitly selects Oracle Connector/J for the production `sslMode=VERIFY_IDENTITY`
contract. It verifies the JDBC driver archive at build time and uses the same connector version as the
Maven reactor. A missing driver makes the migration fail before opening a database connection.

The migration image builds a fresh runtime filesystem from the pinned Flyway distribution and
Temurin JRE. Alpine updates and the removal of the Databricks, Couchbase and Google Cloud database
plugins and their drivers happen in the build stage. The final image copies the prepared filesystem,
so replaced package bytes and excluded drivers are absent from its layer history.

CI runs the real `migrate` and `validate` entrypoints against pinned `mysql:8.0.46` through a dedicated
schema-scoped DDL principal (not MySQL root), under UID/GID 10001, read-only root, bounded `/tmp`,
dropped capabilities, and `no-new-privileges`. The OCI audit checks `linux/amd64` and `linux/arm64`
in the merged filesystem and in all shipped layers with the same verified vulnerability database.
Critical, High and Unknown severity matches block CI. An exact direct or indirect match with an
available fix also blocks CI. The gate retains all matches and the SBOMs as workflow artifacts.

Integration tests pin the same MySQL image index digest, freeze the
SHA-256 bytes of the cutover baseline and every released pre-cutover `V` migration, reject any new `V`
migration at or below the `20260810.99` cutover, and compare tables, columns, indexes, views (including
`DEFINER`), constraints, foreign-key rules, checks, triggers/events (including `DEFINER`), routines
(including `DEFINER`), and parameters between clean and adopted schemas. The post-cutover ownership
migration makes those definers deterministic under the dedicated DDL principal.
They also call both cleanup procedures through an EXECUTE-only principal while proving direct table
DELETE is denied. Publishing and inspecting the final registry OCI index digest, running that exact digest
on each target architecture, TLS-enabled managed-MySQL qualification, and Kubernetes admission remain
runtime evidence; the offline CI build must not be described as those checks having run in production.
