# Legacy Knowledge Ingestion Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Promote an eligible legacy `legal_document` into the formal knowledge model and a dedicated Elasticsearch index whose documents contain trustworthy persisted `chunk_ref_id` and `document_version_id` values.

**Architecture:** A controller invokes a synchronous orchestration service. Short proxied database transactions prepare or reuse the bridge, document, version, job, and chunk-reference rows; provider-neutral Embedding and formal-index gateways perform external work after commit; a final transaction publishes the completed version. Deterministic keys, staging status, compensation, and retry provide eventual consistency without modifying the legacy indexing flow.

**Tech Stack:** Java 17, Spring Boot 3.5.3, MyBatis-Plus 3.5.17, Flyway, Jackson, JDK `HttpClient`/`HttpServer`, JUnit 5, AssertJ, Mockito, Maven, Vue 3/Vitest/Vite regression verification.

## Global Constraints

- Preserve and do not stage `docs/superpowers/specs/2026-07-18-labor-law-database-design.md`.
- Do not modify `LegalDocumentIndexService`, the legacy `/api/legal-documents/{id}/index` behavior, legacy tables, or `legal_chunk_index_g5`.
- Do not add `/api/qa/ask` or change `frontend/**`.
- Only import legacy rows whose normalized effective status is `EFFECTIVE`, `ACTIVE`, `有效`, or `现行有效`.
- Keep formal rows non-published until formal Elasticsearch activation completes.
- Never log or persist legacy body text, chunks, vectors, credentials, authorization headers, raw provider responses, or sensitive exception causes.
- Use `RAG_AI_KNOWLEDGE_INDEX` with default `legal_knowledge_index_v1`; do not reuse the legacy index constant.
- Treat real MySQL, Elasticsearch, Embedding, and Chat connectivity as unverified.
- Follow TDD for every production behavior: focused RED, minimal GREEN, regression, then commit.

---

### Task 1: Add the Bridge Migration and Formal Persistence Mappings

**Files:**
- Create: `backend/src/main/resources/db/migration/V4__legacy_knowledge_ingestion_bridge.sql`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/entity/KbLegacyImportLink.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/entity/KbDocumentVersion.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/entity/KbIngestionJob.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/mapper/KbLegacyImportLinkMapper.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/mapper/KbDocumentVersionMapper.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/mapper/KbIngestionJobMapper.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/support/PublicIdGenerator.java`
- Modify: `backend/src/main/java/com/laborlaw/ragkbdemo/service/KnowledgeDocumentService.java`
- Modify: `backend/src/test/java/com/laborlaw/ragkbdemo/db/FlywayMigrationContractTest.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/db/FormalIngestionMappingContractTest.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/support/PublicIdGeneratorTest.java`

**Interfaces:**
- Consumes: existing V1 formal tables and `KnowledgeDocumentService` public-ID behavior.
- Produces: `BaseMapper` mappings for the bridge, version, and job tables, plus `String PublicIdGenerator.nextId()` for document public IDs and ingestion job keys.

- [ ] **Step 1: Write failing migration and mapping contract tests**

Update the ordered migration assertion:

```java
assertThat(names).containsExactly(
        "V1__knowledge_and_legacy_index_schema.sql",
        "V2__qa_and_ai_schema.sql",
        "V3__cross_domain_constraints_and_seed.sql",
        "V4__legacy_knowledge_ingestion_bridge.sql"
);
```

Add a V4 contract assertion:

```java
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
```

Create `FormalIngestionMappingContractTest` and assert table names, ID types,
required fields, and mapper inheritance:

```java
@Test
void formalIngestionEntitiesMatchFlywayTables() throws Exception {
    assertThat(KbLegacyImportLink.class.getAnnotation(TableName.class).value())
            .isEqualTo("kb_legacy_import_link");
    assertThat(KbDocumentVersion.class.getAnnotation(TableName.class).value())
            .isEqualTo("kb_document_version");
    assertThat(KbIngestionJob.class.getAnnotation(TableName.class).value())
            .isEqualTo("kb_ingestion_job");

    assertThat(KbLegacyImportLink.class.getDeclaredField("legacyDocumentId").getType())
            .isEqualTo(Long.class);
    assertThat(KbDocumentVersion.class.getDeclaredField("contentSha256").getType())
            .isEqualTo(String.class);
    assertThat(KbIngestionJob.class.getDeclaredField("attemptNo").getType())
            .isEqualTo(Integer.class);

    assertThat(BaseMapper.class).isAssignableFrom(KbLegacyImportLinkMapper.class);
    assertThat(BaseMapper.class).isAssignableFrom(KbDocumentVersionMapper.class);
    assertThat(BaseMapper.class).isAssignableFrom(KbIngestionJobMapper.class);
}
```

Create the ID-generator test:

```java
@Test
void createsTwentySixCharacterCrockfordIds() {
    PublicIdGenerator generator = new PublicIdGenerator();

    Set<String> values = IntStream.range(0, 100)
            .mapToObj(ignored -> generator.nextId())
            .collect(Collectors.toSet());

    assertThat(values).hasSize(100);
    assertThat(values).allMatch(value ->
            value.matches("[0-9ABCDEFGHJKMNPQRSTVWXYZ]{26}"));
}
```

- [ ] **Step 2: Run the focused tests and confirm RED**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' '-Dtest=FlywayMigrationContractTest,FormalIngestionMappingContractTest,PublicIdGeneratorTest' test
```

Expected: compilation fails for the missing V4 types and generator, or the
migration-order assertion fails because V4 does not exist.

- [ ] **Step 3: Add the non-destructive V4 migration**

Create:

```sql
CREATE TABLE `kb_legacy_import_link` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `legacy_document_id` BIGINT UNSIGNED NOT NULL,
    `document_id` BIGINT UNSIGNED NOT NULL,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_legacy_import_legacy` (`legacy_document_id`),
    UNIQUE KEY `uk_legacy_import_document` (`document_id`),
    CONSTRAINT `fk_legacy_import_legacy`
        FOREIGN KEY (`legacy_document_id`) REFERENCES `legal_document` (`id`)
        ON DELETE RESTRICT,
    CONSTRAINT `fk_legacy_import_document`
        FOREIGN KEY (`document_id`) REFERENCES `kb_document` (`id`)
        ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
