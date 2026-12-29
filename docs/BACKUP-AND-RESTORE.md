# Control-plane database: backup and restore (PLT-09)

The control-plane database (PostgreSQL: organizations, projects, resources, operations, audit, usage ledger, API keys)
is the state that must survive a disaster. Two scripts cover it. Both need only bash and either local PostgreSQL
client tools or Docker Compose. No paid service is involved.

## Back up

```bash
# Local Compose lab (runs pg_dump inside the postgres container)
COMPOSE_PROJECT=asaa-cloud scripts/db-backup.sh backups/

# Any reachable database, such as the hosted preview's free database (needs pg_dump/psql of the server's major version)
PGPASSWORD=... DATABASE_URL='postgresql://user@host:5432/db?sslmode=require' scripts/db-backup.sh backups/
```

Each run writes three files:

- `asaa-cloud-<UTC stamp>.dump`: a custom-format dump, without owners or grants.
- `<dump>.sha256`: the dump's checksum.
- `<stamp>.manifest`: the Flyway schema version and the row count of every table.

The dump is **not encrypted** (SEC-10). Keep it on encrypted storage, never commit it (`backups/` belongs outside
the repository), and delete old copies according to your retention policy.

## Restore

1. Provide an **empty** database. The script refuses to restore over a database that already has tables.
2. Restore and verify:
   ```bash
   COMPOSE_PROJECT=asaa-cloud scripts/db-restore.sh backups/asaa-cloud-<stamp>.dump      # Compose (TARGET_DB to pick a database)
   DATABASE_URL='postgresql://user@host:5432/emptydb' scripts/db-restore.sh backups/asaa-cloud-<stamp>.dump
   ```
   The script checks the checksum before it restores anything. After restoring, it compares the schema version and
   every table's row count with the manifest.
3. Start the application against the restored database. Flyway validates the migration checksums and Hibernate
   validates the schema, so the application starts only on a consistent restore. Then check `/actuator/health`.

## Upgrading the local lab from PostgreSQL 16

The Compose lab runs PostgreSQL 19. PostgreSQL 18+ images keep their data under `/var/lib/postgresql/<major>/docker`, so
the volumes were renamed (`cloud-postgres-data`, `keycloak-postgres-data`) and the old PostgreSQL 16 volumes
(`<project>_cloud-postgres`, `<project>_keycloak-postgres`) are left as they were. To carry data over:

1. On the previous checkout (PostgreSQL 16 image), take a backup: `COMPOSE_PROJECT=asaa-cloud scripts/db-backup.sh backups/`.
2. On the current checkout, start only the database (`docker compose up -d postgres`), restore with
   `COMPOSE_PROJECT=asaa-cloud scripts/db-restore.sh backups/asaa-cloud-<stamp>.dump`, then start the app.
3. Remove the old volumes only after the restored data checks out.

## What is proven, and what is not

Proven in CI on every PR and push: the `backup-restore-drill` job in `compose-smoke.yml` runs
`scripts/backup-restore-drill.sh`, which does the following:

1. Seeds data, then takes a backup.
2. Checks that a restore over the live database is refused.
3. Destroys the database volume.
4. Checks that a tampered dump is refused.
5. Restores into a fresh database and checks it against the manifest.
6. Starts the application on the restored data and checks that the data and schema version are intact.

Not in place yet:

- **No schedule.** Nothing takes backups automatically. The hosted preview's database has never been backed up by
  ASAA, and the free database provider's own history feature is not relied on or tested.
- **No encryption or off-site copy.** Encryption needs SEC-10 and a place to store keys. An off-site copy needs
  storage, which is an owner decision (no paid service).
- **No point-in-time recovery.** WAL archiving is not set up: you can restore to the moment of a dump only.
- **No regional DR (PLT-08).** There is a single database and a single region.
