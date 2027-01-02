# Control-plane database: backup and restore (PLT-09)

The control-plane database (PostgreSQL: organizations, projects, resources, operations, audit, usage ledger, API keys)
is the state that must survive a disaster. Two scripts cover it. Both need only bash and either local PostgreSQL
client tools or Docker Compose, plus `gpg` for encryption (part of Git for Windows and of common Linux distributions).
No paid service is involved.

## The key

Dumps are encrypted with a passphrase from a file. Create it once:

```bash
openssl rand -hex 32 > backup.key      # at least 32 characters; outside the repository
```

- **Without this key a backup cannot be restored, by anyone.** Keep a second copy in a password manager.
- Keep the key away from the backups: whoever has both can read everything.
- To change the key, create a new file and use it for new backups. Keep the old key until the last backup made with
  it is deleted; old backups are not re-encrypted.

## Back up

```bash
# Local Compose lab (runs pg_dump inside the postgres container)
BACKUP_KEY_FILE=backup.key COMPOSE_PROJECT=asaa-cloud scripts/db-backup.sh backups/

# Any reachable database, such as the hosted preview's free database (needs pg_dump/psql of the server's major version)
BACKUP_KEY_FILE=backup.key PGPASSWORD=... DATABASE_URL='postgresql://user@host:5432/db?sslmode=require' scripts/db-backup.sh backups/
```

Each run writes three files:

- `asaa-cloud-<UTC stamp>.dump.gpg`: a custom-format dump, without owners or grants, encrypted with AES-256.
- `<dump>.sha256`: the dump's checksum.
- `<stamp>.manifest`: the Flyway schema version and the row count of every table.

The dump is encrypted while it is read, so it is never on the disk in the clear. The manifest is readable: it holds table
names and row counts, no data. Without `BACKUP_KEY_FILE` the script stops; `BACKUP_UNENCRYPTED=yes` writes a plain
`.dump` for throwaway data. Never commit a backup or a key, and delete old copies according to your retention policy.

## Restore

1. Provide an **empty** database. The script refuses to restore over a database that already has tables.
2. Restore and verify:
   ```bash
   export BACKUP_KEY_FILE=backup.key
   COMPOSE_PROJECT=asaa-cloud scripts/db-restore.sh backups/asaa-cloud-<stamp>.dump.gpg  # Compose (TARGET_DB to pick a database)
   DATABASE_URL='postgresql://user@host:5432/emptydb' scripts/db-restore.sh backups/asaa-cloud-<stamp>.dump.gpg
   ```
   The script checks the checksum and decrypts the whole file before it restores anything, so a wrong key or a changed
   file leaves the database empty. After restoring, it compares the schema version and every table's row count with
   the manifest and checks the audit log's hash chains.
3. Start the application against the restored database. Flyway validates the migration checksums and Hibernate
   validates the schema, so the application starts only on a consistent restore. Then check `/actuator/health`.

Older, unencrypted `.dump` files can still be restored, without a key.

## Check the audit log

Since schema version 10 the database refuses to change or delete audit events, and each organization's events form a
hash chain. An ADMIN checks one organization with `GET /api/v1/organizations/{id}/audit-events/verification`. An operator
checks all of them; no rows means every chain is intact:

```sql
SELECT chain, v.* FROM (SELECT chain_id AS chain FROM audit_chain
                        UNION SELECT audit_chain_id(organization_id) FROM audit_event) c,
     audit_chain_verify(c.chain) v
WHERE v.problem IS NOT NULL;
```

The limit: the application's role owns the hosted database. Whoever has its password can switch the triggers off and
recompute a chain, and the check then passes. To notice that, keep `headSequence` and `headHash` from the API somewhere
else and compare them later: the event at that position must still have that hash
(`SELECT encode(entry_hash, 'hex') FROM audit_event WHERE organization_id = '...' AND chain_seq = ...`). An older
encrypted backup serves the same purpose.

What this means for a request to erase personal data is in [THREAT-MODEL.md](THREAT-MODEL.md#personal-data-and-erasure-requests).

## The hosted database (Neon)

**Daily backup.** The owner's Windows laptop runs the scheduled task `ASAA1229-Neon-Backup`, which makes encrypted copies
of the ASAA and cloud databases. It was set up separately and lives outside this repository. Its files belong to its own
tool; whether `db-restore.sh` can read them has not been checked. Do not schedule `db-backup.sh` for the
same database as well. Use the scripts here for the local lab, for a copy before a risky change, and for the drill.

**Going back to a point in time.** Neon keeps a history of changes for a limited time that depends on the plan. These
steps were written from Neon's general model; **nobody has run them on the hosted database yet**. Do it once, write
down the date, the duration and the result here:

1. In the Neon console, look up the project's history window. An older moment needs a backup instead.
2. Create a **new branch** from the chosen moment. Do not reset the live branch: the new one leaves the live data alone.
3. Run the check above and compare a few row counts on the new branch, using its own connection string.
4. To switch, set `SPRING_DATASOURCE_URL` on Render to the new branch and let the service restart. Only the owner does this.
5. After a rehearsal, delete the new branch. It counts towards the free plan's limits.

## Upgrading the local lab from PostgreSQL 16

The Compose lab runs PostgreSQL 19. PostgreSQL 18+ images keep their data under `/var/lib/postgresql/<major>/docker`, so
the volumes were renamed (`cloud-postgres-data`, `keycloak-postgres-data`) and the old PostgreSQL 16 volumes
(`<project>_cloud-postgres`, `<project>_keycloak-postgres`) are left as they were. To carry data over:

1. On the previous checkout (PostgreSQL 16 image), take a backup: `BACKUP_KEY_FILE=backup.key COMPOSE_PROJECT=asaa-cloud scripts/db-backup.sh backups/`.
2. On the current checkout, start only the database (`docker compose up -d postgres`), restore with
   `BACKUP_KEY_FILE=backup.key COMPOSE_PROJECT=asaa-cloud scripts/db-restore.sh backups/asaa-cloud-<stamp>.dump.gpg`, then start the app.
3. Remove the old volumes only after the restored data checks out.

## What is proven, and what is not

Proven in CI on every PR and push: the `backup-restore-drill` job in `compose-smoke.yml` runs
`scripts/backup-restore-drill.sh`, which does the following:

1. Seeds data. Checks that a backup without a key is refused, then takes an encrypted one and checks that no data in it
   is readable.
2. Checks that a restore over the live database is refused.
3. Destroys the database volume.
4. Checks that a wrong key, no key, a tampered dump, and a tampered dump with a matching new checksum are all refused
   and leave the database empty.
5. Restores into a fresh database and checks it against the manifest.
6. Starts the application on the restored data and checks that the data, the schema version and the audit chain are
   intact, that audit events still cannot be deleted, and that row-level security is active again (a restore does not
   bring back the restricted role's rights; the application sets them up when it starts).

Not in place yet:

- **No schedule in this repository.** The hosted database depends on the laptop task above, which this repository's CI
  does not test, and on that laptop being available.
- **No off-site copy.** That needs storage, which is an owner decision (no paid service).
- **No rehearsed restore of the hosted database**, neither from a backup nor to a point in time.
- **No point-in-time recovery of our own.** WAL archiving is not set up: these scripts restore to the moment of a dump
  only. For the hosted database, Neon's history is the only option.
- **No regional DR (PLT-08).** There is a single database and a single region.
