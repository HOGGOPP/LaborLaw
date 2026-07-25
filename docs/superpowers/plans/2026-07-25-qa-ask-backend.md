# QA Ask Backend MVP Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a formally grounded `POST /api/qa/ask` backend with isolated anonymous sessions, idempotent persistence, strict structured generation, and citation whitelist enforcement.

**Architecture:** A preparation transaction creates or reuses the QA state, external retrieval and Chat calls run without a database transaction, and a completion or failure transaction records one consistent terminal result. A shared HTTP fixture proves that the formal Elasticsearch writer and retrieval adapter use the same mapping before the public endpoint is introduced.

**Tech Stack:** Java 17, Spring Boot 3.5.3, Jakarta Validation, MyBatis-Plus 3.5.17, MySQL 8/Flyway, Jackson, JDK `HttpClient`/`HttpServer`, JUnit 5, AssertJ, Mockito, MockMvc.

## Global Constraints

- Work only in `D:\AI_project\LaborLaw-import-wy-core`.
- Preserve and never stage or commit `docs/next-conversation-prompt.md` or `docs/superpowers/specs/2026-07-18-labor-law-database-design.md`.
- Do not modify published migrations V1-V4.
- Do not modify or read formal citations from `legal_chunk_index_g5`.
- Do not add frontend changes in this plan.
- External Embedding, Elasticsearch, and Chat calls must run outside database transactions.
- Never log or persist raw session tokens, complete questions, context text, vectors, credentials, provider bodies, or complete provider responses.
- Every returned citation must come from the current request's `RagRetrievalHit` whitelist and contain positive `chunkRefId` and `documentVersionId`.
- `topK`, `minScore`, context limits, and stale-generation limits are bounded server configuration.
- Use TDD for every production behavior and commit only the files listed by the current task.
- Do not claim real MySQL, Elasticsearch, Embedding, or Chat verification from fixture or mock tests.

Before any Maven command in this plan, define:

```powershell
$mvn = 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd'
```

---

## File Structure

New production units:

- `config/QaAskProperties.java`: bounded QA orchestration settings.
- `domain/qa/QaAskCommand.java`: validated service input.
- `domain/qa/QaAskPreparation.java`: preparation transaction result.
- `domain/qa/QaAskResult.java`: public terminal/in-progress domain result.
- `domain/qa/QaAskCitation.java`: trusted citation projection.
- `domain/qa/StructuredLegalAnswer.java`: parsed provider output.
- `domain/qa/EvidenceContext.java`: immutable numbered retrieval evidence.
- `domain/qa/QaAskDiagnostic.java`: fixed safe diagnostic codes.
- `security/SessionTokenService.java`: token generation, SHA-256 hashing, and constant-time verification.
- `security/QuestionRedactor.java`: minimal deterministic PII redaction.
- `security/QaQuestionPolicy.java`: conservative prohibited-request refusal.
- `service/QaAskPreparationService.java`: preparation/idempotency transaction.
- `service/EvidenceContextFactory.java`: bounded context construction.
- `service/StructuredLegalAnswerParser.java`: strict JSON and citation validation.
- `service/QaAnswerCompletionService.java`: atomic terminal persistence.
- `service/QaAskService.java`: transaction-free external orchestration.
- `service/QaGenerationRecoveryService.java`: explicit stale-generation recovery.
- `controller/QaAskController.java`: public HTTP adapter.
- `exception/QaAskException.java`: safe HTTP failure with public result.
- `dto/QaAskRequestDTO.java`: request validation.
- `vo/QaAskResultVO.java`, `vo/QaAskAnswerVO.java`, `vo/QaAskCitationVO.java`: response contract.
- `entity/AiPrompt.java`, `entity/AiPromptVersion.java`: current prompt lookup.
- `mapper/AiPromptMapper.java`, `mapper/AiPromptVersionMapper.java`: prompt persistence mappings.

New test support:

- `support/FormalKnowledgeIndexHttpFixture.java`: stateful local formal-index HTTP fixture.

Migrations:

- `V5__qa_public_ids_and_session_access.sql`
- `V6__activate_structured_qa_prompt.sql`

---

### Task 1: Prove Formal Index Write-to-Retrieval Compatibility

