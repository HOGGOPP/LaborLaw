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
    private static final Pattern SQL_BLOCK_COMMENT = Pattern.compile("(?s)/\\*.*?\\*/");
    private static final Pattern SQL_LINE_COMMENT = Pattern.compile("(?m)(?:--|#)[^\\r\\n]*$");
    private static final Pattern QA_SESSION_ACCESS_TOKEN_HASH_ADD = Pattern.compile(
            "(?is)ALTER\\s+TABLE\\s+`qa_session`\\s+ADD\\s+COLUMN\\s+`access_token_hash`\\s+"
                    + "CHAR\\s*\\(\\s*64\\s*\\)\\s+NULL\\s+AFTER\\s+`account_id`\\s*;"
    );
    private static final Pattern QA_ANSWER_PUBLIC_ID_ADD = Pattern.compile(
            "(?is)ALTER\\s+TABLE\\s+`qa_answer`\\s+ADD\\s+COLUMN\\s+`public_id`\\s+"
                    + "CHAR\\s*\\(\\s*26\\s*\\)\\s+NULL\\s+AFTER\\s+`id`\\s*;"
    );
    private static final Pattern QA_ANSWER_PUBLIC_ID_BACKFILL = Pattern.compile(
            "(?is)UPDATE\\s+`qa_answer`\\s+SET\\s+`public_id`\\s*=\\s*UPPER\\s*\\(\\s*"
                    + "SUBSTRING\\s*\\(\\s*REPLACE\\s*\\(\\s*UUID\\s*\\(\\s*\\)\\s*,\\s*'-'\\s*,\\s*''\\s*\\)"
                    + "\\s*,\\s*1\\s*,\\s*26\\s*\\)\\s*\\)\\s*WHERE\\s+`public_id`\\s+IS\\s+NULL\\s*;"
    );
    private static final Pattern QA_ANSWER_PUBLIC_ID_FINALIZE = Pattern.compile(
            "(?is)ALTER\\s+TABLE\\s+`qa_answer`\\s+MODIFY\\s+COLUMN\\s+`public_id`\\s+"
                    + "CHAR\\s*\\(\\s*26\\s*\\)\\s+NOT\\s+NULL\\s*,\\s*ADD\\s+UNIQUE\\s+KEY\\s+"
                    + "`uk_qa_answer_public_id`\\s*\\(\\s*`public_id`\\s*\\)\\s*;"
    );
    private static final String STRUCTURED_QA_TEMPLATE = "你是劳动合同法律信息助手。只能依据用户消息中提供的编号证据回答。证据编号格式为 [1]、[2]。不得编造法规、条款、来源、事实或胜诉承诺。只返回符合指定 JSON Schema 的 JSON。CONCLUSION 和 LEGAL_BASIS 类型的每条 claim 必须填写至少一个 citationNos，且编号必须来自本次证据。依据不足时保持谨慎，不得用常识补足。固定免责声明由应用添加，不要在输出中生成免责声明。";
    private static final Pattern QA_PROMPT_ID_LOOKUP = Pattern.compile(
            "(?is)SET\\s+@prompt_id\\s*=\\s*\\(\\s*SELECT\\s+`id`\\s+FROM\\s+`ai_prompt`\\s+"
                    + "WHERE\\s+`prompt_code`\\s*=\\s*'LABOR_LAW_QA'\\s*\\)\\s*;"
    );
    private static final Pattern QA_PROMPT_TEMPLATE_ASSIGNMENT = Pattern.compile(
            "(?is)SET\\s+@template\\s*=\\s*'" + Pattern.quote(STRUCTURED_QA_TEMPLATE) + "'\\s*;"
    );
    private static final Pattern QA_PROMPT_VERSION_INSERT = Pattern.compile(
            "(?is)INSERT\\s+INTO\\s+`ai_prompt_version`\\s*\\(\\s*`prompt_id`\\s*,\\s*`version_no`\\s*,\\s*"
                    + "`template_text`\\s*,\\s*`variables_schema`\\s*,\\s*`model_parameters`\\s*,\\s*"
                    + "`content_sha256`\\s*,\\s*`status`\\s*\\)\\s*VALUES\\s*\\(\\s*@prompt_id\\s*,\\s*'v1\\.1'\\s*,\\s*"
                    + "@template\\s*,\\s*'\\s*\\{\\s*\"question\"\\s*:\\s*\\{\\s*\"type\"\\s*:\\s*\"string\"\\s*\\}\\s*,\\s*"
                    + "\"context\"\\s*:\\s*\\{\\s*\"type\"\\s*:\\s*\"array\"\\s*,\\s*\"items\"\\s*:\\s*"
                    + "\\{\\s*\"type\"\\s*:\\s*\"string\"\\s*\\}\\s*\\}\\s*\\}\\s*'\\s*,\\s*"
                    + "'\\s*\\{\\s*\"temperature\"\\s*:\\s*0\\.1\\s*,\\s*\"max_tokens\"\\s*:\\s*2000\\s*\\}\\s*'\\s*,\\s*"
                    + "SHA2\\s*\\(\\s*@template\\s*,\\s*256\\s*\\)\\s*,\\s*'ACTIVE'\\s*\\)\\s*;"
    );
    private static final Pattern QA_PROMPT_ACTIVATION = Pattern.compile(
            "(?is)UPDATE\\s+`ai_prompt`\\s+AS\\s+p\\s+JOIN\\s+`ai_prompt_version`\\s+AS\\s+pv\\s+ON\\s+"
                    + "pv\\.`prompt_id`\\s*=\\s*p\\.`id`\\s+AND\\s+pv\\.`version_no`\\s*=\\s*'v1\\.1'\\s+"
                    + "SET\\s+p\\.`current_version_id`\\s*=\\s*pv\\.`id`\\s*,\\s*p\\.`status`\\s*=\\s*'ACTIVE'\\s+"
                    + "WHERE\\s+p\\.`prompt_code`\\s*=\\s*'LABOR_LAW_QA'\\s*;"
    );

    private static String stripSqlComments(String sql) {
        return SQL_LINE_COMMENT.matcher(SQL_BLOCK_COMMENT.matcher(sql).replaceAll(""))
                .replaceAll("");
    }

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

        String executableV5 = stripSqlComments(v5);

        Matcher sessionAccessTokenAdd = QA_SESSION_ACCESS_TOKEN_HASH_ADD.matcher(executableV5);
        assertThat(sessionAccessTokenAdd.find()).as("V5 session access-token hash ALTER").isTrue();

        Matcher answerPublicIdAdd = QA_ANSWER_PUBLIC_ID_ADD.matcher(executableV5);
        assertThat(answerPublicIdAdd.find()).as("V5 answer public-ID ALTER").isTrue();
        assertThat(answerPublicIdAdd.start()).isGreaterThan(sessionAccessTokenAdd.end());

        Matcher backfill = QA_ANSWER_PUBLIC_ID_BACKFILL.matcher(executableV5);
        assertThat(backfill.find()).as("V5 public ID backfill statement").isTrue();
        assertThat(backfill.start()).isGreaterThan(answerPublicIdAdd.end());

        Matcher answerPublicIdFinalize = QA_ANSWER_PUBLIC_ID_FINALIZE.matcher(executableV5);
        assertThat(answerPublicIdFinalize.find()).as("V5 public-ID finalization ALTER").isTrue();
        assertThat(answerPublicIdFinalize.start()).isGreaterThan(backfill.end());
    }

    @Test
    void v6ActivatesStructuredQaPrompt() throws IOException {
        String v6 = Files.readString(
                MIGRATIONS.resolve("V6__activate_structured_qa_prompt.sql"),
                StandardCharsets.UTF_8);

        String executableV6 = stripSqlComments(v6);

        Matcher promptLookup = QA_PROMPT_ID_LOOKUP.matcher(executableV6);
        assertThat(promptLookup.find()).as("V6 LABOR_LAW_QA prompt lookup").isTrue();

        Matcher templateAssignment = QA_PROMPT_TEMPLATE_ASSIGNMENT.matcher(executableV6);
        assertThat(templateAssignment.find()).as("V6 exact structured template assignment").isTrue();
        assertThat(templateAssignment.start()).isGreaterThan(promptLookup.end());

        Matcher promptVersionInsert = QA_PROMPT_VERSION_INSERT.matcher(executableV6);
        assertThat(promptVersionInsert.find()).as("V6 exact prompt version insert").isTrue();
        assertThat(promptVersionInsert.start()).isGreaterThan(templateAssignment.end());

        Matcher promptActivation = QA_PROMPT_ACTIVATION.matcher(executableV6);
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
