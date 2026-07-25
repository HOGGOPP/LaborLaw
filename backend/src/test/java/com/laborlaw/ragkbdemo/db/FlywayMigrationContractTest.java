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
                .contains("UPDATE `qa_answer`")
                .contains("SET `public_id` = UPPER(SUBSTRING(REPLACE(UUID(), '-', ''), 1, 26))")
                .contains("WHERE `public_id` IS NULL")
                .contains("MODIFY COLUMN `public_id` CHAR(26) NOT NULL")
                .contains("UNIQUE KEY `uk_qa_answer_public_id` (`public_id`)");

        assertThat(v5.indexOf("MODIFY COLUMN `public_id` CHAR(26) NOT NULL"))
                .isGreaterThan(v5.indexOf("UPDATE `qa_answer`"));
    }

    @Test
    void v6ActivatesStructuredQaPrompt() throws IOException {
        String v6 = Files.readString(
                MIGRATIONS.resolve("V6__activate_structured_qa_prompt.sql"),
                StandardCharsets.UTF_8);

        assertThat(v6)
                .contains("SET @prompt_id = (")
                .contains("SELECT `id` FROM `ai_prompt`")
                .contains("WHERE `prompt_code` = 'LABOR_LAW_QA'")
                .contains("INSERT INTO `ai_prompt_version`")
                .containsPattern("(?s)INSERT\\s+INTO\\s+`ai_prompt_version`\\s*\\([^)]*\\)\\s*VALUES\\s*\\(\\s*@prompt_id\\s*,\\s*'v1\\.1'\\s*,.*?,\\s*'ACTIVE'\\s*\\)")
                .contains("UPDATE `ai_prompt` AS p")
                .contains("ON pv.`prompt_id` = p.`id` AND pv.`version_no` = 'v1.1'")
                .contains("SET p.`current_version_id` = pv.`id`, p.`status` = 'ACTIVE'")
                .contains("WHERE p.`prompt_code` = 'LABOR_LAW_QA';");

        assertThat(v6.indexOf("UPDATE `ai_prompt` AS p"))
                .isGreaterThan(v6.indexOf("INSERT INTO `ai_prompt_version`"));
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