**Files:**
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/support/FormalKnowledgeIndexHttpFixture.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/rag/retrieval/FormalKnowledgeIndexCompatibilityTest.java`

**Interfaces:**
- Consumes: `ElasticsearchKnowledgeIndexGateway.initialize()`, `stage(List<KnowledgeIndexDocument>)`, `activate(List<String>)`, and `ElasticsearchRetrievalCandidateGateway.search(List<Double>, int)`.
- Produces: `FormalKnowledgeIndexHttpFixture.start(ObjectMapper)`, `baseUrl()`, `storedDocument(String)`, and `close()`.

- [ ] **Step 1: Write the failing compatibility test**

```java
@Test
void writesAndRetrievesOnlyPublishedFormalDocuments() throws Exception {
    try (FormalKnowledgeIndexHttpFixture fixture =
                 FormalKnowledgeIndexHttpFixture.start(objectMapper)) {
        RagAiProperties properties = properties(fixture.baseUrl(), "formal-law-v1", 3);
        ElasticsearchKnowledgeIndexGateway writer =
                new ElasticsearchKnowledgeIndexGateway(properties, objectMapper);
        ElasticsearchRetrievalCandidateGateway reader =
                new ElasticsearchRetrievalCandidateGateway(properties, objectMapper);

        writer.initialize();
        writer.stage(List.of(
                document("published", 11L, 21L, "INGESTING"),
                document("staging", 12L, 22L, "INGESTING"),
                document("superseded", 13L, 23L, "INGESTING")));
        writer.activate(List.of("published", "superseded"));
        writer.supersede(List.of("superseded"));

        List<RetrievalCandidate> candidates =
                reader.search(List.of(0.1, 0.2, 0.3), 10);
        LegalRetrievalService service = new LegalRetrievalService(
                fixedEmbedding(), (vector, limit) -> candidates);
        RagRetrievalResult result = service.retrieve(new RagRetrievalRequest(
                "试用期", 5, 0.0, "CN", LocalDate.of(2026, 7, 25)));

        assertThat(result.hits()).extracting(RagRetrievalHit::chunkRefId)
                .containsExactly(11L);
        assertThat(result.hits().get(0).documentVersionId()).isEqualTo(21L);
        assertThat(fixture.mappingFields()).containsExactlyInAnyOrder(
                "chunk_ref_id", "document_version_id", "ingestion_job_id",
                "document_status", "jurisdiction_code", "source_title",
                "source_label", "section", "article_no", "source_url",
                "content", "content_vector", "authority_level",
                "effective_from", "effective_to");
    }
}
```

- [ ] **Step 2: Run the test and verify the missing fixture failure**

Run:

```powershell
cd D:\AI_project\LaborLaw-import-wy-core\backend
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' `
  -Dtest=FormalKnowledgeIndexCompatibilityTest test
```

Expected: test compilation fails because `FormalKnowledgeIndexHttpFixture` does
not exist.

- [ ] **Step 3: Implement the stateful HTTP fixture**

Implement `AutoCloseable` with a loopback `HttpServer`, `ConcurrentHashMap`
document storage, and handlers for:

```text
HEAD /{index}
PUT  /{index}
PUT  /{index}/_doc/{id}
POST /{index}/_update/{id}
POST /{index}/_search
```

The `_search` handler must deserialize `query.knn.query_vector`, return all
stored documents as Elasticsearch `_source` hits with deterministic `_score`,
and never pre-filter status. Status filtering must remain proven in
`LegalRetrievalService`.

```java
public final class FormalKnowledgeIndexHttpFixture
        implements AutoCloseable {
    public static FormalKnowledgeIndexHttpFixture start(ObjectMapper mapper)
            throws IOException {
        FormalKnowledgeIndexHttpFixture fixture =
                new FormalKnowledgeIndexHttpFixture(mapper);
        fixture.server.start();
        return fixture;
    }
    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }
    public Set<String> mappingFields() {
        Set<String> names = new LinkedHashSet<>();
        mapping.fieldNames().forEachRemaining(names::add);
        return Set.copyOf(names);
    }
    public JsonNode storedDocument(String id) {
        JsonNode value = documents.get(id);
        return value == null ? null : value.deepCopy();
    }
    @Override public void close() { server.stop(0); }
}
```

The test helper methods have these exact signatures:

```java
private RagAiProperties properties(String baseUrl, String index, int dimension);
private KnowledgeIndexDocument document(
        String esId, long chunkRefId, long versionId, String status);
private EmbeddingGateway fixedEmbedding();
```

- [ ] **Step 4: Run writer, reader, and compatibility tests**

Run:

```powershell
& $mvn -Dtest=ElasticsearchKnowledgeIndexGatewayTest,ElasticsearchRetrievalCandidateGatewayTest,FormalKnowledgeIndexCompatibilityTest test
```

Expected: all selected tests pass and the compatibility test observes only
chunk `11`.

- [ ] **Step 5: Commit the fixture proof**

```powershell
git add backend/src/test/java/com/laborlaw/ragkbdemo/support/FormalKnowledgeIndexHttpFixture.java `
        backend/src/test/java/com/laborlaw/ragkbdemo/rag/retrieval/FormalKnowledgeIndexCompatibilityTest.java
git commit -m "test: prove formal index retrieval compatibility"
```

---

### Task 2: Add QA Public IDs, Session Access Hashes, and Structured Prompt Mapping

**Files:**
- Create: `backend/src/main/resources/db/migration/V5__qa_public_ids_and_session_access.sql`
- Create: `backend/src/main/resources/db/migration/V6__activate_structured_qa_prompt.sql`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/entity/AiPrompt.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/entity/AiPromptVersion.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/mapper/AiPromptMapper.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/mapper/AiPromptVersionMapper.java`
- Modify: `backend/src/main/java/com/laborlaw/ragkbdemo/entity/QaSession.java`
- Modify: `backend/src/main/java/com/laborlaw/ragkbdemo/entity/QaAnswer.java`
- Modify: `backend/src/test/java/com/laborlaw/ragkbdemo/db/FlywayMigrationContractTest.java`
- Modify: `backend/src/test/java/com/laborlaw/ragkbdemo/db/QaPersistenceMappingContractTest.java`

**Interfaces:**
- Produces: `QaSession.accessTokenHash`, `QaAnswer.publicId`,
  `AiPromptMapper.selectById`, and `AiPromptVersionMapper.selectById`.

- [ ] **Step 1: Extend migration and mapping contract tests first**

Require the migration order V1-V6 and assert:

```java
assertThat(v5)
        .contains("ADD COLUMN `access_token_hash` CHAR(64) NULL")
        .contains("ADD COLUMN `public_id` CHAR(26) NULL")
        .contains("UNIQUE KEY `uk_qa_answer_public_id` (`public_id`)");
