package com.laborlaw.ragkbdemo.db;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class FlywayMigrationContractTest {

    private static final Path MIGRATIONS =
            Path.of("src/main/resources/db/migration");
    private static final Pattern DESTRUCTIVE_SQL = Pattern.compile(
            "(?im)^\\s*(DROP\\s+(DATABASE|TABLE)|TRUNCATE\\s+TABLE|DELETE\\s+FROM)\\b"
    );
    private static final Pattern QA_ANSWER_PUBLIC_ID_BACKFILL = Pattern.compile(
            "(?is)UPDATE\\s+`qa_answer`\\s+SET\\s+`public_id`\\s*=\\s*UPPER\\s*\\(\\s*"
                    + "SUBSTRING\\s*\\(\\s*REPLACE\\s*\\(\\s*UUID\\s*\\(\\s*\\)\\s*,\\s*'-'\\s*,\\s*''\\s*\\)"
                    + "\\s*,\\s*1\\s*,\\s*26\\s*\\)\\s*\\)\\s*WHERE\\s+`public_id`\\s+IS\\s+NULL\\s*;"
    );
    private static final Pattern QA_PROMPT_ID_LOOKUP = Pattern.compile(
            "(?is)SET\\s+@prompt_id\\s*=\\s*\\(\\s*SELECT\\s+`id`\\s+FROM\\s+`ai_prompt`\\s+"
                    + "WHERE\\s+`prompt_code`\\s*=\\s*'LABOR_LAW_QA'\\s*\\)\\s*;"
    );
    private static final Pattern QA_PROMPT_VERSION_INSERT = Pattern.compile(
            "(?is)INSERT\\s+INTO\\s+`ai_prompt_version`\\s*\\(\\s*`prompt_id`\\s*,\\s*`version_no`\\s*,\\s*"
                    + "`template_text`\\s*,\\s*`variables_schema`\\s*,\\s*`model_parameters`\\s*,\\s*"
                    + "`content_sha256`\\s*,\\s*`status`\\s*\\)\\s*VALUES\\s*\\(\\s*@prompt_id\\s*,\\s*'v1\\.1'\\s*,\\s*"
                    + "@template\\s*,\\s*'(?:''|[^';])*'\\s*,\\s*'(?:''|[^';])*'\\s*,\\s*"
                    + "SHA2\\s*\\(\\s*@template\\s*,\\s*256\\s*\\)\\s*,\\s*'ACTIVE'\\s*\\)\\s*;"
    );
    private static final Pattern QA_PROMPT_ACTIVATION = Pattern.compile(
            "(?is)UPDATE\\s+`ai_prompt`\\s+AS\\s+p\\s+JOIN\\s+`ai_prompt_version`\\s+AS\\s+pv\\s+ON\\s+"
                    + "pv\\.`prompt_id`\\s*=\\s*p\\.`id`\\s+AND\\s+pv\\.`version_no`\\s*=\\s*'v1\\.1'\\s+"
                    + "SET\\s+p\\.`current_version_id`\\s*=\\s*pv\\.`id`\\s*,\\s*p\\.`status`\\s*=\\s*'ACTIVE'\\s+"
                    + "WHERE\\s+p\\.`prompt_code`\\s*=\\s*'LABOR_LAW_QA'\\s*;"
    );

    @Test
    void migrationFilesHaveExpectedOrder() throws IOException {
        List<String> names;
        assertThat(MIGRATIONS).exists().isDirectory();
        try (var paths = Files.list(MIGRATIONS)) {
            names = paths.filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }

        assertThat(names).containsExactly(
                "V1__knowledge_and_legacy_index_schema.sql",
                "V2__qa_and_ai_schema.sql",
                "V3__cross_domain_constraints_and_seed.sql",
                "V4__legacy_knowledge_ingestion_bridge.sql",
                "V5__qa_public_ids_and_session_access.sql",
                "V6__activate_structured_qa_prompt.sql"
        );
    }

    @Test
    void v5AddsQaPublicIdentifiersAndSessionAccessHashes() throws IOException {
        String v5 = Files.readString(
                MIGRATIONS.resolve("V5__qa_public_ids_and_session_access.sql"),
                StandardCharsets.UTF_8);

        assertThat(v5)
                .contains("ADD COLUMN `access_token_hash` CHAR(64) NULL")
                .contains("ADD COLUMN `public_id` CHAR(26) NULL")
                .contains("MODIFY COLUMN `public_id` CHAR(26) NOT NULL")
                .contains("UNIQUE KEY `uk_qa_answer_public_id` (`public_id`)");

        Matcher backfill = QA_ANSWER_PUBLIC_ID_BACKFILL.matcher(v5);
        assertThat(backfill.find()).as("V5 public ID backfill statement").isTrue();
        assertThat(v5.indexOf("MODIFY COLUMN `public_id` CHAR(26) NOT NULL"))
                .isGreaterThan(backfill.end());
    }

    @Test
    void v6ActivatesStructuredQaPrompt() throws IOException {
        String v6 = Files.readString(
                MIGRATIONS.resolve("V6__activate_structured_qa_prompt.sql"),
                StandardCharsets.UTF_8);

        Matcher promptLookup = QA_PROMPT_ID_LOOKUP.matcher(v6);
        assertThat(promptLookup.find()).as("V6 LABOR_LAW_QA prompt lookup").isTrue();

        Matcher promptVersionInsert = QA_PROMPT_VERSION_INSERT.matcher(v6);
        assertThat(promptVersionInsert.find()).as("V6 bound prompt version insert").isTrue();

        Matcher promptActivation = QA_PROMPT_ACTIVATION.matcher(v6);
        assertThat(promptActivation.find()).as("V6 prompt activation statement").isTrue();
        assertThat(promptActivation.start()).isGreaterThan(promptVersionInsert.end());
    }

    @Test
    void v4AddsNonDestructiveLegacyImportBridge() throws IOException {
        String sql = Files.readString(
                MIGRATIONS.resolve("V4__legacy_knowledge_ingestion_bridge.sql"),
                StandardCharsets.UTF_8);

        assertThat(sql)
                .contains("CREATE TABLE `kb_legacy_import_link`")
                .contains("UNIQUE KEY `uk_legacy_import_legacy` (`legacy_document_id`)")
                .contains("UNIQUE KEY `uk_legacy_import_document` (`document_id`)")
                .contains("FOREIGN KEY (`legacy_document_id`) REFERENCES `legal_document` (`id`) ON DELETE RESTRICT")
                .contains("FOREIGN KEY (`document_id`) REFERENCES `kb_document` (`id`) ON DELETE CASCADE");
        assertThat(DESTRUCTIVE_SQL.matcher(sql).find()).isFalse();
    }

    @Test
    void runtimeMigrationsContainNoDestructiveStatements() throws IOException {
        assertThat(MIGRATIONS).exists().isDirectory();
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
        assertThat(MIGRATIONS).exists().isDirectory();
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
