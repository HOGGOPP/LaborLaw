# MySQL Setup

## Current Backend Defaults

The backend reads MySQL settings from environment variables and falls back to:

```text
DB_URL=jdbc:mysql://127.0.0.1:3306/legal_contract_assistant?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true
DB_USERNAME=root
DB_PASSWORD=
```

Port `3306` is currently planned for MySQL. Do not run another database on this port.

## Local Portable MySQL

If a project-local MySQL ZIP install is available, its expected location is:

```text
.local/mysql/mysql-8.4.10-winx64
```

The expected local runtime config is:

```text
.local/mysql/my.ini
```

`.local/` is ignored by Git and should not be committed. Start it with:

```powershell
.\scripts\start-local-mysql.ps1
```

The launcher writes a BOM-free `my.ini`, waits for `.local/run/mysql-server.pid`,
and records that actual listener/server PID rather than the transient Windows
launcher PID. The shared stop workflow refuses to stop a process unless its
executable, command line, project root, and start time still match the record.

Do not assume that the root account has an empty password. Set `DB_USERNAME` and
`DB_PASSWORD` for the local account you actually created.

## Create an Empty Database

After MySQL 8 is installed and running, create an empty database:

```sql
CREATE DATABASE legal_contract_assistant
  CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;
```

## Run Flyway

Run from the repository root. Enter the database credentials at the prompt so
the password stays out of command history. Use a dedicated PowerShell session
and close it after verification.

```powershell
$env:DB_URL="jdbc:mysql://127.0.0.1:3306/legal_contract_assistant?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true"
$credential = Get-Credential -Message 'Local MySQL account'
$env:DB_USERNAME = $credential.UserName
$env:DB_PASSWORD = $credential.GetNetworkCredential().Password
mvn -f backend/pom.xml spring-boot:run
```

Spring Boot runs the versioned migrations in
`backend/src/main/resources/db/migration`. SQL initialization is disabled, so
`backend/src/main/resources/db/init.sql` is no longer part of the runtime path.

## Verify Migrations

```powershell
$previousMySqlPassword = $env:MYSQL_PWD
try {
    $env:MYSQL_PWD = $env:DB_PASSWORD
    & .\.local\mysql\mysql-8.4.10-winx64\bin\mysql.exe `
      --protocol=TCP --host=127.0.0.1 --port=3306 `
      --user=$env:DB_USERNAME --database=legal_contract_assistant `
      --execute="SELECT installed_rank, version, description, success FROM flyway_schema_history ORDER BY installed_rank; SHOW TABLES;"
} finally {
    $env:MYSQL_PWD = $previousMySqlPassword
}
```

The history should contain successful V1–V7 rows. `MYSQL_PWD` keeps the password
out of the process command line for this local diagnostic; do not print it or
persist it in another file.

## Existing Non-Empty Databases

`FLYWAY_BASELINE_ON_MIGRATE` defaults to `false`. Do not enable it merely to
silence a migration error. Back up the database, compare every existing table
and constraint with V1–V7, and prepare a schema-specific migration before
adopting Flyway.

`backend/db/init.sql` is an **Archived, incomplete, non-canonical historical design snapshot**.
**Flyway V1-V7 is the sole runtime schema authority.** The snapshot contains
destructive statements and must not be executed in any environment.

## Notes For Later Data Import

- Put legal documents into `kb_document`.
- Put split text fragments into `kb_chunk_ref`; Elasticsearch holds searchable chunk content.
- Keep source title, source URL, publication date, jurisdiction, and effective status for citation traceability.
- Do not store personal sensitive data in the public knowledge base.
The portable workflow runs migrations before local import. The importer is
available only when `LOCAL_KNOWLEDGE_IMPORT_ENABLED=true`; it is not a
production ingestion endpoint. Its current eight manifest sources use stable
`local-json:*` identities, and V7 enforces their uniqueness.