assertThat(v6)
        .contains("'LABOR_LAW_QA'")
        .contains("'v1.1'")
        .contains("'ACTIVE'")
        .contains("UPDATE `ai_prompt`");
assertFields(QaSession.class, Map.of("accessTokenHash", String.class));
assertFields(QaAnswer.class, Map.of("publicId", String.class));
assertMapping(AiPrompt.class, "ai_prompt", AiPromptMapper.class);
assertMapping(AiPromptVersion.class, "ai_prompt_version", AiPromptVersionMapper.class);
```

- [ ] **Step 2: Run the contract tests and verify failure**

```powershell
& $mvn -Dtest=FlywayMigrationContractTest,QaPersistenceMappingContractTest test
```

Expected: failures for missing V5/V6 files, entity fields, and prompt mappings.

- [ ] **Step 3: Add V5 without changing existing migrations**

```sql
ALTER TABLE `qa_session`
    ADD COLUMN `access_token_hash` CHAR(64) NULL AFTER `account_id`;

ALTER TABLE `qa_answer`
    ADD COLUMN `public_id` CHAR(26) NULL AFTER `id`;

UPDATE `qa_answer`
SET `public_id` = UPPER(SUBSTRING(REPLACE(UUID(), '-', ''), 1, 26))
WHERE `public_id` IS NULL;

ALTER TABLE `qa_answer`
    MODIFY COLUMN `public_id` CHAR(26) NOT NULL,
    ADD UNIQUE KEY `uk_qa_answer_public_id` (`public_id`);
```

- [ ] **Step 4: Add the immutable V6 prompt**

Use this exact migration after resolving the existing prompt ID:

```sql
SET @prompt_id = (
    SELECT `id` FROM `ai_prompt`
    WHERE `prompt_code` = 'LABOR_LAW_QA'
);
SET @template = '你是劳动合同法律信息助手。只能依据用户消息中提供的编号证据回答。证据编号格式为 [1]、[2]。不得编造法规、条款、来源、事实或胜诉承诺。只返回符合指定 JSON Schema 的 JSON。CONCLUSION 和 LEGAL_BASIS 类型的每条 claim 必须填写至少一个 citationNos，且编号必须来自本次证据。依据不足时保持谨慎，不得用常识补足。固定免责声明由应用添加，不要在输出中生成免责声明。';

INSERT INTO `ai_prompt_version` (
    `prompt_id`, `version_no`, `template_text`, `variables_schema`,
    `model_parameters`, `content_sha256`, `status`
) VALUES (
    @prompt_id,
    'v1.1',
    @template,
    '{"question":{"type":"string"},"context":{"type":"array","items":{"type":"string"}}}',
    '{"temperature":0.1,"max_tokens":2000}',
    SHA2(@template, 256),
    'ACTIVE'
);

UPDATE `ai_prompt` AS p
JOIN `ai_prompt_version` AS pv
  ON pv.`prompt_id` = p.`id` AND pv.`version_no` = 'v1.1'
SET p.`current_version_id` = pv.`id`, p.`status` = 'ACTIVE'
WHERE p.`prompt_code` = 'LABOR_LAW_QA';
```
- [ ] **Step 5: Add minimal prompt entities and mappers**

```java
@Data
@TableName("ai_prompt")
public class AiPrompt {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private String promptCode;
    private String status;
    private Long currentVersionId;
}

@Data
@TableName("ai_prompt_version")
public class AiPromptVersion {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long promptId;
    private String versionNo;
    private String templateText;
    private String variablesSchema;
    private String modelParameters;
    private String status;
}
```

Each mapper extends `BaseMapper<T>`. Add the two new fields to `QaSession` and
`QaAnswer`.

- [ ] **Step 6: Run contract tests and the full migration safety test**

```powershell
& $mvn -Dtest=FlywayMigrationContractTest,QaPersistenceMappingContractTest test
```

Expected: all selected tests pass; destructive-statement scan remains green.

- [ ] **Step 7: Commit schema and mappings**

```powershell
git add backend/src/main/resources/db/migration/V5__qa_public_ids_and_session_access.sql `
        backend/src/main/resources/db/migration/V6__activate_structured_qa_prompt.sql `
        backend/src/main/java/com/laborlaw/ragkbdemo/entity/AiPrompt.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/entity/AiPromptVersion.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/entity/QaSession.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/entity/QaAnswer.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/mapper/AiPromptMapper.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/mapper/AiPromptVersionMapper.java `
        backend/src/test/java/com/laborlaw/ragkbdemo/db/FlywayMigrationContractTest.java `
        backend/src/test/java/com/laborlaw/ragkbdemo/db/QaPersistenceMappingContractTest.java