COMMENT='Legacy legal document to formal knowledge document bridge';
```

- [ ] **Step 4: Add the three entities and mappers**

Use the existing Lombok/MyBatis style. The bridge entity is:

```java
@Data
@TableName("kb_legacy_import_link")
public class KbLegacyImportLink {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long legacyDocumentId;
    private Long documentId;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
```

`KbDocumentVersion` must map every V1 column:

```java
@Data
@TableName("kb_document_version")
public class KbDocumentVersion {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long documentId;
    private String versionNo;
    private Long fileObjectId;
    private String documentNumber;
    private String sourceUrl;
    private LocalDate publishedDate;
    private LocalDate effectiveDate;
    private LocalDate expiryDate;
    private String validityStatus;
    private String reviewStatus;
    private String contentSha256;
    private String languageCode;
    private Long createdBy;
    private Long reviewedBy;
    private LocalDateTime reviewedAt;
    private LocalDateTime createdAt;
}
```

`KbIngestionJob` must map every V1 column:

```java
@Data
@TableName("kb_ingestion_job")
public class KbIngestionJob {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private String jobKey;
    private Long documentVersionId;
    private String jobType;
    private String status;
    private Integer attemptNo;
    private String idempotencyKey;
    private String parserName;
    private String chunkStrategy;
    private Integer chunkSize;
    private Integer chunkOverlap;
    private String esIndexName;
    private Integer chunksTotal;
    private Integer chunksIndexed;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private String errorCode;
    private String errorMessage;
    private Long createdBy;
    private LocalDateTime createdAt;
}
```

Each mapper has exactly this shape with its matching entity:

```java
public interface KbIngestionJobMapper extends BaseMapper<KbIngestionJob> {
}
```

- [ ] **Step 5: Extract the shared 26-character generator**

Create:

```java
@Component
public class PublicIdGenerator {
    private static final String ALPHABET =
            "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final int LENGTH = 26;
    private final SecureRandom random = new SecureRandom();

