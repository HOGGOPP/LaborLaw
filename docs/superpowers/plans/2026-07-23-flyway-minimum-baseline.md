# Flyway Minimum Database Baseline Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace unsafe default credentials and the conflicting runtime SQL initializer with a non-destructive Flyway baseline that supports current knowledge/index APIs and the next real QA milestone.

**Architecture:** Spring Boot owns schema evolution through Flyway migrations under `classpath:db/migration`; `backend/db/init.sql` remains a full reference for clean-room/manual review only. Three ordered migrations create the minimum knowledge/legacy-index domain, QA/AI domain, then cyclic constraints and deterministic seed data. Existing non-empty databases are never auto-baselined or altered without a backup and schema-specific migration review.

**Tech Stack:** Java 17, Spring Boot 3.5.3, Maven, Flyway, MySQL 8, MyBatis-Plus, JUnit 5

## Global Constraints

- Work only in `D:\AI_project\LaborLaw-import-wy-core`.
- Preserve existing uncommitted `README.md`, `docs/superpowers/specs/2026-07-18-labor-law-database-design.md`, and `docs/next-conversation-prompt.md`; inspect before editing and never overwrite unrelated user content.
- Keep `origin` pointing only to `https://github.com/HOGGOPP/LaborLaw.git`.
- Do not push, merge into `main`, delete branches, or modify `D:\AI_project\LaborLawAI-team`.
- Do not commit real passwords, tokens, API keys, `.env`, `application-local.yml`, IDE state, dependencies, logs, or build output.
- Flyway runtime migrations must not contain `DROP DATABASE`, `DROP TABLE`, `TRUNCATE`, or `DELETE FROM`.
- `spring.flyway.baseline-on-migrate` defaults to `false`; an existing database requires backup and explicit schema review.
- Use current code, current SQL, and fresh test output as evidence; historical test counts are not completion proof.

---

## File Map

- Modify `backend/pom.xml`: add Flyway core and MySQL database support.
- Modify `backend/src/main/resources/application.yml`: safe configuration defaults, disable legacy SQL initialization, and enable guarded Flyway validation.
- Modify `backend/src/main/resources/application-local.example.yml`: sanitized local override examples.
- Create `backend/src/main/resources/db/migration/V1__knowledge_and_legacy_index_schema.sql`: core knowledge/version/job/chunk tables plus current legal index tables.
- Create `backend/src/main/resources/db/migration/V2__qa_and_ai_schema.sql`: minimum identity, taxonomy, QA messages/answers/citations, prompts, and generation runs.
- Create `backend/src/main/resources/db/migration/V3__cross_domain_constraints_and_seed.sql`: cyclic/composite foreign keys and idempotent deterministic seeds.
- Delete `backend/src/main/resources/db/init.sql`: remove the conflicting runtime initializer after migrations cover its live tables.
- Create `backend/src/test/java/com/laborlaw/ragkbdemo/config/SafeConfigurationDefaultsTest.java`: prevent credential regressions.
- Create `backend/src/test/java/com/laborlaw/ragkbdemo/db/FlywayMigrationContractTest.java`: verify migration order, required tables, and absence of destructive statements.
- Modify `README.md`: document Flyway startup, empty-database initialization, and guarded existing-database handling while preserving user changes.
- Modify `docs/mysql-setup.md`: replace manual runtime initialization with Flyway instructions.
- Modify `docs/next-conversation-prompt.md`: only after implementation, update verification results and next milestone without overwriting unrelated notes.

### Task 1: Lock Down Configuration Defaults