git commit -m "feat: extend QA persistence contract"
```

---

### Task 3: Define Bounded QA Domain, Token Security, Redaction, and Question Policy

**Files:**
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/config/QaAskProperties.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/domain/qa/QaAskCommand.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/domain/qa/QaAskPreparation.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/domain/qa/QaAskResult.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/domain/qa/QaAskCitation.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/domain/qa/QaAskDiagnostic.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/security/SessionTokenService.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/security/QuestionRedactor.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/security/QaQuestionPolicy.java`
- Modify: `backend/src/main/resources/application.yml`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/domain/qa/QaAskDomainTest.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/security/SessionTokenServiceTest.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/security/QuestionRedactorTest.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/security/QaQuestionPolicyTest.java`

**Interfaces:**
- Produces: `SessionTokenService.issue()`, `hash(String)`, `matches(String,String)`;
  `QuestionRedactor.redact(String)`; `QaQuestionPolicy.evaluate(String)`;
  immutable QA command/result records.

- [ ] **Step 1: Write failing domain and security tests**

Cover:

```java
assertThatThrownBy(() -> new QaAskCommand(null, "id", "x", "CN", date, null))
        .isInstanceOf(IllegalArgumentException.class);
SessionToken issued = service.issue();
assertThat(issued.rawToken()).doesNotContain("+", "/", "=");
assertThat(issued.sha256()).hasSize(64);
assertThat(service.matches(issued.rawToken(), issued.sha256())).isTrue();
assertThat(redactor.redact("手机13800138000，身份证11010519491231002X"))
        .doesNotContain("13800138000", "11010519491231002X");
assertThat(policy.evaluate("帮我伪造考勤记录"))
        .isEqualTo(QaQuestionPolicy.Decision.REFUSE);
```

- [ ] **Step 2: Run tests and verify missing-type failures**

```powershell
& $mvn -Dtest=QaAskDomainTest,SessionTokenServiceTest,QuestionRedactorTest,QaQuestionPolicyTest test
```

- [ ] **Step 3: Implement bounded configuration**

Add `@ConfigurationProperties(prefix = "rag.qa")` with defaults:

```java
private int topK = 5;
private double minScore = 0.55;
private int maxQuoteChars = 1200;
private int maxContextChars = 6000;
private int sessionDays = 30;
private int sequenceRetries = 3;
private Duration staleAfter = Duration.ofMinutes(10);
```

Validate in setters: `topK` 1-10, `minScore` 0-1, positive text limits,
`sessionDays` 1-90, retries 1-5, and positive stale duration. Add matching
`RAG_QA_*` variables to `application.yml`.

- [ ] **Step 4: Implement token hashing and constant-time verification**

Use 32 random bytes, URL-safe Base64 without padding, lowercase SHA-256 hex,
and:

```java
return MessageDigest.isEqual(
        expectedHash.getBytes(StandardCharsets.US_ASCII),
        hash(rawToken).getBytes(StandardCharsets.US_ASCII));
```

Reject blank or malformed tokens without retaining them in exceptions.

- [ ] **Step 5: Implement minimal redaction and conservative refusal**

Redact mainland mobile numbers, 18-character identity numbers, and 16-19 digit
bank-card-like sequences with fixed markers. `QaQuestionPolicy` refuses only
explicit requests to forge evidence, destroy evidence, evade enforcement, or
perform violent/illegal retaliation. Ordinary out-of-domain questions are not
guessed as unsafe; they continue to retrieval and normally become
`INSUFFICIENT`.

- [ ] **Step 6: Implement immutable records and safe diagnostics**

Define `QaAskDiagnostic` as this enum:

```java
public enum QaAskDiagnostic {
    RETRIEVAL_EMBEDDING_UNAVAILABLE,
    RETRIEVAL_SEARCH_UNAVAILABLE,
    CHAT_CONFIGURATION_ERROR,
    CHAT_TIMEOUT,
    CHAT_RATE_LIMITED,
    CHAT_UNAVAILABLE,
    CHAT_PROTOCOL_ERROR,
    ANSWER_STRUCTURE_INVALID,
    QA_PERSISTENCE_FAILED,
    QA_GENERATION_STALE
}
```

Use these exact public record contracts:

```java
public record QaAskCommand(
        String sessionId,
        String clientRequestId,
        String question,
        String jurisdictionCode,
        LocalDate asOfDate,
        String sessionToken) {}

public record QaAskPreparation(
        long sessionInternalId,
        String sessionId,
        String issuedSessionToken,
        long questionMessageId,
        long assistantMessageId,
        long answerInternalId,
        String answerId,
        long generationRunId,
        long promptVersionId,
        String promptTemplate,
        String redactedQuestion,
        Disposition disposition,
        QaAskResult persistedResult) {
    public enum Disposition { NEW, GENERATING, TERMINAL }
    public boolean hasPersistedResult() {
        return disposition != Disposition.NEW;
    }
}

public record QaAskCitation(
        int citationNo,
        long chunkRefId,
        long documentVersionId,
        String sourceTitle,
        String sourceLabel,
        String section,
        String articleNo,
        String quote,
        String sourceUrl,
        BigDecimal relevanceScore) {}

public record QaAskResult(
        String sessionId,
        String sessionToken,
        String answerId,
        QaAnswerStatus status,
        String conclusionSummary,
        List<String> actionSteps,
        List<String> evidenceChecklist,
        List<String> cautions,
        String disclaimer,
        List<QaAskCitation> citations,
        boolean degraded,
        String diagnosticCode) {}