    public String nextId() {
        StringBuilder value = new StringBuilder(LENGTH);
        for (int index = 0; index < LENGTH; index++) {
            value.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return value.toString();
    }
}
```

Inject it into `KnowledgeDocumentService`, replace `randomPublicId()` calls
with `publicIdGenerator.nextId()`, and keep the existing three-attempt database
collision check unchanged:

```java
public KnowledgeDocumentService(
        KnowledgeDocumentMapper knowledgeDocumentMapper,
        PublicIdGenerator publicIdGenerator
) {
    this.knowledgeDocumentMapper = knowledgeDocumentMapper;
    this.publicIdGenerator = publicIdGenerator;
}
```

- [ ] **Step 6: Run focused and existing document-service tests**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' '-Dtest=FlywayMigrationContractTest,FormalIngestionMappingContractTest,PublicIdGeneratorTest,KnowledgeDocumentControllerTest' test
```

Expected: all selected tests pass. Record the exact test count.

- [ ] **Step 7: Commit Task 1**

```powershell
git add -- backend/src/main/resources/db/migration/V4__legacy_knowledge_ingestion_bridge.sql backend/src/main/java/com/laborlaw/ragkbdemo/entity/KbLegacyImportLink.java backend/src/main/java/com/laborlaw/ragkbdemo/entity/KbDocumentVersion.java backend/src/main/java/com/laborlaw/ragkbdemo/entity/KbIngestionJob.java backend/src/main/java/com/laborlaw/ragkbdemo/mapper/KbLegacyImportLinkMapper.java backend/src/main/java/com/laborlaw/ragkbdemo/mapper/KbDocumentVersionMapper.java backend/src/main/java/com/laborlaw/ragkbdemo/mapper/KbIngestionJobMapper.java backend/src/main/java/com/laborlaw/ragkbdemo/support/PublicIdGenerator.java backend/src/main/java/com/laborlaw/ragkbdemo/service/KnowledgeDocumentService.java backend/src/test/java/com/laborlaw/ragkbdemo/db/FlywayMigrationContractTest.java backend/src/test/java/com/laborlaw/ragkbdemo/db/FormalIngestionMappingContractTest.java backend/src/test/java/com/laborlaw/ragkbdemo/support/PublicIdGeneratorTest.java
git commit -m "feat: add formal ingestion persistence mappings"
```

---

### Task 2: Add the Formal Elasticsearch Index Gateway

**Files:**
- Modify: `backend/src/main/java/com/laborlaw/ragkbdemo/config/RagAiProperties.java`
- Modify: `backend/src/main/resources/application.yml`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/ingestion/index/KnowledgeIndexDocument.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/ingestion/index/KnowledgeIndexGateway.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/ingestion/index/KnowledgeIndexException.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/ingestion/index/ElasticsearchKnowledgeIndexGateway.java`
- Modify: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/retrieval/ElasticsearchRetrievalCandidateGateway.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/ingestion/index/ElasticsearchKnowledgeIndexGatewayTest.java`
- Modify: `backend/src/test/java/com/laborlaw/ragkbdemo/rag/retrieval/ElasticsearchRetrievalCandidateGatewayTest.java`

**Interfaces:**
- Consumes: `RagAiProperties.elasticsearch`, Jackson, JDK `HttpClient`, positive persisted IDs, and dimension-limited vectors.
- Produces:
  - `void KnowledgeIndexGateway.initialize()`
  - `void KnowledgeIndexGateway.stage(List<KnowledgeIndexDocument> documents)`
  - `void KnowledgeIndexGateway.activate(List<String> documentIds)`
  - `void KnowledgeIndexGateway.supersede(List<String> documentIds)`
  - `void KnowledgeIndexGateway.delete(List<String> documentIds)`
  - retrieval from the configured formal index rather than the legacy index.

- [ ] **Step 1: Write failing configuration and local HTTP tests**

Add `knowledgeIndex` to the properties expectation:

```java
RagAiProperties.Elasticsearch elasticsearch =
        new RagAiProperties.Elasticsearch();
elasticsearch.setUrl(serverUrl());
elasticsearch.setKnowledgeIndex("formal-law-v1");
properties.setElasticsearch(elasticsearch);
```

Define a reusable document:

```java
private KnowledgeIndexDocument document(String status) {
    return new KnowledgeIndexDocument(
            "kb-v22-c0-a1b2c3d4e5f6",
            11L,
            22L,
            33L,
            status,
            "CN",
            "中华人民共和国劳动合同法",
            "legacy-import",
            "第一章",
            "第一条",
            "https://example.test/law",
            "合法引用片段",
            List.of(0.1, 0.2, 0.3),
            1,
            null,
            null);
}
```

Assert:

```java
gateway.initialize();
gateway.stage(List.of(document("INGESTING")));
gateway.activate(List.of("kb-v22-c0-a1b2c3d4e5f6"));
gateway.supersede(List.of("kb-v21-c0-f6e5d4c3b2a1"));
gateway.delete(List.of("kb-v22-c0-a1b2c3d4e5f6"));

assertThat(capturedPaths).containsExactly(
        "/formal-law-v1",
        "/formal-law-v1",
        "/formal-law-v1/_doc/kb-v22-c0-a1b2c3d4e5f6",
        "/formal-law-v1/_update/kb-v22-c0-a1b2c3d4e5f6",
        "/formal-law-v1/_update/kb-v21-c0-f6e5d4c3b2a1",
        "/formal-law-v1/_doc/kb-v22-c0-a1b2c3d4e5f6");
assertThat(capturedBodies.get(1))
        .contains("\"chunk_ref_id\":11")
        .contains("\"document_version_id\":22")
        .contains("\"ingestion_job_id\":33")
        .contains("\"document_status\":\"INGESTING\"")
        .doesNotContain("password", "api-key");
assertThat(capturedBodies.get(2))
        .contains("\"document_status\":\"PUBLISHED\"");
assertThat(capturedBodies.get(3))
        .contains("\"document_status\":\"SUPERSEDED\"");
```

Also add separate tests for:

- missing or invalid Elasticsearch URL -> `INDEX_CONFIGURATION_ERROR`;
- blank/unsafe index name -> `INDEX_CONFIGURATION_ERROR`;
- HTTP 401/403 -> `INDEX_CONFIGURATION_ERROR`;
- HTTP 408/429/5xx and connection failure -> `INDEX_UNAVAILABLE`;
- other 4xx -> `INDEX_PROTOCOL_ERROR`; 2xx mutation responses are accepted
  without parsing or retaining their response bodies;
- partial stage failure stops and reports the safe code;
- delete tolerates `404`;
- exception messages and cause chains contain no URL credentials, document
  content, vectors, or response body marker.

Update the retrieval test to expect:

```java
assertThat(capturedPath.get())
        .isEqualTo("/formal-law-v1/_search");
```

- [ ] **Step 2: Run focused tests and confirm RED**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' '-Dtest=ElasticsearchKnowledgeIndexGatewayTest,ElasticsearchRetrievalCandidateGatewayTest' test
```

Expected: compilation fails because the formal-index types and configuration
property do not exist.

- [ ] **Step 3: Add the formal index configuration**

Extend `RagAiProperties.Elasticsearch`:

```java
private String knowledgeIndex = "legal_knowledge_index_v1";

public String getKnowledgeIndex() {
    return knowledgeIndex;
}

public void setKnowledgeIndex(String knowledgeIndex) {
    this.knowledgeIndex = knowledgeIndex;
}
```

Add to `application.yml`:

```yaml
rag:
  ai:
    elasticsearch:
      knowledge-index: ${RAG_AI_KNOWLEDGE_INDEX:legal_knowledge_index_v1}
```

The retrieval adapter must build `/{knowledgeIndex}/_search`. Validate the
index with `^[a-z0-9][a-z0-9._-]{0,127}$` before using it as a path segment.

- [ ] **Step 4: Add the formal index domain and gateway**

Create:

```java
public record KnowledgeIndexDocument(
        String esDocumentId,
        long chunkRefId,
        long documentVersionId,
        long ingestionJobId,
        String documentStatus,
        String jurisdictionCode,
        String sourceTitle,
        String sourceLabel,
        String section,
        String articleNo,
        String sourceUrl,
        String content,
        List<Double> contentVector,
        int authorityLevel,
        LocalDate effectiveFrom,
        LocalDate effectiveTo
) {
    public KnowledgeIndexDocument {
        if (esDocumentId == null || esDocumentId.isBlank()) {
            throw new IllegalArgumentException("esDocumentId must not be blank");
        }
        if (chunkRefId <= 0 || documentVersionId <= 0 || ingestionJobId <= 0) {
            throw new IllegalArgumentException("formal IDs must be positive");
        }
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("content must not be blank");
        }
        contentVector = List.copyOf(
                contentVector == null ? List.of() : contentVector);
        if (contentVector.isEmpty()) {
            throw new IllegalArgumentException("contentVector must not be empty");
        }
    }
}
```

Create the interface:

```java
public interface KnowledgeIndexGateway {
    void initialize();
    void stage(List<KnowledgeIndexDocument> documents);
    void activate(List<String> documentIds);
    void supersede(List<String> documentIds);
    void delete(List<String> documentIds);
}
```

Create the safe exception:

```java
public final class KnowledgeIndexException extends RuntimeException {
    private final String diagnosticCode;

    public KnowledgeIndexException(String diagnosticCode, String message) {
        super(message);
        this.diagnosticCode = diagnosticCode;
    }

