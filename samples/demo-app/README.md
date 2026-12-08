# Demo consumer

Runs a real Oracle Database Free 23 → PostgreSQL migration with the starter and no migration code of
its own.

The demo container scripts create:

- **Oracle source** (`APP` schema in `FREEPDB1`): `APP_USERS` with 100 rows, `APP_ORDERS` with
  1000 rows, a primary key on each table and a foreign key from orders to users.
- **PostgreSQL target** (`app` database): empty `app_users` and `app_orders` tables with identity
  columns. The starter migrates data only, so the target schema must already exist.

## Prerequisites

- JDK 17+
- Docker with at least 4 GB of memory available (Oracle Database Free requirement)

## 1. Start the databases

macOS / Linux / Git Bash / WSL:

```bash
bash docker/oracle.sh
bash docker/postgres.sh
```

Windows PowerShell:

```powershell
powershell -ExecutionPolicy Bypass -File .\docker\oracle.ps1
powershell -ExecutionPolicy Bypass -File .\docker\postgres.ps1
```

Both scripts wait for the container health check and print the JDBC URL. Each invocation recreates
its container, so Oracle Database Free starts from the seeded state and takes 1–3 minutes.

Override ports with `ORACLE_PORT` / `POSTGRES_PORT` if the defaults (`1521` / `5432`) are taken, and
update `SOURCE_URL` / `TARGET_URL` accordingly.

## 2. Install the starter into the local Maven repository

From the repository root:

```bash
./gradlew publishToMavenLocal
```

## 3. Run the migration

```bash
./gradlew bootRun
```

`run-on-startup.enabled=true` and `exit-after-completion=true` make this a one-shot job: the app
loads both tables, validates them, writes the audit row and exits with code `0` or `1`.

Expected tail of the output (abridged):

```
Oracle source guard: schema=APP, activeSessions=0, scn=...
Truncating target tables before load: [app_orders, app_users]
Migration job ... finished: 1100 rows across 2 tables
Validation passed for 2 tables
Barge one-shot migration finished: status=SUCCEEDED, rows=1100, exitCode=0
```

The source guard may also log `Oracle source SCN changed during migration`. Oracle advances its SCN
even without application writes, and `fail-on-scn-change` is `false` by default, so this line is
informational.

## 4. Verify the result

```bash
docker exec barge-postgres psql -U postgres -d app -c "select count(*) from app_users;"
docker exec barge-postgres psql -U postgres -d app -c "select count(*) from app_orders;"
docker exec barge-postgres psql -U postgres -d app -c "select status, rows_loaded from migration_job;"
```

Expected: `100`, `1000`, and one `SUCCEEDED` row with `rows_loaded = 1100`.

## 5. Run it again

`truncate-before-load: true` is enabled in `application.yml`, so a second `./gradlew bootRun`
reuses the same databases and overwrites the target tables. The audit table keeps the history of
both jobs.

## 6. Stop and remove

```bash
docker rm -f barge-oracle barge-postgres
```

## Configuration

Everything is in [`src/main/resources/application.yml`](src/main/resources/application.yml). The
mandatory part is only `barge.migration.source.*`; the target is reused from `spring.datasource`.
The demo explicitly enables the source guard, which needs the grants that
[`docker/oracle-init/01-schema.sql`](docker/oracle-init/01-schema.sql) adds to the `APP` user.
`FREEPDB1` is the default pluggable database of the `gvenzl/oracle-free` image.

To start the migration from your own code instead, set `run-on-startup.enabled: false` and inject
[`MigrationRunner`](../../src/main/java/io/github/baileyseye/migration/job/MigrationRunner.java).