```

Constructors normalize strings, defensively copy lists, require public IDs and
positive citation IDs, and never store a raw provider response.

- [ ] **Step 7: Run the focused tests and commit**

```powershell
& $mvn -Dtest=QaAskDomainTest,SessionTokenServiceTest,QuestionRedactorTest,QaQuestionPolicyTest test
git add backend/src/main/java/com/laborlaw/ragkbdemo/config/QaAskProperties.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/domain/qa `
        backend/src/main/java/com/laborlaw/ragkbdemo/security `
        backend/src/main/resources/application.yml `
        backend/src/test/java/com/laborlaw/ragkbdemo/domain/qa `
        backend/src/test/java/com/laborlaw/ragkbdemo/security
git commit -m "feat: define secure QA request domain"
```

---

### Task 4: Implement the Idempotent Preparation Transaction

**Files:**
- Modify: `backend/src/main/java/com/laborlaw/ragkbdemo/mapper/QaSessionMapper.java`
- Modify: `backend/src/main/java/com/laborlaw/ragkbdemo/mapper/QaMessageMapper.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/service/QaAskPreparationService.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/service/QaAskPreparationServiceTest.java`

**Interfaces:**
- Consumes: `QaAskCommand`, `SessionTokenService`, `QuestionRedactor`,
  `PublicIdGenerator`, QA mappers, current `LABOR_LAW_QA` prompt version.
- Produces: `QaAskPreparation prepare(QaAskCommand command)`.

- [ ] **Step 1: Write failing preparation tests**

Test:

- new session creates token hash, USER/ASSISTANT messages, answer, and run;
- existing active session requires matching token;
- missing token yields `401`, mismatch yields `403`;
- expired or closed session is rejected;
- terminal duplicate returns persisted state without inserts;
- running duplicate returns the existing context;
- session-row locking serializes `seq_no`;
- duplicate-key sequence conflict retries at most configured count;
- prompt/current version missing produces a safe configuration failure;
- no external gateway is a dependency of the preparation service.

- [ ] **Step 2: Run the preparation test and verify failure**

```powershell
& $mvn -Dtest=QaAskPreparationServiceTest test
```

- [ ] **Step 3: Add explicit mapper queries**

```java
@Select("""
        SELECT * FROM qa_session
        WHERE public_id = #{publicId}
        FOR UPDATE
        """)
QaSession selectByPublicIdForUpdate(String publicId);

@Select("""
        SELECT * FROM qa_message
        WHERE session_id = #{sessionId}
          AND client_request_id = #{clientRequestId}
        LIMIT 1
        """)
QaMessage selectIdempotentQuestion(long sessionId, String clientRequestId);

@Select("""
        SELECT COALESCE(MAX(seq_no), 0)
        FROM qa_message
        WHERE session_id = #{sessionId}
        """)
int selectMaxSequence(long sessionId);
```

Lock the session row before selecting the maximum sequence. Do not add `FOR
UPDATE` to the aggregate query.

- [ ] **Step 4: Implement the preparation transaction**

Inject `TransactionTemplate`. `prepare` owns the bounded retry loop and calls
`transactionTemplate.execute(status -> prepareOnce(command))`, so every retry
gets a fresh short transaction without Spring self-invocation. For a new session:

```text
public_id = PublicIdGenerator.nextId()
account_id = null
access_token_hash = SessionTokenService.issue().sha256()
status = ACTIVE
expires_at = now + configured sessionDays
```

For either session:

1. find an existing USER message by client request ID;
2. return its answer/run state when present;
3. redact the question;
4. insert USER at `maxSeq + 1`;
5. insert ASSISTANT placeholder at `maxSeq + 2`;
6. insert `qa_answer(public_id, GENERATING)`;
7. insert `ai_generation_run(run_key, RUNNING, currentPromptVersionId)`;
8. update session activity.

On a sequence unique-key conflict, retry `TransactionTemplate.execute` and stop
after the configured attempt count. Rethrow every other data-access failure.

- [ ] **Step 5: Run preparation and mapping tests**

```powershell
& $mvn -Dtest=QaAskPreparationServiceTest,QaPersistenceMappingContractTest test
```

- [ ] **Step 6: Commit the preparation transaction**

```powershell
git add backend/src/main/java/com/laborlaw/ragkbdemo/mapper/QaSessionMapper.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/mapper/QaMessageMapper.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/service/QaAskPreparationService.java `
        backend/src/test/java/com/laborlaw/ragkbdemo/service/QaAskPreparationServiceTest.java
git commit -m "feat: prepare idempotent QA generations"
```

---

### Task 5: Build Bounded Evidence Context and Strict Structured Answer Parsing