**Files:**
- Modify: `backend/src/main/resources/application.yml`
- Modify: `backend/src/main/resources/application-local.example.yml`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/config/SafeConfigurationDefaultsTest.java`
- Test: `backend/src/test/java/com/laborlaw/ragkbdemo/config/SafeConfigurationDefaultsTest.java`

**Interfaces:**
- Consumes: current environment keys `DB_*`, `OPENAI_*`, `RAG_AI_*`, `ADMIN_ACCOUNTS`, and `ADMIN_API_TOKEN`
- Produces: safe defaults that later Flyway tasks can use without embedding credentials

- [ ] **Step 1: Write the failing configuration regression test**

Create `SafeConfigurationDefaultsTest.java`:

```java
package com.laborlaw.ragkbdemo.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SafeConfigurationDefaultsTest {

    private static final Path MAIN_CONFIG =
            Path.of("src/main/resources/application.yml");
    private static final Path LOCAL_EXAMPLE =
            Path.of("src/main/resources/application-local.example.yml");

    @Test
    void trackedConfigurationDoesNotContainUnsafeCredentialDefaults() throws IOException {
        String trackedConfiguration = Files.readString(MAIN_CONFIG, StandardCharsets.UTF_8)
                + "\n"
                + Files.readString(LOCAL_EXAMPLE, StandardCharsets.UTF_8);

        List<String> forbiddenValues = List.of(
                "DB_PASSWORD:12181168",
                "OPENAI_API_KEY:demo-key",
                "local-dev-admin-token"
        );

        assertThat(trackedConfiguration)
                .doesNotContain(forbiddenValues.toArray(String[]::new));
    }

    @Test
    void sensitivePropertiesUseEmptyEnvironmentFallbacks() throws IOException {
        String main = Files.readString(MAIN_CONFIG, StandardCharsets.UTF_8);

        assertThat(main)
                .contains("password: ${DB_PASSWORD:}")
                .contains("api-key: ${OPENAI_API_KEY:}")
                .contains("password: ${RAG_AI_ELASTICSEARCH_PASSWORD:}")
                .contains("api-key: ${RAG_AI_EMBEDDING_API_KEY:}")
                .contains("api-key: ${RAG_AI_CHAT_API_KEY:}")
                .contains("accounts: ${ADMIN_ACCOUNTS:}")
                .contains("token: ${ADMIN_API_TOKEN:}");
    }
}
```

- [ ] **Step 2: Run the test and confirm the current unsafe defaults fail it**

Run:

```powershell
cd D:\AI_project\LaborLaw-import-wy-core\backend
mvn -Dtest=SafeConfigurationDefaultsTest test
```

Expected: FAIL because tracked configuration still contains the current database password, demo model key, and development administrator token.

If `mvn` is unavailable, install Maven 3.8+ or add a reviewed Maven Wrapper before implementation; do not mark this step passed without a failing test run.

- [ ] **Step 3: Apply the safe main configuration**

Change the relevant values in `application.yml` to:

```yaml
spring:
  datasource:
    url: ${DB_URL:jdbc:mysql://localhost:3306/legal_contract_assistant?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true}
    username: ${DB_USERNAME:root}
    password: ${DB_PASSWORD:}
    driver-class-name: com.mysql.cj.jdbc.Driver
  sql:
    init:
      mode: never
  ai:
    openai:
      api-key: ${OPENAI_API_KEY:}
      base-url: ${OPENAI_BASE_URL:https://api.openai.com}
      embedding:
        options:
          model: ${OPENAI_EMBEDDING_MODEL:Qwen/Qwen3-Embedding-4B}

rag:
  ai:
    elasticsearch:
      url: ${RAG_AI_ELASTICSEARCH_URL:http://localhost:9200}
      username: ${RAG_AI_ELASTICSEARCH_USERNAME:}
      password: ${RAG_AI_ELASTICSEARCH_PASSWORD:}
    embedding:
      base-url: ${RAG_AI_EMBEDDING_BASE_URL:http://localhost:11434/v1}
      api-key: ${RAG_AI_EMBEDDING_API_KEY:}
      model: ${RAG_AI_EMBEDDING_MODEL:qwen3-embedding:4b}
      dimension: ${RAG_AI_EMBEDDING_DIMENSION:2560}
    chat:
      base-url: ${RAG_AI_CHAT_BASE_URL:http://localhost:11434/v1}
      api-key: ${RAG_AI_CHAT_API_KEY:}
      model: ${RAG_AI_CHAT_MODEL:qwen2.5:7b}

app:
  admin:
    accounts: ${ADMIN_ACCOUNTS:}
    token: ${ADMIN_API_TOKEN:}
```

Preserve the existing `server`, `mybatis-plus`, and unrelated settings. Remove the redundant top-level legacy `elasticsearch.uris` block only after confirming no current bean binds it.

- [ ] **Step 4: Sanitize the local example**

Keep the same environment keys in `application-local.example.yml`, with empty sensitive fallbacks and explanatory comments. Do not include a usable administrator token or database password.

- [ ] **Step 5: Run the regression test and existing configuration tests**

Run:

```powershell
mvn -Dtest=SafeConfigurationDefaultsTest,AdminAccountRegistryTest,AiPingServiceTest test
```

Expected: PASS. If existing tests depended on unsafe defaults, update their test-local properties rather than restoring tracked secrets.

- [ ] **Step 6: Commit the configuration unit**

```powershell
git add -- backend/src/main/resources/application.yml `
  backend/src/main/resources/application-local.example.yml `
  backend/src/test/java/com/laborlaw/ragkbdemo/config/SafeConfigurationDefaultsTest.java
git commit -m "security: remove unsafe configuration defaults"
```

### Task 2: Add Flyway Runtime and Migration Contract

**Files:**
- Modify: `backend/pom.xml`
- Modify: `backend/src/main/resources/application.yml`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/db/FlywayMigrationContractTest.java`
- Test: `backend/src/test/java/com/laborlaw/ragkbdemo/db/FlywayMigrationContractTest.java`

**Interfaces:**
- Consumes: safe datasource configuration from Task 1
- Produces: Flyway runtime settings and a static contract used to gate Tasks 3–4

- [ ] **Step 1: Add Flyway dependencies**

Add these dependencies immediately after the MySQL driver in `backend/pom.xml`; allow the Spring Boot parent to manage versions:

```xml
<dependency>
    <groupId>org.flywaydb</groupId>
    <artifactId>flyway-core</artifactId>
</dependency>

<dependency>
    <groupId>org.flywaydb</groupId>
    <artifactId>flyway-mysql</artifactId>
</dependency>
```

- [ ] **Step 2: Add guarded Flyway configuration**

Under `spring:` in `application.yml`, add:

```yaml
  flyway:
    enabled: ${FLYWAY_ENABLED:true}
    locations: classpath:db/migration
    validate-on-migrate: true
    clean-disabled: true
    baseline-on-migrate: ${FLYWAY_BASELINE_ON_MIGRATE:false}
    out-of-order: false
```

Do not set `baseline-on-migrate` to `true` in a tracked profile.

- [ ] **Step 3: Write the migration contract test**

Create `FlywayMigrationContractTest.java`:

```java
package com.laborlaw.ragkbdemo.db;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class FlywayMigrationContractTest {

    private static final Path MIGRATIONS =
            Path.of("src/main/resources/db/migration");
    private static final Pattern DESTRUCTIVE_SQL = Pattern.compile(
            "(?im)^\\s*(DROP\\s+(DATABASE|TABLE)|TRUNCATE\\s+TABLE|DELETE\\s+FROM)\\b"
    );

    @Test
    void migrationFilesHaveExpectedOrder() throws IOException {
        List<String> names;
        try (var paths = Files.list(MIGRATIONS)) {
            names = paths.filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }

        assertThat(names).containsExactly(
                "V1__knowledge_and_legacy_index_schema.sql",
                "V2__qa_and_ai_schema.sql",
                "V3__cross_domain_constraints_and_seed.sql"
        );
    }

    @Test
    void runtimeMigrationsContainNoDestructiveStatements() throws IOException {
        try (var paths = Files.list(MIGRATIONS)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                String sql = Files.readString(path, StandardCharsets.UTF_8);
                assertThat(DESTRUCTIVE_SQL.matcher(sql).find())
                        .as(path.getFileName().toString())
                        .isFalse();
            }
        }
    }

    @Test
    void migrationsCoverMinimumRuntimeTables() throws IOException {
        String allSql;
        try (var paths = Files.list(MIGRATIONS)) {
            allSql = paths.filter(Files::isRegularFile)
                    .sorted()
                    .map(path -> {
                        try {
                            return Files.readString(path, StandardCharsets.UTF_8);
                        } catch (IOException exception) {
                            throw new IllegalStateException(exception);
                        }
                    })
                    .reduce("", (left, right) -> left + "\n" + right);
        }

        assertThat(allSql).contains(
                "CREATE TABLE `kb_document`",
                "CREATE TABLE `kb_document_version`",
                "CREATE TABLE `kb_ingestion_job`",
                "CREATE TABLE `kb_chunk_ref`",
                "CREATE TABLE `legal_document`",
                "CREATE TABLE `legal_chunk`",
                "CREATE TABLE `qa_session`",
                "CREATE TABLE `qa_message`",
                "CREATE TABLE `qa_answer`",
                "CREATE TABLE `qa_answer_claim`",
                "CREATE TABLE `qa_answer_citation`",
                "CREATE TABLE `ai_generation_run`"
        );
    }
}
```

- [ ] **Step 4: Run the contract test and confirm it fails because migrations are absent**

Run:

```powershell
mvn -Dtest=FlywayMigrationContractTest test
```

Expected: FAIL because `db/migration` and the three ordered scripts do not exist.

- [ ] **Step 5: Commit Flyway configuration and the failing contract**

Do not commit a deliberately failing branch checkpoint. Continue immediately through Tasks 3–4, then commit the complete migration unit after the contract passes.

### Task 3: Create Knowledge and Current Index Migration

**Files:**
- Create: `backend/src/main/resources/db/migration/V1__knowledge_and_legacy_index_schema.sql`
- Test: `backend/src/test/java/com/laborlaw/ragkbdemo/db/FlywayMigrationContractTest.java`

**Interfaces:**
- Consumes: exact approved definitions in `backend/db/init.sql`
- Produces: tables required by `KnowledgeDocument`, `KbChunkRef`, `LegalDocument`, and `LegalChunk`

- [ ] **Step 1: Build V1 from the approved schema**

Create `V1__knowledge_and_legacy_index_schema.sql` by copying these complete `CREATE TABLE` blocks from `backend/db/init.sql`, removing only preceding `DROP TABLE` statements:

- `file_object`: source lines 267–285.
- `kb_document`: source lines 288–308.
- `kb_document_version`: source lines 310–339.
- `kb_ingestion_job`: source lines 341–370.
- `kb_chunk_ref`: source lines 373–396.
- `legal_document`: source lines 398–413.
- `legal_chunk`: source lines 415–436.

Preserve table options, indexes, comments, foreign keys, `DATETIME(3)`, unsigned numeric types, and `utf8mb4_unicode_ci`.

Do not copy:

- `CREATE DATABASE` or `USE`.
- Any `DROP` statement.
- The cyclic `kb_document.current_version_id` foreign key; Task 4 adds it after all referenced tables exist.
- The old `kb_chunk` table, because no current Entity or Mapper uses it.

- [ ] **Step 2: Verify V1 matches current Entity mappings**

Run:

```powershell
rg -n "@TableName|private " backend/src/main/java/com/laborlaw/ragkbdemo/entity/KnowledgeDocument.java `
  backend/src/main/java/com/laborlaw/ragkbdemo/entity/KbChunkRef.java `
  backend/src/main/java/com/laborlaw/ragkbdemo/entity/LegalDocument.java `
  backend/src/main/java/com/laborlaw/ragkbdemo/entity/LegalChunk.java
rg -n "CREATE TABLE|public_id|document_type|current_version_id|chunk_key|group_code|raw_text" `
  backend/src/main/resources/db/migration/V1__knowledge_and_legacy_index_schema.sql
```

Expected: every mapped Entity property has a corresponding snake_case column. The `legal_*` tables remain temporarily compatible with the existing index API.

- [ ] **Step 3: Confirm the contract progresses but still fails for V2/V3**

Run:

```powershell
mvn -Dtest=FlywayMigrationContractTest test
```

Expected: FAIL because V2/V3 and QA/AI tables are not yet present; no destructive SQL assertion should fail.

### Task 4: Create QA/AI Migration, Cross-Domain Constraints, and Seeds

**Files:**
- Create: `backend/src/main/resources/db/migration/V2__qa_and_ai_schema.sql`
- Create: `backend/src/main/resources/db/migration/V3__cross_domain_constraints_and_seed.sql`
- Test: `backend/src/test/java/com/laborlaw/ragkbdemo/db/FlywayMigrationContractTest.java`

**Interfaces:**
- Consumes: V1 knowledge/version/chunk tables
- Produces: complete minimum schema for current QA queries and the next `/api/qa/ask` milestone

- [ ] **Step 1: Build V2 from approved schema blocks**

Copy these complete `CREATE TABLE` blocks from `backend/db/init.sql`, removing all preceding `DROP TABLE` statements:

1. `sys_account`: lines 15–32, required by nullable `qa_session.account_id`.
2. `qa_topic`: lines 124–138.
3. `qa_session`: lines 141–159.
4. `qa_message`: lines 162–180.
5. `qa_answer`: lines 189–214.
6. `qa_answer_claim`: lines 217–231.
7. `qa_answer_citation`: lines 234–255.
8. `ai_prompt`: lines 518–532.
9. `ai_prompt_version`: lines 535–554.
10. `ai_generation_run`: lines 557–588.

Preserve creation order exactly because foreign keys depend on earlier tables.

Do not add role/menu/feedback/audit/purge tables in this milestone.

- [ ] **Step 2: Build V3 cross-domain constraints**

Start `V3__cross_domain_constraints_and_seed.sql` with the approved constraints:

```sql
ALTER TABLE `kb_document`
    ADD CONSTRAINT `fk_doc_current_version`
    FOREIGN KEY (`current_version_id`, `id`)
    REFERENCES `kb_document_version` (`id`, `document_id`)
    ON DELETE RESTRICT;

ALTER TABLE `ai_prompt`
    ADD CONSTRAINT `fk_prompt_current_version`
    FOREIGN KEY (`current_version_id`, `id`)
    REFERENCES `ai_prompt_version` (`id`, `prompt_id`)
    ON DELETE RESTRICT;

ALTER TABLE `qa_answer_citation`
    ADD CONSTRAINT `fk_citation_chunk`
    FOREIGN KEY (`chunk_ref_id`, `document_version_id`)
    REFERENCES `kb_chunk_ref` (`id`, `document_version_id`)
    ON DELETE RESTRICT;
```

- [ ] **Step 3: Add deterministic topic and prompt seeds**

Copy the `qa_topic`, `ai_prompt`, and `ai_prompt_version` seed data from `backend/db/init.sql` lines 664–731, with these changes:

- Remove session-local assumptions that are unnecessary to a clean one-time Flyway migration.
- Keep stable unique keys `topic_code`, `prompt_code`, `version_no`, and `content_sha256`.
- Set `ai_prompt.current_version_id` only after inserting the prompt version.
- Do not insert any account, password hash, administrator token, or real user data.

The final update must be:

```sql
UPDATE `ai_prompt` AS p
JOIN `ai_prompt_version` AS pv
  ON pv.`prompt_id` = p.`id`
 AND pv.`version_no` = 'v1.0'
SET p.`current_version_id` = pv.`id`,
    p.`status` = 'ACTIVE'
WHERE p.`prompt_code` = 'LABOR_LAW_QA';
```

- [ ] **Step 4: Run the migration contract test**

Run:

```powershell
mvn -Dtest=FlywayMigrationContractTest test
```

Expected: PASS for exact migration ordering, minimum table coverage, and destructive statement prohibition.

- [ ] **Step 5: Run current mapper/service tests**

Run:

```powershell
mvn -Dtest=KnowledgeDocumentControllerTest,ReadOnlyQueryControllerTest,LegalDocumentIndexControllerTest test
```

Expected: PASS. These Mock-oriented tests do not prove MySQL syntax execution; record that distinction.

- [ ] **Step 6: Commit the complete migration unit**

```powershell
git add -- backend/pom.xml `
  backend/src/main/resources/application.yml `
  backend/src/main/resources/db/migration `
  backend/src/test/java/com/laborlaw/ragkbdemo/db/FlywayMigrationContractTest.java
git commit -m "feat: add Flyway minimum database baseline"
```

### Task 5: Retire Conflicting Runtime SQL and Update Documentation

**Files:**
- Delete: `backend/src/main/resources/db/init.sql`
- Modify: `README.md`
- Modify: `docs/mysql-setup.md`
- Modify: `docs/next-conversation-prompt.md`
- Test: `backend/src/test/java/com/laborlaw/ragkbdemo/db/FlywayMigrationContractTest.java`

**Interfaces:**
- Consumes: passing Flyway contract and migrations from Tasks 1–4
- Produces: one documented runtime schema path and a truthful handoff to the QA milestone

- [ ] **Step 1: Remove the conflicting runtime initializer**

Delete only `backend/src/main/resources/db/init.sql`.

Keep `backend/db/init.sql` as the full reference design script, with a prominent documentation warning that it contains destructive clean-room operations and is not the application runtime migration path.

- [ ] **Step 2: Update README without overwriting user changes**

Before editing:

```powershell
git diff -- README.md
```

If content changes exist, preserve them and patch only database/configuration sections. Replace manual resource-script initialization with:

```markdown
## 数据库迁移

应用使用 Flyway 从 `backend/src/main/resources/db/migration` 执行版本化迁移。
对空数据库配置 `DB_URL`、`DB_USERNAME`、`DB_PASSWORD` 后启动应用即可。

`FLYWAY_BASELINE_ON_MIGRATE` 默认是 `false`。已有非空数据库必须先备份、比较
当前 schema 与迁移基线，再制定专用升级方案；不要直接启用 baseline 或运行
`backend/db/init.sql`。
```

Also document that missing model/administrator credentials leave those capabilities unavailable rather than silently using shared defaults.

- [ ] **Step 3: Update MySQL setup documentation**

In `docs/mysql-setup.md`, provide:

1. MySQL 8 prerequisite.
2. Creation of an empty database only, using a locally authenticated account.
3. Environment variables without example secret values.
4. `mvn spring-boot:run` as the Flyway execution point.
5. Query:

```sql
SELECT installed_rank, version, description, type, success
FROM flyway_schema_history
ORDER BY installed_rank;
```

6. Backup and schema-review instructions for existing databases.
7. Explicit warning against executing the destructive reference script on existing data.

- [ ] **Step 4: Validate against a disposable MySQL 8 database**

Use a new empty database dedicated to verification. Set credentials only in the current terminal or ignored local configuration:

```powershell
$env:DB_URL='jdbc:mysql://localhost:3306/legal_contract_assistant_flyway_test?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true'
$credential = Get-Credential -Message 'Enter the disposable local MySQL test account'
$env:DB_USERNAME=$credential.UserName
$env:DB_PASSWORD=$credential.GetNetworkCredential().Password
cd D:\AI_project\LaborLaw-import-wy-core\backend
mvn spring-boot:run
```

Expected:

- All three migrations succeed in order.
- `flyway_schema_history` contains V1, V2, and V3 with `success=1`.
- Restarting the application applies no migration again.

If no disposable MySQL/Maven environment is available, report this step as not executed. Do not replace it with a completion claim.

- [ ] **Step 5: Run full verification**

Run:

```powershell
cd D:\AI_project\LaborLaw-import-wy-core\backend
mvn test
mvn package -DskipTests

cd D:\AI_project\LaborLaw-import-wy-core\frontend
npm.cmd test -- --run
npm.cmd run build

cd D:\AI_project\LaborLaw-import-wy-core
git status --short
git ls-files | rg "(^|/)(target|node_modules|dist)(/|$)|(^|/)\.env$|application-local\.yml$"
rg -n "(12181168|demo-key|local-dev-admin-token)" backend/src/main/resources frontend/.env.example README.md
```

Expected:

- Backend tests pass and package succeeds.
- Frontend 22 or more tests pass and build succeeds.
- Tracked artifact scan returns no matches.
- Unsafe-default scan returns no matches.
- Pre-existing user changes remain present and are not included in feature commits unless explicitly reviewed.

- [ ] **Step 6: Update the handoff document**

Patch `docs/next-conversation-prompt.md` with:

- Exact migration filenames and table coverage.
- Fresh backend/frontend test and build results.
- Whether disposable MySQL validation ran.
- Remaining limitation: no Testcontainers until the later integration-testing milestone.
- Next recommended implementation: RAG data objects and retrieval gateway from Lesson 2.

Do not copy machine-specific credentials, log paths, or stale historical percentages.

- [ ] **Step 7: Commit the documentation and initializer retirement**

```powershell
git add -- backend/src/main/resources/db/init.sql README.md docs/mysql-setup.md docs/next-conversation-prompt.md
git commit -m "docs: make Flyway the database runtime path"
```

Before committing, inspect `git diff --cached` and unstage any unrelated user edits.

## Acceptance Matrix

| Requirement | Evidence |
|---|---|
| No unsafe tracked defaults | `SafeConfigurationDefaultsTest` and repository scan |
| One runtime migration path | `db/migration/V1..V3`, removed resource initializer |
| No destructive runtime SQL | `FlywayMigrationContractTest` |
| Current knowledge/index tables covered | V1 plus Entity-to-column review |
| Next QA milestone tables covered | V2 and V3 plus contract test |
| Existing DB protected | baseline disabled, README backup/review procedure |
| SQL executes on MySQL 8 | disposable database startup and `flyway_schema_history` |
| No regressions | full backend tests, frontend tests, and production builds |
| User work preserved | pre/post Git diff and staged-diff review |