    public String getDiagnosticCode() {
        return diagnosticCode;
    }
}
```

- [ ] **Step 5: Implement the JDK HTTP adapter**

Validate the base URL as an absolute HTTP(S) URI with a nonblank host and no
user-info, query, or fragment. Validate the index name before interpolation.
Use these exact endpoint methods:

```java
private URI indexUri() {
    return URI.create(validatedBaseUrl() + "/" + validatedIndexName());
}

private URI documentUri(String id) {
    return URI.create(indexUri() + "/_doc/" + encode(id));
}

private URI updateUri(String id) {
    return URI.create(indexUri() + "/_update/" + encode(id));
}
```

The index mapping must declare:

```java
Map<String, Object> fields = new LinkedHashMap<>();
fields.put("chunk_ref_id", Map.of("type", "long"));
fields.put("document_version_id", Map.of("type", "long"));
fields.put("ingestion_job_id", Map.of("type", "long"));
fields.put("document_status", Map.of("type", "keyword"));
fields.put("jurisdiction_code", Map.of("type", "keyword"));
fields.put("source_title", textWithKeyword());
fields.put("source_label", Map.of("type", "keyword"));
fields.put("section", textWithKeyword());
fields.put("article_no", Map.of("type", "keyword"));
fields.put("source_url", Map.of("type", "keyword"));
fields.put("content", Map.of("type", "text"));
fields.put("content_vector", denseVectorField());
fields.put("authority_level", Map.of("type", "integer"));
fields.put("effective_from", dateField());
fields.put("effective_to", dateField());
```

`stage` must reject any input whose status is not `INGESTING`, then PUT every
document with a payload built from all record fields. `activate` must POST:

```json
{"doc":{"document_status":"PUBLISHED"}}
```

`supersede` uses the same update endpoint with:

```json
{"doc":{"document_status":"SUPERSEDED"}}
```

`delete` must issue DELETE for every deterministic ID and accept 2xx or 404.
Use a 15-second request timeout, optional Basic authentication, exact safe
error codes, and sanitized exceptions with no raw request/response cause.

- [ ] **Step 6: Run formal-index and retrieval tests**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' '-Dtest=ElasticsearchKnowledgeIndexGatewayTest,ElasticsearchRetrievalCandidateGatewayTest,LegalRetrievalServiceTest' test
```

Expected: all selected tests pass. Confirm the legacy `EsIndexServiceTest`
expectations still target `legal_chunk_index_g5`.

- [ ] **Step 7: Commit Task 2**

```powershell
git add -- backend/src/main/java/com/laborlaw/ragkbdemo/config/RagAiProperties.java backend/src/main/resources/application.yml backend/src/main/java/com/laborlaw/ragkbdemo/ingestion/index backend/src/main/java/com/laborlaw/ragkbdemo/rag/retrieval/ElasticsearchRetrievalCandidateGateway.java backend/src/test/java/com/laborlaw/ragkbdemo/ingestion/index backend/src/test/java/com/laborlaw/ragkbdemo/rag/retrieval/ElasticsearchRetrievalCandidateGatewayTest.java
git commit -m "feat: add formal knowledge index gateway"
```

---

### Task 3: Add Transactional Ingestion Preparation and Finalization

**Files:**
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/ingestion/LegacyChunkDraft.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/ingestion/PreparedChunkRef.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/ingestion/LegacyIngestionPreparation.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/ingestion/LegacyIngestionJobView.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/ingestion/LegacyIngestionDisposition.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/service/LegacyIngestionPersistenceService.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/service/LegacyIngestionPersistenceServiceTest.java`

**Interfaces:**
- Consumes: eligible legacy metadata, content hash, deterministic chunk drafts, formal index name, and the Task 1 mappings.
- Produces:
  - `LegacyIngestionPreparation prepare(long legacyDocumentId, String expectedContentHash, List<LegacyChunkDraft> chunks)`
  - `LegacyIngestionPreparation reloadExisting(long legacyDocumentId, String expectedContentHash)`
  - `LegacyIngestionJobView finalizeSuccess(long jobId)`
  - `LegacyIngestionJobView markFailed(long jobId, int chunksIndexed, String errorCode, String safeMessage)`
  - `LegacyIngestionJobView findByJobKey(String jobKey)`.

- [ ] **Step 1: Write failing persistence behavior tests**

Create fixtures:

```java
private List<LegacyChunkDraft> drafts() {
    return List.of(
            new LegacyChunkDraft(
                    0, "第一章", "第一条", "第一条 正文",
                    sha256("第一条 正文")),
            new LegacyChunkDraft(
                    1, "第一章", "第二条", "第二条 正文",
                    sha256("第二条 正文")));
}
```

Start with this concrete creation test:

```java
@Test
void firstPreparationCreatesDraftFormalRowsAndRunningJob() {
    LegalDocument source = eligibleSource(7L, "第一条 正文");
    when(legalDocumentMapper.selectById(7L)).thenReturn(source);
    when(linkMapper.selectOne(any())).thenReturn(null);
    doAnswer(invocation -> {
        ((KnowledgeDocument) invocation.getArgument(0)).setId(21L);
        return 1;
    }).when(documentMapper).insert(any());
    doAnswer(invocation -> {
        ((KbDocumentVersion) invocation.getArgument(0)).setId(22L);
        return 1;
    }).when(versionMapper).insert(any());
    doAnswer(invocation -> {
        ((KbIngestionJob) invocation.getArgument(0)).setId(33L);
        return 1;
    }).when(jobMapper).insert(any());
    AtomicLong chunkIds = new AtomicLong(10L);
    doAnswer(invocation -> {
        ((KbChunkRef) invocation.getArgument(0))
                .setId(chunkIds.incrementAndGet());
        return 1;
    }).when(chunkMapper).insert(any());

    LegacyIngestionPreparation result = service.prepare(
            7L, sha256(source.getRawText()), drafts());

    assertThat(result.disposition())
            .isEqualTo(LegacyIngestionDisposition.EXECUTE);
    assertThat(result.document().getStatus()).isEqualTo("DRAFT");
    assertThat(result.version().getValidityStatus()).isEqualTo("PENDING");
    assertThat(result.version().getReviewStatus()).isEqualTo("PENDING");
    assertThat(result.job().getStatus()).isEqualTo("RUNNING");
    assertThat(result.chunks()).hasSize(2);
}
```

Add distinct tests for unchanged `SUCCEEDED`, unchanged `RUNNING`, failed retry,
changed content, successful finalization, unique-key race reload, and safe
failure persistence. Their decisive assertions are:

```java
assertThat(existing.disposition())
        .isEqualTo(LegacyIngestionDisposition.RETURN_EXISTING);
assertThat(retried.job().getAttemptNo()).isEqualTo(2);
assertThat(changed.version().getDocumentId())
        .isEqualTo(existingLink.getDocumentId());
assertThat(finalized.status()).isEqualTo("SUCCEEDED");
assertThat(service.reloadExisting(7L, hash).job().getId())
        .isEqualTo(winningJob.getId());
assertThat(failed.errorCode()).isEqualTo("INGESTION_SEARCH_UNAVAILABLE");
assertThat(persistedJob.getErrorMessage())
        .isEqualTo("正式知识索引暂时不可用");
```
Use Mockito `ArgumentCaptor`s to assert:

```java
assertThat(document.getStatus()).isEqualTo("DRAFT");
assertThat(version.getValidityStatus()).isEqualTo("PENDING");
assertThat(version.getReviewStatus()).isEqualTo("PENDING");
assertThat(job.getStatus()).isEqualTo("RUNNING");
assertThat(job.getIdempotencyKey())
        .isEqualTo("legacy-import:7:" + contentHash);
assertThat(chunkRef.getEsDocumentId())
        .isEqualTo("kb-v22-c0-" + chunkHash.substring(0, 12));
assertThat(chunkRef.getStatus()).isEqualTo("ACTIVE");
```

- [ ] **Step 2: Run the persistence test and confirm RED**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' -Dtest=LegacyIngestionPersistenceServiceTest test
```

Expected: compilation fails because the ingestion records and persistence
service do not exist.

- [ ] **Step 3: Add immutable ingestion records**

Create:

```java
public record LegacyChunkDraft(
        int chunkNo,
        String sectionPath,
        String articleNo,
        String content,
        String contentSha256
) {
    public LegacyChunkDraft {
        if (chunkNo < 0) {
            throw new IllegalArgumentException("chunkNo must not be negative");
        }
        content = content == null ? "" : content.trim();
        if (content.isEmpty()) {
            throw new IllegalArgumentException("content must not be blank");
        }
        if (contentSha256 == null
                || !contentSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(
                    "contentSha256 must be lowercase SHA-256");
        }
    }
}
```

```java
public record PreparedChunkRef(
        long chunkRefId,
        long documentVersionId,
        long ingestionJobId,
        String esDocumentId,
        LegacyChunkDraft draft
) {
}
```

```java
public enum LegacyIngestionDisposition {
    EXECUTE, RETURN_EXISTING
}
```

`LegacyIngestionJobView` is a record whose JSON names match the design:

```java
public record LegacyIngestionJobView(
        @JsonProperty("job_key") String jobKey,
        @JsonProperty("legacy_document_id") Long legacyDocumentId,
        @JsonProperty("document_id") Long documentId,
        @JsonProperty("document_version_id") Long documentVersionId,
        String status,
        @JsonProperty("attempt_no") Integer attemptNo,
        @JsonProperty("chunks_total") Integer chunksTotal,
        @JsonProperty("chunks_indexed") Integer chunksIndexed,
        @JsonProperty("error_code") String errorCode,
        @JsonProperty("created_at") LocalDateTime createdAt,
        @JsonProperty("started_at") LocalDateTime startedAt,
        @JsonProperty("finished_at") LocalDateTime finishedAt
) {
}
```

`LegacyIngestionPreparation` contains:

```java
public record LegacyIngestionPreparation(
        LegacyIngestionDisposition disposition,
        LegacyDocument source,
        KnowledgeDocument document,
        KbDocumentVersion version,
        KbIngestionJob job,
        List<PreparedChunkRef> chunks,
        List<String> previousEsDocumentIds
) {
    public LegacyIngestionPreparation {
        chunks = List.copyOf(chunks);
        previousEsDocumentIds = List.copyOf(previousEsDocumentIds);
    }
}
```

- [ ] **Step 4: Implement preparation as a short transaction**

Annotate `prepare` with `@Transactional(rollbackFor = Exception.class)`. It
must:

1. Reload the legacy row and reject a changed content hash with a safe
   `409` `ApiOperationException`.
2. Find or create the bridge and draft formal document.
3. Find or create the version by `(document_id, content_sha256)`.
4. Find the job by deterministic `idempotency_key`.
5. Return `RETURN_EXISTING` for `SUCCEEDED` or `RUNNING`.
6. For `FAILED`, set `RUNNING`, increment `attempt_no`, reset indexed count and
   safe errors, and reuse existing chunk references.
7. For a new job, insert it before inserting each chunk reference.
8. Insert chunk refs with:

```java
String chunkKey = "c" + draft.chunkNo() + ":"
        + draft.contentSha256().substring(0, 12);
String esDocumentId = "kb-v" + version.getId()
        + "-c" + draft.chunkNo() + "-"
        + draft.contentSha256().substring(0, 12);
```

9. Set `token_count=0`, the configured formal index, `ACTIVE`, and the
   deterministic metadata.
10. Load active chunk-reference ES IDs for the document's previous
    `current_version_id` into `previousEsDocumentIds`.
11. Allow duplicate-key exceptions to roll back the entire preparation
    transaction. The orchestration service catches that exception and invokes
    `reloadExisting(legacyDocumentId, expectedContentHash)`, which returns the
    winning rows without performing inserts.

`reloadExisting` performs read-only mapper queries, verifies that the winning
version hash equals the requested hash, and loads the same chunk references and
previous-version ES IDs without inserting rows.

Generate formal IDs using `PublicIdGenerator`. Map document types exactly:

```java
private String documentType(String value) {
    String normalized = normalize(value).toUpperCase(Locale.ROOT);
    return switch (normalized) {
        case "", "LAW", "LOCAL_LAW", "REGULATION" -> "LAW";
        case "JUDICIAL_INTERPRETATION" -> "JUDICIAL_INTERPRETATION";
        case "POLICY" -> "POLICY";
        default -> throw new ApiOperationException(
                400, "旧文档类型不支持正式摄取");
    };
}
```

- [ ] **Step 5: Implement finalization, failure, and status projection**

`finalizeSuccess` must transactionally:

```java
job.setStatus("SUCCEEDED");
job.setChunksIndexed(job.getChunksTotal());
job.setFinishedAt(now);
job.setErrorCode(null);
job.setErrorMessage(null);

version.setValidityStatus("EFFECTIVE");
version.setReviewStatus("APPROVED");
version.setReviewedAt(now);

Long oldVersionId = document.getCurrentVersionId();
document.setCurrentVersionId(version.getId());
document.setStatus("PUBLISHED");
```

If `oldVersionId` is non-null and differs from the new version, update its
`kb_chunk_ref` rows from `ACTIVE` to `SUPERSEDED`. Do not modify legacy chunks.

`markFailed` must set `FAILED`, bounded indexed count, fixed diagnostic code,
the supplied fixed safe message, and `finished_at`. Never pass through an
exception message.

`findByJobKey` joins through version/document/bridge using mapper queries and
returns `null` when absent.

- [ ] **Step 6: Run the focused persistence tests**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' '-Dtest=LegacyIngestionPersistenceServiceTest,FormalIngestionMappingContractTest' test
```

Expected: all selected tests pass.

- [ ] **Step 7: Commit Task 3**

```powershell
git add -- backend/src/main/java/com/laborlaw/ragkbdemo/ingestion/LegacyChunkDraft.java backend/src/main/java/com/laborlaw/ragkbdemo/ingestion/PreparedChunkRef.java backend/src/main/java/com/laborlaw/ragkbdemo/ingestion/LegacyIngestionPreparation.java backend/src/main/java/com/laborlaw/ragkbdemo/ingestion/LegacyIngestionJobView.java backend/src/main/java/com/laborlaw/ragkbdemo/ingestion/LegacyIngestionDisposition.java backend/src/main/java/com/laborlaw/ragkbdemo/service/LegacyIngestionPersistenceService.java backend/src/test/java/com/laborlaw/ragkbdemo/service/LegacyIngestionPersistenceServiceTest.java
git commit -m "feat: prepare formal legacy ingestion jobs"
```

---

### Task 4: Add the Synchronous Ingestion Orchestrator

**Files:**
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/ingestion/LegacyKnowledgeIngestionException.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/service/LegacyKnowledgeIngestionService.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/service/LegacyKnowledgeIngestionServiceTest.java`

**Interfaces:**
- Consumes: `LegalDocumentMapper`, `EsIndexService.splitLegalDocument`, `EmbeddingGateway`, `LegacyIngestionPersistenceService`, and `KnowledgeIndexGateway`.
- Produces:
  - `LegacyIngestionJobView importLegacy(long legacyDocumentId)`
  - `LegacyIngestionJobView getStatus(String jobKey)`.

- [ ] **Step 1: Write failing eligibility and orchestration tests**

Use these concrete eligibility tests:

```java
@ParameterizedTest
@ValueSource(strings = {"EFFECTIVE", "effective", "ACTIVE", "有效", "现行有效"})
void acceptsApprovedEffectiveStatuses(String status) {
    LegalDocument source = source(status, "第一条 正文");
    when(legalDocumentMapper.selectById(7L)).thenReturn(source);
    when(esIndexService.splitLegalDocument(source.getRawText()))
            .thenReturn(List.of(chunk(0, "第一条", "第一条 正文")));
    when(persistenceService.prepare(eq(7L), anyString(), anyList()))
            .thenReturn(existingPreparation("SUCCEEDED"));

    assertThat(service.importLegacy(7L).status()).isEqualTo("SUCCEEDED");
}

@ParameterizedTest
@NullAndEmptySource
@ValueSource(strings = {"DRAFT", "EXPIRED", "REPEALED", "未知"})
void rejectsUnapprovedEffectiveStatuses(String status) {
    when(legalDocumentMapper.selectById(7L))
            .thenReturn(source(status, "第一条 正文"));

    assertThatThrownBy(() -> service.importLegacy(7L))
            .isInstanceOf(ApiOperationException.class)
            .extracting("statusCode")
            .isEqualTo(400);
    verifyNoInteractions(
            embeddingGateway, knowledgeIndexGateway, persistenceService);
}
```

Add distinct tests for missing, disabled, blank-title, and blank-content input;
existing `SUCCEEDED` and `RUNNING` jobs; Embedding, stage, activation,
supersession, finalization, and compensation failures; and safe exception
chains. Use the following decisive order and compensation assertions.

Use Mockito `InOrder`:

```java
InOrder order = inOrder(
        embeddingGateway, knowledgeIndexGateway, persistenceService);
order.verify(embeddingGateway, times(2)).embed(anyString());
order.verify(knowledgeIndexGateway).initialize();
order.verify(knowledgeIndexGateway).stage(anyList());
order.verify(knowledgeIndexGateway).activate(anyList());
order.verify(knowledgeIndexGateway).supersede(
        preparation.previousEsDocumentIds());
order.verify(persistenceService).finalizeSuccess(33L);

verify(knowledgeIndexGateway).delete(newDocumentIds);
verify(knowledgeIndexGateway).activate(
        preparation.previousEsDocumentIds());
assertThat(failedJob.errorCode())
        .isEqualTo("INGESTION_SEARCH_UNAVAILABLE");
assertThat(compensationFailure.getDiagnosticCode())
        .isEqualTo("INGESTION_COMPENSATION_INCOMPLETE");
assertThat(stackTrace(compensationFailure))
        .doesNotContain(
                "第一条 正文",
                "[0.1, 0.2]",
                "secret-api-key",
                "provider-body-marker");
```

- [ ] **Step 2: Run the orchestrator test and confirm RED**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' -Dtest=LegacyKnowledgeIngestionServiceTest test
```

Expected: compilation fails because the service and exception do not exist.

- [ ] **Step 3: Add the safe ingestion exception**

Create:

```java
public final class LegacyKnowledgeIngestionException
        extends RuntimeException {
    private final int statusCode;
    private final String diagnosticCode;
    private final LegacyIngestionJobView job;

    public LegacyKnowledgeIngestionException(
            int statusCode,
            String diagnosticCode,
            String safeMessage,
            LegacyIngestionJobView job
    ) {
        super(safeMessage);
        this.statusCode = statusCode;
        this.diagnosticCode = diagnosticCode;
        this.job = job;
    }

    public int getStatusCode() {
        return statusCode;
    }

    public String getDiagnosticCode() {
        return diagnosticCode;
    }

    public LegacyIngestionJobView getJob() {
        return job;
    }
}
```

Do not provide a constructor that accepts a cause.

- [ ] **Step 4: Implement validation, splitting, and deterministic drafts**

The service first loads the legacy source. Use:

```java
private static final Set<String> EFFECTIVE_STATUSES =
        Set.of("EFFECTIVE", "ACTIVE", "有效", "现行有效");

private boolean isEffective(String value) {
    String normalized = value == null ? "" : value.trim();
    String comparable = normalized.chars().allMatch(ch -> ch < 128)
            ? normalized.toUpperCase(Locale.ROOT)
            : normalized;
    return EFFECTIVE_STATUSES.contains(comparable);
}
```

Reject missing ID with 404 and invalid content/title/status with 400. Split:

```java
List<LegacyChunkDraft> drafts = esIndexService
        .splitLegalDocument(source.getRawText())
        .stream()
        .map(chunk -> new LegacyChunkDraft(
                chunk.chunkIndex(),
                chunk.sectionTitle(),
                chunk.articleNo(),
                chunk.content(),
                sha256(chunk.content())))
        .toList();
```

Reject an empty draft list. Calculate the full UTF-8 content hash and pass it
with the drafts to `persistenceService.prepare`. Recover a unique-key race only
after the failed preparation transaction has unwound:

```java
LegacyIngestionPreparation preparation;
try {
    preparation = persistenceService.prepare(
            legacyDocumentId, contentHash, drafts);
} catch (DuplicateKeyException race) {
    preparation = persistenceService.reloadExisting(
            legacyDocumentId, contentHash);
}
```

- [ ] **Step 5: Implement the two external phases and compensation**

Return immediately for `RETURN_EXISTING`. For `EXECUTE`:

```java
List<KnowledgeIndexDocument> documents = new ArrayList<>();
for (PreparedChunkRef chunk : preparation.chunks()) {
    List<Double> vector = embeddingGateway.embed(chunk.draft().content());
    documents.add(toIndexDocument(preparation, chunk, vector));
}

knowledgeIndexGateway.initialize();
knowledgeIndexGateway.stage(documents);
List<String> ids = documents.stream()
        .map(KnowledgeIndexDocument::esDocumentId)
        .toList();
knowledgeIndexGateway.activate(ids);
knowledgeIndexGateway.supersede(
        preparation.previousEsDocumentIds());
return persistenceService.finalizeSuccess(preparation.job().getId());
```

The payload uses `INGESTING`, positive persisted IDs, `CN`, mapped authority,
nonblank source label, and null legacy dates.

Map failures:

```java
private static final String CONFIGURATION =
        "INGESTION_CONFIGURATION_ERROR";
private static final String EMBEDDING_UNAVAILABLE =
        "INGESTION_EMBEDDING_UNAVAILABLE";
private static final String SEARCH_UNAVAILABLE =
        "INGESTION_SEARCH_UNAVAILABLE";
private static final String SEARCH_PROTOCOL =
        "INGESTION_SEARCH_PROTOCOL_ERROR";
private static final String COMPENSATION_INCOMPLETE =
        "INGESTION_COMPENSATION_INCOMPLETE";
```

On any failure after preparation:

1. delete all new deterministic IDs;
2. reactivate every `previousEsDocumentId` to `PUBLISHED`;
3. if compensation succeeds, mark the job failed with the mapped original
   code and a fixed Chinese message;
4. if compensation fails, mark it with `INGESTION_COMPENSATION_INCOMPLETE`;
5. throw `LegacyKnowledgeIngestionException(503, code, fixedMessage, job)`;
6. never attach the original exception.

If `finalizeSuccess` fails, attempt the same compensation and allow the
existing safe global database handler to return 500 after best-effort failure
recording.

- [ ] **Step 6: Implement status lookup**

```java
public LegacyIngestionJobView getStatus(String jobKey) {
    if (jobKey == null
            || !jobKey.matches("[0-9ABCDEFGHJKMNPQRSTVWXYZ]{26}")) {
        throw new ApiOperationException(400, "任务标识格式不正确");
    }
    LegacyIngestionJobView view =
            persistenceService.findByJobKey(jobKey);
    if (view == null) {
        throw new ApiOperationException(404, "摄取任务不存在");
    }
    return view;
}
```

- [ ] **Step 7: Run orchestrator and dependency regressions**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' '-Dtest=LegacyKnowledgeIngestionServiceTest,LegacyIngestionPersistenceServiceTest,ExistingEmbeddingGatewayTest,EsIndexServiceTest' test
```

Expected: all selected tests pass.

- [ ] **Step 8: Commit Task 4**

```powershell
git add -- backend/src/main/java/com/laborlaw/ragkbdemo/ingestion/LegacyKnowledgeIngestionException.java backend/src/main/java/com/laborlaw/ragkbdemo/service/LegacyKnowledgeIngestionService.java backend/src/test/java/com/laborlaw/ragkbdemo/service/LegacyKnowledgeIngestionServiceTest.java
git commit -m "feat: orchestrate formal legacy ingestion"
```

---

### Task 5: Add the Protected Import and Status API

**Files:**
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/controller/LegacyKnowledgeIngestionController.java`
- Modify: `backend/src/main/java/com/laborlaw/ragkbdemo/controller/GlobalExceptionHandler.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/controller/LegacyKnowledgeIngestionControllerTest.java`

**Interfaces:**
- Consumes: Task 4 service methods and the existing `/api/admin/**` access/audit interceptors.
- Produces:
  - `POST /api/admin/knowledge/imports/legacy/{legacyDocumentId}`
  - `GET /api/admin/knowledge/imports/{jobKey}`
  - structured safe `503` responses with failed-job data.

- [ ] **Step 1: Write failing MVC tests**

Use:

```java
@WebMvcTest(LegacyKnowledgeIngestionController.class)
@Import({WebMvcConfig.class, AdminAccountRegistry.class})
@TestPropertySource(properties =
        "app.admin.accounts=editor|local-admin-token|KNOWLEDGE_READ,KNOWLEDGE_WRITE")
class LegacyKnowledgeIngestionControllerTest {
}
```

Cover:

```java
@Test
void postReturnsUnifiedSuccessfulJob() throws Exception {
    when(service.importLegacy(7L)).thenReturn(successfulView());

    mockMvc.perform(post(
            "/api/admin/knowledge/imports/legacy/{legacyDocumentId}", 7L)
            .header("X-Admin-Token", "local-admin-token"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.job_key").value(JOB_KEY))
            .andExpect(jsonPath("$.data.legacy_document_id").value(7))
            .andExpect(jsonPath("$.data.document_version_id").value(22))
            .andExpect(jsonPath("$.data.status").value("SUCCEEDED"));
}
```

Add tests for GET, 400, 404, 503 with `data.job_key`, missing token, wrong token,
and a response-body scan that excludes content/vector/credential/provider
markers. Verify both interceptors receive `/api/admin/**`.

- [ ] **Step 2: Run the MVC test and confirm RED**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' -Dtest=LegacyKnowledgeIngestionControllerTest test
```

Expected: compilation fails because the controller and handler do not exist.

- [ ] **Step 3: Add the controller**

Create:

```java
@RestController
@RequestMapping("/api/admin/knowledge/imports")
public class LegacyKnowledgeIngestionController {
    private final LegacyKnowledgeIngestionService service;

    public LegacyKnowledgeIngestionController(
            LegacyKnowledgeIngestionService service
    ) {
        this.service = service;
    }

    @PostMapping("/legacy/{legacyDocumentId}")
    public ApiResponse<LegacyIngestionJobView> importLegacy(
            @PathVariable long legacyDocumentId
    ) {
        return ApiResponse.success(
                service.importLegacy(legacyDocumentId));
    }

    @GetMapping("/{jobKey}")
    public ApiResponse<LegacyIngestionJobView> status(
            @PathVariable String jobKey
    ) {
        return ApiResponse.success(service.getStatus(jobKey));
    }
}
```

- [ ] **Step 4: Add the safe ingestion exception handler**

Add before the catch-all handler:

```java
@ExceptionHandler(LegacyKnowledgeIngestionException.class)
public ResponseEntity<ApiResponse<LegacyIngestionJobView>>
handleLegacyIngestion(LegacyKnowledgeIngestionException ex) {
    return ResponseEntity.status(ex.getStatusCode())
            .body(ApiResponse.error(
                    ex.getStatusCode(),
                    ex.getMessage(),
                    ex.getJob()));
}
```

Do not log the exception or its job content in this handler.

- [ ] **Step 5: Run MVC, access, and audit tests**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' '-Dtest=LegacyKnowledgeIngestionControllerTest,AdminAccessInterceptorTest,AdminAuditInterceptorTest' test
```

Expected: all selected tests pass.

- [ ] **Step 6: Commit Task 5**

```powershell
git add -- backend/src/main/java/com/laborlaw/ragkbdemo/controller/LegacyKnowledgeIngestionController.java backend/src/main/java/com/laborlaw/ragkbdemo/controller/GlobalExceptionHandler.java backend/src/test/java/com/laborlaw/ragkbdemo/controller/LegacyKnowledgeIngestionControllerTest.java
git commit -m "feat: expose protected legacy ingestion API"
```

---

### Task 6: Full Verification and Handoff

**Files:**
- Modify: `docs/next-conversation-prompt.md`
- Verify only: `frontend/**`

**Interfaces:**
- Consumes: Tasks 1–5.
- Produces: fresh verification evidence and an accurate handoff for the next `/api/qa/ask` milestone.

- [ ] **Step 1: Run all focused ingestion tests**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' '-Dtest=FlywayMigrationContractTest,FormalIngestionMappingContractTest,PublicIdGeneratorTest,ElasticsearchKnowledgeIndexGatewayTest,ElasticsearchRetrievalCandidateGatewayTest,LegacyIngestionPersistenceServiceTest,LegacyKnowledgeIngestionServiceTest,LegacyKnowledgeIngestionControllerTest' test
```

Expected: every selected test passes with zero failures/errors. Record the
exact fresh count.

- [ ] **Step 2: Run complete backend tests and package**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' test
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' package -DskipTests
```

Expected: both commands exit 0. Record the exact Surefire total rather than
copying the historical 103.

- [ ] **Step 3: Prove no frontend feature change and run frontend verification**

Use the approved design commit as the fixed implementation baseline:

```powershell
git diff --name-only f016150..HEAD -- frontend
npm.cmd test -- --run
npm.cmd run build
```

Run the npm commands from:

`D:\AI_project\LaborLaw-import-wy-core\frontend`

Expected: the Git command prints no paths, 22 tests pass unless the existing
suite has independently changed, and the build exits 0. Record fresh output.

- [ ] **Step 4: Run scope and safety scans**

Run from the repository root:

```powershell
rg -n '(/api/qa/ask|PostMapping\s*\(\s*"/ask")' backend/src/main/java
rg -n '(log|logger)\.(trace|debug|info|warn|error).*?(rawText|content|vector|apiKey|Authorization|password)' backend/src/main/java/com/laborlaw/ragkbdemo/ingestion backend/src/main/java/com/laborlaw/ragkbdemo/service/LegacyKnowledgeIngestionService.java
git diff --name-only f016150..HEAD -- backend/src/main/java/com/laborlaw/ragkbdemo/service/LegalDocumentIndexService.java
git diff --name-only f016150..HEAD -- backend/src/main/resources/db/migration/V1__knowledge_and_legacy_index_schema.sql backend/src/main/resources/db/migration/V2__qa_and_ai_schema.sql backend/src/main/resources/db/migration/V3__cross_domain_constraints_and_seed.sql
git diff --check
git status --short
```

Expected:

- no `/api/qa/ask`;
- no sensitive ingestion logs;
- no legacy indexing service or V1–V3 changes;
- no whitespace errors;
- only the preserved pre-existing database-design document remains unstaged.

- [ ] **Step 5: Update the handoff with exact evidence**

Update `docs/next-conversation-prompt.md` to record:

- the exact focused/backend/frontend test counts and build/package outcomes;
- V4 bridge, formal persistence mappings, formal index gateway, synchronous
  orchestration, protected POST/GET endpoints, idempotency, retry, staging,
  activation, compensation, and version publication;
- the new `RAG_AI_KNOWLEDGE_INDEX` setting;
- that legacy tables and `legal_chunk_index_g5` remain untouched;
- that existing legacy ES documents still remain incompatible, while newly
  promoted documents now use the formal citation contract;
- that no real MySQL, Elasticsearch, Embedding, or Chat connectivity was
  verified;
- that a process crash can leave a synchronous job `RUNNING`;
- that the next recommended milestone is `/api/qa/ask` only after a compatible
  formal-index fixture or real promoted document is available.

Do not claim real external connectivity.

- [ ] **Step 6: Commit the handoff**

```powershell
git add -- docs/next-conversation-prompt.md
git commit -m "docs: record formal legacy ingestion milestone"
```

- [ ] **Step 7: Review final branch state**

Run:

```powershell
git status --short --branch
git log -10 --oneline --decorate
```

Expected: only the preserved pre-existing modification to
`docs/superpowers/specs/2026-07-18-labor-law-database-design.md` remains.
Do not merge, push, delete the branch, or clean the worktree without a separate
user choice.