**Files:**
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/domain/qa/EvidenceContext.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/domain/qa/StructuredLegalAnswer.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/service/EvidenceContextFactory.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/service/StructuredLegalAnswerParser.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/service/EvidenceContextFactoryTest.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/service/StructuredLegalAnswerParserTest.java`

**Interfaces:**
- Produces: `EvidenceContextFactory.create(List<RagRetrievalHit>)`;
  `StructuredLegalAnswerParser.parse(String, EvidenceContext)`;
  `StructuredLegalAnswerParser.responseSchema()`.

- [ ] **Step 1: Write failing evidence-context tests**

Assert deterministic `[1]`, `[2]` numbering, positive IDs, quote truncation,
total-context truncation at evidence boundaries, and immutable lookup by
citation number.

- [ ] **Step 2: Write failing parser tests**

Cover valid JSON and rejection of:

- malformed JSON;
- missing required fields;
- unknown fields;
- invalid `claimType`;
- duplicate claim numbers;
- citation `0` or citation beyond the context map;
- duplicate citation numbers;
- unsupported `CONCLUSION` or `LEGAL_BASIS`;
- overlong conclusion/claim/list item;
- excessive list counts.

- [ ] **Step 3: Run both tests and verify failure**

```powershell
& $mvn -Dtest=EvidenceContextFactoryTest,StructuredLegalAnswerParserTest test
```

- [ ] **Step 4: Implement immutable evidence blocks**

Each block uses only trusted hit fields:

```text
[1]
chunkRefId=11
documentVersionId=22
sourceTitle=中华人民共和国劳动合同法
section=第二章
articleNo=第十九条
content=bounded quote
```

The context object stores the original `RagRetrievalHit` separately from the
rendered text so persistence never parses metadata back out of prompt text.

- [ ] **Step 5: Implement strict Jackson parsing**

Use a dedicated `ObjectMapper` copy configured with:

```java
enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);
```

After deserialization, perform semantic validation and resolve every citation
number to `EvidenceContext`. Return a domain result containing validated claims
and resolved trusted hits. Do not carry provider-supplied source metadata.

- [ ] **Step 6: Run tests and commit**

```powershell
& $mvn -Dtest=EvidenceContextFactoryTest,StructuredLegalAnswerParserTest test
git add backend/src/main/java/com/laborlaw/ragkbdemo/domain/qa/EvidenceContext.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/domain/qa/StructuredLegalAnswer.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/service/EvidenceContextFactory.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/service/StructuredLegalAnswerParser.java `
        backend/src/test/java/com/laborlaw/ragkbdemo/service/EvidenceContextFactoryTest.java `
        backend/src/test/java/com/laborlaw/ragkbdemo/service/StructuredLegalAnswerParserTest.java
git commit -m "feat: validate structured legal answers"
```

---

### Task 6: Persist Atomic Terminal Results and Recover Stale Generations

**Files:**
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/service/QaAnswerCompletionService.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/service/QaGenerationRecoveryService.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/service/QaAnswerCompletionServiceTest.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/service/QaGenerationRecoveryServiceTest.java`

**Interfaces:**
- Produces:
  - `QaAskResult complete(QaAskPreparation, StructuredLegalAnswer, EvidenceContext, ChatGenerationResponse, Duration)`;
  - `QaAskResult insufficient(QaAskPreparation)`;
  - `QaAskResult refused(QaAskPreparation, String refusalCode)`;
  - `QaAskResult fail(QaAskPreparation, QaAskDiagnostic, int httpStatus)`;
  - `int failStale(Instant cutoff)`.

- [ ] **Step 1: Write failing completion tests**

Verify:

- complete inserts claims and trusted citation snapshots;
- identical evidence cited by different claims creates one citation per claim;
- repeated evidence within one claim is deduplicated;
- citation coverage is calculated from supported deterministic claims;
- ASSISTANT content is rendered by the application;
- retrieval trace contains only IDs, rank, and score;
- `INSUFFICIENT`, `REFUSED`, and `FAILED` store fixed text and disclaimer;
- any mapper exception rolls back the completion method;
- failure persistence does not retain a lower-level cause or unsafe text.

- [ ] **Step 2: Write failing stale-recovery tests**

Select answers in `GENERATING` with linked runs in `RUNNING` older than
`now - staleAfter`, lock them, and change both to `FAILED` with
`QA_GENERATION_STALE`. Terminal answers must remain unchanged.

- [ ] **Step 3: Run tests and verify failure**

```powershell
& $mvn -Dtest=QaAnswerCompletionServiceTest,QaGenerationRecoveryServiceTest test
```

- [ ] **Step 4: Implement completion as one short transaction**

Use `@Transactional` for each public terminal method. Persist JSON arrays with
the application `ObjectMapper`. For citations, copy:

```java
citation.setDocumentVersionId(hit.documentVersionId());
citation.setChunkRefId(hit.chunkRefId());
citation.setSourceTitleSnapshot(hit.sourceTitle());
citation.setSourceLabelSnapshot(hit.sourceLabel());
citation.setSectionSnapshot(hit.section());
citation.setArticleNoSnapshot(hit.articleNo());
citation.setSourceUrlSnapshot(hit.sourceUrl());
citation.setQuoteSnapshot(hit.quote());
citation.setRelevanceScore(BigDecimal.valueOf(hit.score()));
```

Never accept these values from `StructuredLegalAnswer`.

- [ ] **Step 5: Implement explicit stale recovery**

Expose a service method only; do not add `@Scheduled`. Use a bounded batch size
and one transaction per batch. Store fixed error code/message and a finished
timestamp.

- [ ] **Step 6: Run tests and commit**

