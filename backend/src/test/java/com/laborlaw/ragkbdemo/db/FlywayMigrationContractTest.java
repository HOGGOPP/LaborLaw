package com.laborlaw.ragkbdemo.db;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class FlywayMigrationContractTest {

    private static final Path MIGRATIONS =
            Path.of("src/main/resources/db/migration");
    private static final Path ARCHIVED_INIT = Path.of("db/init.sql");
    private static final Path README = Path.of("../README.md");
    private static final Path MYSQL_GUIDE = Path.of("../docs/mysql-setup.md");
    private static final Pattern DESTRUCTIVE_SQL = Pattern.compile(
            "(?im)^\\s*(DROP\\s+(DATABASE|TABLE)|TRUNCATE\\s+TABLE|DELETE\\s+FROM)\\b"
    );
    private static final Pattern SQL_BLOCK_COMMENT = Pattern.compile("(?s)/\\*.*?\\*/");
    private static final Pattern SQL_LINE_COMMENT = Pattern.compile("(?m)(?:--|#)[^\\r\\n]*$");
    private static final Pattern GLOBAL_GROUP_CODE_UNIQUE = Pattern.compile(
            "(?is)UNIQUE\\s+(?:KEY|INDEX)\\s+`[^`]+`\\s*"
                    + "\\(\\s*`group_code`\\s*\\)"
    );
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

    private static final Pattern QA_ANSWER_AGENT_TRACE_ADD = Pattern.compile(
            "(?is)ALTER\\s+TABLE\\s+`?qa_answer`?\\s+ADD\\s+COLUMN\\s+`?agent_trace`?\\s+JSON\\s+NULL\\s*;"
    );

private static List<String> executableStatements(String sql) {
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        char quote = 0;
        boolean lineComment = false;
        boolean blockComment = false;
        for (int index = 0; index < sql.length(); index++) {
            char currentChar = sql.charAt(index);
            char nextChar = index + 1 < sql.length() ? sql.charAt(index + 1) : 0;
            if (lineComment) {
                if (currentChar == '\n' || currentChar == '\r') {
                    lineComment = false;
                    current.append(' ');
                }
                continue;
            }
            if (blockComment) {
                if (currentChar == '*' && nextChar == '/') {
                    blockComment = false;
                    current.append(' ');
                    index++;
                }
                continue;
            }
            if (quote != 0) {
                current.append(currentChar);
                if (currentChar == quote) {
                    if ((quote == '\'' || quote == '"') && isEscapedByOddBackslashes(sql, index)) {
                        continue;
                    }
                    if (nextChar == quote) {
                        current.append(nextChar);
                        index++;
                    } else {
                        quote = 0;
                    }
                }
                continue;
            }
            if (currentChar == '-' && nextChar == '-') {
                lineComment = true;
                index++;
            } else if (currentChar == '#') {
                lineComment = true;
            } else if (currentChar == '/' && nextChar == '*') {
                blockComment = true;
                index++;
            } else if (currentChar == '\'' || currentChar == '"' || currentChar == '`') {
                quote = currentChar;
                current.append(currentChar);
            } else if (currentChar == ';') {
                current.append(currentChar);
                String statement = current.toString().trim();
                if (!statement.isEmpty()) {
                    statements.add(statement);
                }
                current.setLength(0);
            } else {
                current.append(currentChar);
            }
        }
        return statements;
    }

private static boolean isEscapedByOddBackslashes(String sql, int index) {
        int backslashes = 0;
        for (int cursor = index - 1; cursor >= 0 && sql.charAt(cursor) == '\\'; cursor--) {
            backslashes++;
        }
        return backslashes % 2 == 1;
    }

    private static int statementIndex(List<String> statements, Pattern pattern, String description) {
        for (int index = 0; index < statements.size(); index++) {
            if (pattern.matcher(statements.get(index)).matches()) {
                return index;
            }
        }
        throw new AssertionError(description + " is missing from executable statements");
    }

    @Test
    void archivedInitIsNonCanonicalAndContainsNoDefaultAccount() throws IOException {
        String init = Files.readString(ARCHIVED_INIT, StandardCharsets.UTF_8);
        String readme = Files.readString(README, StandardCharsets.UTF_8);
        String mysqlGuide = Files.readString(MYSQL_GUIDE, StandardCharsets.UTF_8);

        assertThat(init)
                .startsWith("-- ARCHIVED HISTORICAL DESIGN SNAPSHOT")
                .contains("Flyway V1-V8 is the sole runtime schema authority")
                .doesNotContainPattern("(?i)\\b(?:INSERT(?:\\s+IGNORE)?|REPLACE)\\s+INTO\\s+"
                        + "`?sys_account(?:_role)?\\b");
        assertThat(readme)
                .contains("Archived, incomplete, non-canonical historical design snapshot")
                .contains("Flyway V1-V8 is the sole runtime schema authority");
        assertThat(mysqlGuide)
                .contains("Archived, incomplete, non-canonical historical design snapshot")
                .contains("Flyway V1-V8 is the sole runtime schema authority");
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
                "V6__activate_structured_qa_prompt.sql",
                "V7__enforce_local_json_source_uniqueness.sql",
                "V8__add_qa_answer_agent_trace.sql"
        );
    }

    @Test
    void v8AddsNullableAgentTraceColumnToQaAnswerOnly() throws IOException {
        Path v8 = MIGRATIONS.resolve("V8__add_qa_answer_agent_trace.sql");
        assertThat(v8).exists().isRegularFile();

        String sql = Files.readString(v8, StandardCharsets.UTF_8);
        List<String> statements = executableStatements(sql);

        assertThat(statements).hasSize(1);
        assertThat(QA_ANSWER_AGENT_TRACE_ADD.matcher(statements.get(0)).matches()).isTrue();
        assertThat(sql).doesNotContainIgnoringCase("ai_generation_run")
                .doesNotContainIgnoringCase("retrieval_trace");
        assertThat(DESTRUCTIVE_SQL.matcher(sql).find()).isFalse();
    }

    @Test
    void v7UniquenessAppliesOnlyToLocalJsonSourceRows()
            throws IOException {
        Path v7 = MIGRATIONS.resolve(
                "V7__enforce_local_json_source_uniqueness.sql");
        assertThat(v7).exists().isRegularFile();

        String sql = Files.readString(v7, StandardCharsets.UTF_8);

        assertThat(sql)
                .contains("ALTER TABLE `legal_document`")
                .contains("ADD COLUMN `local_json_group_code` VARCHAR(64)")
                .contains("GENERATED ALWAYS AS")
                .contains("LEFT(`group_code`, 11) = 'local-json:'")
                .contains("ELSE NULL")
                .contains("UNIQUE KEY `uk_legal_document_local_json_group` (`local_json_group_code`)");
        assertThat(GLOBAL_GROUP_CODE_UNIQUE.matcher(sql).find())
                .as("V7 must not make every legal_document.group_code unique")
                .isFalse();
        assertThat(DESTRUCTIVE_SQL.matcher(sql).find()).isFalse();
    }

    @Test
    void v5AddsQaPublicIdentifiersAndSessionAccessHashes() throws IOException {
        String v5 = Files.readString(
                MIGRATIONS.resolve("V5__qa_public_ids_and_session_access.sql"),
                StandardCharsets.UTF_8);

        List<String> statements = executableStatements(v5);
        int sessionAccessTokenAdd = statementIndex(statements, QA_SESSION_ACCESS_TOKEN_HASH_ADD, "V5 session access-token hash ALTER");
        int answerPublicIdAdd = statementIndex(statements, QA_ANSWER_PUBLIC_ID_ADD, "V5 answer public-ID ALTER");
        int backfill = statementIndex(statements, QA_ANSWER_PUBLIC_ID_BACKFILL, "V5 public ID backfill statement");
        int answerPublicIdFinalize = statementIndex(statements, QA_ANSWER_PUBLIC_ID_FINALIZE, "V5 public-ID finalization ALTER");

        assertThat(answerPublicIdAdd).isGreaterThan(sessionAccessTokenAdd);
        assertThat(backfill).isGreaterThan(answerPublicIdAdd);
        assertThat(answerPublicIdFinalize).isGreaterThan(backfill);
    }

    @Test
    void v6ActivatesStructuredQaPrompt() throws IOException {
        String v6 = Files.readString(
                MIGRATIONS.resolve("V6__activate_structured_qa_prompt.sql"),
                StandardCharsets.UTF_8);

List<String> statements = executableStatements(v6);
        int promptLookup = statementIndex(statements, QA_PROMPT_ID_LOOKUP, "V6 LABOR_LAW_QA prompt lookup");
        int templateAssignment = statementIndex(statements, QA_PROMPT_TEMPLATE_ASSIGNMENT, "V6 exact structured template assignment");
        int promptVersionInsert = statementIndex(statements, QA_PROMPT_VERSION_INSERT, "V6 exact prompt version insert");
        int promptActivation = statementIndex(statements, QA_PROMPT_ACTIVATION, "V6 prompt activation statement");

        assertThat(templateAssignment).isGreaterThan(promptLookup);
        assertThat(promptVersionInsert).isGreaterThan(templateAssignment);
        assertThat(promptActivation).isGreaterThan(promptVersionInsert);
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
