# MySQL Setup

## Current Backend Defaults

The backend reads MySQL settings from environment variables and falls back to:

```text
DB_URL=jdbc:mysql://localhost:3306/legal_contract_assistant?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true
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

Set the connection environment variables and start the backend:

```powershell
$env:DB_URL="jdbc:mysql://localhost:3306/legal_contract_assistant?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true"
$env:DB_USERNAME="your_user"
$env:DB_PASSWORD="your_password"
cd backend
mvn spring-boot:run
```

Spring Boot runs the versioned migrations in
`backend/src/main/resources/db/migration`. SQL initialization is disabled, so
`backend/src/main/resources/db/init.sql` is no longer part of the runtime path.

## Verify Migrations

```powershell
mysql -u your_user -p -D legal_contract_assistant -e "SELECT installed_rank, version, description, success FROM flyway_schema_history ORDER BY installed_rank; SHOW TABLES;"
```

The history should contain successful V1, V2, and V3 rows.

## Existing Non-Empty Databases

`FLYWAY_BASELINE_ON_MIGRATE` defaults to `false`. Do not enable it merely to
silence a migration error. Back up the database, compare every existing table
and constraint with V1–V3, and prepare a schema-specific migration before
adopting Flyway.

`backend/db/init.sql` remains a design/reference script only. It contains
destructive statements and must not be executed against an existing database.

## Notes For Later Data Import

- Put legal documents into `kb_document`.
- Put split text fragments into `kb_chunk_ref`; Elasticsearch holds searchable chunk content.
- Keep source title, source URL, publication date, jurisdiction, and effective status for citation traceability.
- Do not store personal sensitive data in the public knowledge base.