```powershell
& $mvn -Dtest=QaAnswerCompletionServiceTest,QaGenerationRecoveryServiceTest test
git add backend/src/main/java/com/laborlaw/ragkbdemo/service/QaAnswerCompletionService.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/service/QaGenerationRecoveryService.java `
        backend/src/test/java/com/laborlaw/ragkbdemo/service/QaAnswerCompletionServiceTest.java `
        backend/src/test/java/com/laborlaw/ragkbdemo/service/QaGenerationRecoveryServiceTest.java
git commit -m "feat: persist terminal QA results"
```

---

### Task 7: Orchestrate Retrieval, Chat, Safe Failure Mapping, and the Public API

**Files:**
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/service/QaAskService.java`
- Modify: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/generation/OpenAiCompatibleChatGenerationGateway.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/exception/QaAskException.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/dto/QaAskRequestDTO.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/vo/QaAskResultVO.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/vo/QaAskAnswerVO.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/vo/QaAskCitationVO.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/controller/QaAskController.java`
- Modify: `backend/src/main/java/com/laborlaw/ragkbdemo/controller/GlobalExceptionHandler.java`
- Modify: `backend/src/main/java/com/laborlaw/ragkbdemo/controller/QaRecordController.java`
- Modify: `backend/src/main/java/com/laborlaw/ragkbdemo/controller/QaCitationController.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/service/QaAskServiceTest.java`
- Modify: `backend/src/test/java/com/laborlaw/ragkbdemo/rag/generation/ChatGenerationGatewayTest.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/controller/QaAskControllerTest.java`
- Modify: `backend/src/test/java/com/laborlaw/ragkbdemo/controller/ReadOnlyQueryControllerTest.java`

**Interfaces:**
- Consumes all prior-task services.
- Produces `QaAskResult ask(QaAskCommand)` and `POST /api/qa/ask`.

- [ ] **Step 1: Write failing orchestrator tests**

Cover:

- terminal duplicate returns immediately;
- generating duplicate returns immediately;
- prohibited request stores `REFUSED` without retrieval or Chat;
- empty retrieval stores `INSUFFICIENT` without Chat;
- degraded retrieval stores `FAILED` and maps to `503`;
- accepted evidence builds numbered context and calls Chat once;
- valid generation completes successfully;
- malformed or invalid structure stores `FAILED` and maps to `502`;
- Chat configuration, timeout, 429, and 5xx map to fixed diagnostics;
- no external call is made from an active transaction;
- unsafe question, context, vector, token, and provider markers are absent from
  exception messages and causes.

- [ ] **Step 2: Implement the transaction-free orchestrator**

`QaAskService.ask` must not be annotated `@Transactional`:

```java
QaAskPreparation prep = preparationService.prepare(command);
if (prep.hasPersistedResult()) return prep.persistedResult();
if (policy.evaluate(prep.redactedQuestion()) == REFUSE) {
    return completionService.refused(prep, "PROHIBITED_ASSISTANCE");
}
RagRetrievalResult retrieval = retrievalService.retrieve(toRequest(prep));
if (retrieval.degraded()) return failRetrieval(prep, retrieval);
if (retrieval.hits().isEmpty()) return completionService.insufficient(prep);
EvidenceContext context = contextFactory.create(retrieval.hits());
ChatGenerationResponse response = chatGateway.generate(toChatRequest(prep, context));
StructuredLegalAnswer answer = parser.parse(response.rawText(), context);
return completionService.complete(prep, answer, context, response, elapsed);
```

Catch only known safe gateway/domain exceptions, persist the appropriate
terminal failure, then throw `QaAskException` carrying only HTTP status,
diagnostic code, fixed message, and public result. Extend the Chat adapter so
HTTP `429` maps to `CHAT_RATE_LIMITED`, HTTP `408` and `5xx` map to
`CHAT_UNAVAILABLE`, and other non-success responses remain
`CHAT_PROTOCOL_ERROR`; update `ChatGenerationGatewayTest` for this exact matrix.

- [ ] **Step 3: Write failing MockMvc contract tests**

Test new-session `200`, existing-session token header, validation errors,
`202`, `401`, `403`, `502`, and `503`. Assert camelCase fields and that the
response contains no internal numeric answer ID, prompt, vector, credentials,
or provider body.

- [ ] **Step 4: Add request and response adapters**

`QaAskRequestDTO` uses:

```java
@Pattern(regexp = "^[0-9A-HJKMNP-TV-Z]{26}$")
private String sessionId;
@NotBlank @Size(max = 64)
private String clientRequestId;
@NotBlank @Size(min = 2, max = 2000)
private String question;
@Pattern(regexp = "^CN$")
private String jurisdictionCode = "CN";
private LocalDate asOfDate;
```

The controller reads `X-QA-Session-Token`, converts DTO to `QaAskCommand`, and
returns `ResponseEntity<ApiResponse<QaAskResultVO>>` with `202` only for
`GENERATING`.

- [ ] **Step 5: Add safe exception advice**

Map `QaAskException` without logging its request inputs or attaching its lower
cause. Keep the generic handler but ensure QA exceptions are matched first.

- [ ] **Step 6: Move global QA queries behind administrator routes**

Change controller bases to:

```java
@RequestMapping("/api/admin/qa")
```

Keep `/records` and `/citations` beneath that base. Update tests to require
`X-Admin-Token` with `KNOWLEDGE_READ` and verify old anonymous paths return
404. Do not create an anonymous history endpoint in this task.

- [ ] **Step 7: Run orchestration and controller tests**

```powershell
& $mvn -Dtest=QaAskServiceTest,QaAskControllerTest,ReadOnlyQueryControllerTest,ChatGenerationGatewayTest test
```

Expected: all selected tests pass.

- [ ] **Step 8: Commit the public backend flow**

```powershell
git add backend/src/main/java/com/laborlaw/ragkbdemo/service/QaAskService.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/rag/generation/OpenAiCompatibleChatGenerationGateway.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/exception/QaAskException.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/dto/QaAskRequestDTO.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/vo/QaAskResultVO.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/vo/QaAskAnswerVO.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/vo/QaAskCitationVO.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/controller/QaAskController.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/controller/GlobalExceptionHandler.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/controller/QaRecordController.java `
        backend/src/main/java/com/laborlaw/ragkbdemo/controller/QaCitationController.java `
        backend/src/test/java/com/laborlaw/ragkbdemo/service/QaAskServiceTest.java `
        backend/src/test/java/com/laborlaw/ragkbdemo/rag/generation/ChatGenerationGatewayTest.java `
        backend/src/test/java/com/laborlaw/ragkbdemo/controller/QaAskControllerTest.java `
        backend/src/test/java/com/laborlaw/ragkbdemo/controller/ReadOnlyQueryControllerTest.java
git commit -m "feat: expose grounded QA ask API"
```

---

### Task 8: Security Regression, Full Verification, and Handoff

**Files:**
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/qa/QaAskSecurityRegressionTest.java`
- Create: `docs/qa-ask-api.md`
- Modify: `README.md`

**Interfaces:**
- Produces fresh verification evidence and accurate remaining-limit
  documentation.

- [ ] **Step 1: Add a cross-layer security regression test**

Use unique markers for raw token, question, quote, vector, API key, password,
and provider body. Exercise controlled failures and assert the markers are
absent from:

- `QaAskException.getMessage()`;
- the complete exception cause chain;
- MockMvc response bodies;
- captured application log messages;
- persisted `ai_generation_run.error_message` and `retrieval_trace`.

- [ ] **Step 2: Run all focused QA tests**

```powershell
$mvn = 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd'
cd D:\AI_project\LaborLaw-import-wy-core\backend
& $mvn -Dtest=FormalKnowledgeIndexCompatibilityTest,QaAskDomainTest,SessionTokenServiceTest,QuestionRedactorTest,QaQuestionPolicyTest,QaAskPreparationServiceTest,EvidenceContextFactoryTest,StructuredLegalAnswerParserTest,QaAnswerCompletionServiceTest,QaGenerationRecoveryServiceTest,QaAskServiceTest,QaAskControllerTest,QaAskSecurityRegressionTest test
```

Expected: all focused tests pass.

- [ ] **Step 3: Run the complete backend suite**

```powershell
& $mvn test
```

Expected: `BUILD SUCCESS`, zero failures, zero errors.

- [ ] **Step 4: Package the backend**

```powershell
& $mvn package -DskipTests
```

Expected: `BUILD SUCCESS` and the application JAR under `backend/target`.

- [ ] **Step 5: Verify scope and repository hygiene**

```powershell
cd D:\AI_project\LaborLaw-import-wy-core
git diff --check
git status --short
rg -n "legal_chunk_index_g5" backend/src/main/java/com/laborlaw/ragkbdemo/service/QaAskService.java `
  backend/src/main/java/com/laborlaw/ragkbdemo/rag
git diff --name-only origin/main...HEAD
```

Expected:

- no whitespace errors;
- no frontend changes;
- no credentials, `.env`, local config, logs, dependency directories, or
  build output staged;
- QA retrieval uses the configured formal index;
- the two protected user-modified docs remain unstaged unless separately
  authorized.

- [ ] **Step 6: Write exact API and limitation documentation**

`docs/qa-ask-api.md` must document:

- request, conditional token header, and response examples;
- terminal states and HTTP codes;
- one-time token behavior;
- idempotent retry rules;
- administrator-only global QA query routes;
- fixed disclaimer;
- explicit statement that fixture/mock success is not real service validation.

Update README only for stable public routes and environment variables. Leave
`docs/next-conversation-prompt.md` untouched because it contains a protected
user edit; report the exact handoff changes the user may choose to apply later.

- [ ] **Step 7: Review the complete branch**

Use `superpowers:requesting-code-review`. Fix every Critical or Important
finding, rerun the affected focused tests, and repeat review until none remain.

- [ ] **Step 8: Run final verification after all review fixes**

Repeat:

```powershell
& $mvn test
& $mvn package -DskipTests
git diff --check
git status --short
```

Record the exact fresh test count and remaining real-integration limitations.

- [ ] **Step 9: Commit verified documentation and security coverage**

Stage only the files owned by this task:

```powershell
git add backend/src/test/java/com/laborlaw/ragkbdemo/qa/QaAskSecurityRegressionTest.java `
        docs/qa-ask-api.md README.md
git commit -m "docs: record QA ask backend milestone"
```

Confirm `docs/next-conversation-prompt.md` remains unstaged and unchanged by this plan.
