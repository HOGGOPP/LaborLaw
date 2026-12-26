# Local Real-Service Integration and Frontend Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver a repeatable local MySQL/Elasticsearch/Zhipu workflow and replace the consultation and ordinary history demonstrations with real, session-secured backend data.

**Architecture:** Extend the existing OpenAI-compatible adapters instead of adding a Zhipu SDK, reuse the proven legacy-to-formal-index ingestion pipeline for the eight fixed JSON datasets, and expose a new read-only current-session history boundary. Keep machine-local services, credentials, logs, and PID state under ignored `.local/`; the Vue frontend stores only the anonymous QA session in `sessionStorage`.

**Tech Stack:** Java 17, Spring Boot 3.5, MyBatis-Plus, Flyway, Java HTTP Client, Vue 3, Element Plus, Axios, Vitest, PowerShell 5.1+, MySQL 8.4.10, Elasticsearch 8.19.0, Zhipu `glm-4.7`, Zhipu `embedding-3` at 2048 dimensions.

## Global Constraints

- Work only in `D:\AI_project\LaborLaw-import-wy-core`.
- Preserve and never stage or modify the user's existing changes in `docs/next-conversation-prompt.md` and `docs/superpowers/specs/2026-07-18-labor-law-database-design.md`.
- Use `https://open.bigmodel.cn/api/paas/v4`, chat model `glm-4.7`, embedding model `embedding-3`, and embedding dimension `2048`.
- Never commit `.local/`, credentials, service data, archives, logs, PID files, administrator tokens, or QA session tokens.
- The frontend never calls Zhipu directly and never receives `ZAI_API_KEY`.
- Elasticsearch binds only to `127.0.0.1`; MySQL uses a project application account with a non-empty password.
- The public history endpoint exposes only the authenticated anonymous session. Administrator and QA session tokens are not interchangeable.
- The fixed local importer reads only the eight approved files under `request/data`; it does not accept an arbitrary path from HTTP.
- Contract review and feedback remain explicit demonstration/not-connected surfaces.
- Use strict TDD for every behavior change and make one focused commit per task.
- Use the project Maven executable:
  `D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd`.

---

## File and Responsibility Map

### Backend provider compatibility

- Modify `backend/src/main/java/com/laborlaw/ragkbdemo/config/RagAiProperties.java`
  - owns the provider-neutral structured-output mode.
- Modify `backend/src/main/resources/application.yml`
  - binds Zhipu-compatible environment defaults without storing a key.
- Modify `backend/src/main/java/com/laborlaw/ragkbdemo/rag/generation/OpenAiCompatibleChatGenerationGateway.java`
  - emits either OpenAI `json_schema` or Zhipu-compatible `json_object`.
- Modify `backend/src/main/java/com/laborlaw/ragkbdemo/service/EsIndexService.java`
  - sends an explicit supported embedding dimension.

### Current-session history

- Create `backend/src/main/java/com/laborlaw/ragkbdemo/security/QaSessionAccessVerifier.java`
  - centralizes loaded-session token/status/expiry checks.
- Modify `backend/src/main/java/com/laborlaw/ragkbdemo/service/QaAskPreparationService.java`
  - delegates existing-session validation to the verifier while preserving its row lock.
- Create `backend/src/main/java/com/laborlaw/ragkbdemo/service/QaSessionHistoryService.java`
  - owns session-scoped answer, question, claim, and citation assembly.
- Create `backend/src/main/java/com/laborlaw/ragkbdemo/controller/QaSessionHistoryController.java`
  - exposes the authenticated page endpoint.
- Create `backend/src/main/java/com/laborlaw/ragkbdemo/vo/QaSessionHistoryItemVO.java`
  - stable public history item contract.

### Fixed local dataset import

- Create `backend/src/main/resources/local-knowledge-manifest.json`
  - fixed metadata for exactly eight datasets.
- Create `backend/src/main/java/com/laborlaw/ragkbdemo/local/LocalKnowledgeManifest.java`
  - manifest types and validation.
- Create `backend/src/main/java/com/laborlaw/ragkbdemo/local/LocalKnowledgeDatasetService.java`
  - path containment, JSON parsing, stable legacy-source upsert, and ingestion orchestration.
- Create `backend/src/main/java/com/laborlaw/ragkbdemo/controller/LocalKnowledgeImportController.java`
  - property-gated administrator trigger with no path input.
- Create `backend/src/main/java/com/laborlaw/ragkbdemo/vo/LocalKnowledgeImportVO.java`
  - safe per-dataset result.

### Frontend real QA

- Create `frontend/src/api/qaAsk.js`
  - `POST /api/qa/ask` and safe response normalization.
- Create `frontend/src/qa/sessionStore.js`
  - scoped `sessionStorage` access.
- Create `frontend/src/qa/useQaConversation.js`
  - ask/poll/reset state machine.
- Create `frontend/src/views/QaConsultView.vue`
  - real consultation UI.
- Modify `frontend/src/App.vue`
  - removes the hard-coded consultation and mounts `QaConsultView`.

### Frontend current-session history

- Modify `frontend/src/api/qaHistory.js`
  - calls only the session-scoped public endpoint.
- Modify `frontend/src/views/QaHistoryView.vue`
  - current-session list and empty state; no administrator global enumeration.

### Local runtime and verification

- Create `config/dev.env.example.ps1`
  - non-secret local environment template.
- Create `scripts/local-stack-common.ps1`
  - resolved paths, guarded PID handling, readiness helpers, and environment loading.
- Create `scripts/setup-local-deps.ps1`
  - pinned official archive download, integrity verification, and extraction.
- Modify `scripts/start-local-mysql.ps1`
  - project-local config, initialization, and verified PID recording.
- Create `scripts/start-local-elasticsearch.ps1`
  - loopback single-node startup.
- Create `scripts/start-local-stack.ps1`
  - ordered full-stack startup.
- Create `scripts/import-local-knowledge.ps1`
  - calls the fixed local import endpoint.
- Create `scripts/verify-local-stack.ps1`
  - real dependency and QA assertions.
- Create `scripts/stop-local-stack.ps1`
  - provenance-checked process shutdown.
- Modify `.gitignore`, `README.md`, `docs/mysql-setup.md`, and
  `docs/qa-ask-api.md`
  - accurate local workflow and verification boundary.

---

### Task 1: Add Provider-Neutral Zhipu Structured Output

**Files:**
- Modify: `backend/src/main/java/com/laborlaw/ragkbdemo/config/RagAiProperties.java`
- Modify: `backend/src/main/resources/application.yml`
- Modify: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/generation/OpenAiCompatibleChatGenerationGateway.java`
- Modify: `backend/src/main/java/com/laborlaw/ragkbdemo/service/EsIndexService.java`
- Test: `backend/src/test/java/com/laborlaw/ragkbdemo/rag/generation/ChatGenerationGatewayTest.java`
- Test: `backend/src/test/java/com/laborlaw/ragkbdemo/service/EsIndexServiceTest.java`
- Test: `backend/src/test/java/com/laborlaw/ragkbdemo/config/SafeConfigurationDefaultsTest.java`

**Interfaces:**
- Consumes: existing `ChatGenerationRequest.responseSchema()` and
  `RagAiProperties.ModelEndpoint`.
- Produces:
  - `RagAiProperties.StructuredOutputMode { JSON_SCHEMA, JSON_OBJECT }`
  - `ModelEndpoint#getStructuredOutputMode()`
  - explicit embedding request field `dimensions`.

- [ ] **Step 1: Write failing Zhipu request-contract tests**

Add a test that configures `JSON_OBJECT`, captures the request body, and asserts:

```java
@Test
void sendsJsonObjectAndSchemaInstructionForZhipuCompatibleMode() throws Exception {
    properties.getChat().setStructuredOutputMode(
            RagAiProperties.StructuredOutputMode.JSON_OBJECT);

    gateway.generate(request());

    JsonNode body = objectMapper.readTree(capturedRequest.body());
    assertThat(body.at("/response_format/type").asText())
            .isEqualTo("json_object");
    assertThat(body.path("response_format").has("json_schema")).isFalse();
    assertThat(body.at("/messages/0/content").asText())
            .contains("\"conclusionSummary\"")
            .contains("只返回一个 JSON 对象");
}
```

Keep the existing `json_schema` test and make it explicitly configure
`JSON_SCHEMA`.

- [ ] **Step 2: Run the gateway tests and verify RED**

Run:

```powershell
cd backend
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' `
  -Dtest=ChatGenerationGatewayTest test
```

Expected: compilation fails because `StructuredOutputMode` and its accessors do
not exist.

- [ ] **Step 3: Implement the provider-neutral mode**

Add to `RagAiProperties`:

```java
public enum StructuredOutputMode {
    JSON_SCHEMA,
    JSON_OBJECT
}
```

Add to `ModelEndpoint`:

```java
private StructuredOutputMode structuredOutputMode =
        StructuredOutputMode.JSON_SCHEMA;

public StructuredOutputMode getStructuredOutputMode() {
    return structuredOutputMode;
}

public void setStructuredOutputMode(
        StructuredOutputMode structuredOutputMode) {
    this.structuredOutputMode = structuredOutputMode;
}
```

In the chat gateway, branch only on the enum:

```java
if (chat.getStructuredOutputMode()
        == RagAiProperties.StructuredOutputMode.JSON_OBJECT) {
    messages.get(0).put("content",
            request.systemPrompt()
                    + "\n\n只返回一个 JSON 对象，且必须符合以下 JSON Schema：\n"
                    + request.responseSchema());
    root.putObject("response_format").put("type", "json_object");
} else {
    ObjectNode responseFormat = root.putObject("response_format");
    responseFormat.put("type", "json_schema");
    ObjectNode jsonSchema = responseFormat.putObject("json_schema");
    jsonSchema.put("name", "legal_answer");
    jsonSchema.put("strict", true);
    jsonSchema.set("schema",
            objectMapper.readTree(request.responseSchema()));
}
```

Do not inspect the configured hostname.

- [ ] **Step 4: Write failing explicit-dimension tests**

Add:

```java
@Test
void sendsConfiguredEmbeddingDimension() throws Exception {
    properties.getEmbedding().setModel("embedding-3");
    properties.getEmbedding().setDimension(2048);

    service.embedText("劳动合同");

    JsonNode body = objectMapper.readTree(capturedRequest.body());
    assertThat(body.path("model").asText()).isEqualTo("embedding-3");
    assertThat(body.path("dimensions").asInt()).isEqualTo(2048);
}
```

- [ ] **Step 5: Implement dimension and environment binding**

Add `dimensions` only when the configured value is positive:

```java
Integer dimension = embedding.getDimension();
if (dimension != null && dimension > 0) {
    body.put("dimensions", contentVectorDimension());
}
```

Update `application.yml`:

```yaml
rag:
  ai:
    embedding:
      base-url: ${RAG_AI_EMBEDDING_BASE_URL:http://localhost:11434/v1}
      api-key: ${RAG_AI_EMBEDDING_API_KEY:}
      model: ${RAG_AI_EMBEDDING_MODEL:qwen3-embedding:4b}
      dimension: ${RAG_AI_EMBEDDING_DIMENSION:2560}
    chat:
      base-url: ${RAG_AI_CHAT_BASE_URL:http://localhost:11434/v1}
      api-key: ${RAG_AI_CHAT_API_KEY:}
      model: ${RAG_AI_CHAT_MODEL:qwen2.5:7b}
      structured-output-mode: ${RAG_AI_CHAT_STRUCTURED_OUTPUT_MODE:JSON_SCHEMA}
```

Defaults remain provider-neutral; the local environment selects Zhipu.

- [ ] **Step 6: Run focused and full backend tests**

Run:

```powershell
cd backend
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' `
  -Dtest=ChatGenerationGatewayTest,EsIndexServiceTest,SafeConfigurationDefaultsTest test
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' test
```

Expected: all selected tests and the full backend suite pass.

- [ ] **Step 7: Commit**

```powershell
git add -- `
  backend/src/main/java/com/laborlaw/ragkbdemo/config/RagAiProperties.java `
  backend/src/main/resources/application.yml `
  backend/src/main/java/com/laborlaw/ragkbdemo/rag/generation/OpenAiCompatibleChatGenerationGateway.java `
  backend/src/main/java/com/laborlaw/ragkbdemo/service/EsIndexService.java `
  backend/src/test/java/com/laborlaw/ragkbdemo/rag/generation/ChatGenerationGatewayTest.java `
  backend/src/test/java/com/laborlaw/ragkbdemo/service/EsIndexServiceTest.java `
  backend/src/test/java/com/laborlaw/ragkbdemo/config/SafeConfigurationDefaultsTest.java
git commit -m "feat: support Zhipu structured QA output"
```

---

### Task 2: Add Secure Current-Session History

**Files:**
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/security/QaSessionAccessVerifier.java`
- Modify: `backend/src/main/java/com/laborlaw/ragkbdemo/service/QaAskPreparationService.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/service/QaSessionHistoryService.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/controller/QaSessionHistoryController.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/vo/QaSessionHistoryItemVO.java`
- Test: `backend/src/test/java/com/laborlaw/ragkbdemo/security/QaSessionAccessVerifierTest.java`
- Test: `backend/src/test/java/com/laborlaw/ragkbdemo/service/QaAskPreparationServiceTest.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/service/QaSessionHistoryServiceTest.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/controller/QaSessionHistoryControllerTest.java`
- Modify: `backend/src/test/java/com/laborlaw/ragkbdemo/qa/QaAskSecurityRegressionTest.java`

**Interfaces:**
- Consumes: `QaSessionMapper`, `QaMessageMapper`, `QaAnswerMapper`,
  `QaAnswerClaimMapper`, `QaAnswerCitationMapper`, and `SessionTokenService`.
- Produces:
  - `void QaSessionAccessVerifier.verify(QaSession session, String rawToken, LocalDateTime now)`
  - `PageVO<QaSessionHistoryItemVO> QaSessionHistoryService.page(String publicSessionId, String token, long pageNo, long pageSize)`
  - `GET /api/qa/sessions/{sessionId}/answers`.

- [ ] **Step 1: Write verifier RED tests**

Cover valid, missing token, hash mismatch, null legacy hash, inactive session,
null expiry, and expired session:

```java
@Test
void rejectsExpiredSessionWithoutRevealingTokenDetails() {
    QaSession session = activeSession();
    session.setExpiresAt(NOW.minusSeconds(1));

    assertThatThrownBy(() -> verifier.verify(session, RAW_TOKEN, NOW))
            .isInstanceOf(ApiOperationException.class)
            .satisfies(ex -> assertThat(
                    ((ApiOperationException) ex).getStatusCode())
                    .isEqualTo(403))
            .hasMessage("Session is unavailable");
}
```

- [ ] **Step 2: Implement and reuse the verifier**

Implement:

```java
@Component
public class QaSessionAccessVerifier {
    private final SessionTokenService tokenService;

    public QaSessionAccessVerifier(SessionTokenService tokenService) {
        this.tokenService = tokenService;
    }

    public void verify(
            QaSession session, String rawToken, LocalDateTime now) {
        if (rawToken == null) {
            throw new ApiOperationException(
                    401, "Session token is required");
        }
        if (session == null || !tokenService.matches(
                rawToken, session.getAccessTokenHash())) {
            throw new ApiOperationException(
                    403, "Session access denied");
        }
        if (!"ACTIVE".equals(session.getStatus())
                || session.getExpiresAt() == null
                || !session.getExpiresAt().isAfter(now)) {
            throw new ApiOperationException(
                    403, "Session is unavailable");
        }
    }
}
```

Inject it into `QaAskPreparationService`, keep
`selectByPublicIdForUpdate`, and replace only the duplicated checks with
`sessionAccessVerifier.verify(session, command.sessionToken(), now)`.

- [ ] **Step 3: Write history service RED tests**

The test fixture must contain two sessions and prove isolation:

```java
@Test
void pagesOnlyAnswersWhoseQuestionBelongsToValidatedSession() {
    when(sessionMapper.selectOne(any())).thenReturn(session(10L, "SESSION_A"));
    when(messageMapper.selectPage(any(), any())).thenReturn(pageOf(
            question(201L, 10L, 3, "未签合同怎么办？")));
    when(answerMapper.selectList(any())).thenReturn(List.of(
            answer(101L, 201L, "COMPLETED")));

    PageVO<QaSessionHistoryItemVO> page =
            service.page("SESSION_A", RAW_TOKEN, 1, 10);

    assertThat(page.getRecords())
            .extracting(QaSessionHistoryItemVO::answerId)
            .containsExactly("ANSWER_PUBLIC_ID");
}
```

Also prove descending sequence, citation assembly, 100-row page cap, empty
pages, and that citations from another answer are never returned.

- [ ] **Step 4: Implement session-constrained assembly**

Load the session by public ID, verify it, then page USER messages for that
internal session ID ordered by `seq_no DESC`. Resolve answers by
`question_message_id`; batch claims by answer ID; batch citations by claim ID.
Return immutable lists and deserialize the four JSON text columns using the
existing `ObjectMapper`.

Define the item contract:

```java
public record QaSessionHistoryItemVO(
        String answerId,
        int sequenceNo,
        String question,
        String status,
        QaAskAnswerVO answer,
        List<QaAskCitationVO> citations,
        boolean degraded,
        String diagnosticCode,
        LocalDateTime createdAt,
        LocalDateTime completedAt
) { }
```

Populate `question` only from `QaMessage.contentRedacted`. Do not expose
internal database IDs, token hashes, raw provider output, or original
unredacted question text.

- [ ] **Step 5: Write controller RED tests**

```java
mockMvc.perform(get("/api/qa/sessions/{id}/answers", SESSION_ID)
        .header("X-QA-Session-Token", RAW_TOKEN)
        .param("page_no", "1")
        .param("page_size", "10"))
    .andExpect(status().isOk())
    .andExpect(jsonPath("$.code").value(0))
    .andExpect(jsonPath("$.data.records[0].answerId")
            .value("ANSWER_PUBLIC_ID"));
```

Add missing-token 401, mismatched-token 403, invalid page 400, and ensure old
`/api/qa/records` and `/api/qa/citations` remain 404.

- [ ] **Step 6: Implement the controller**

```java
@RestController
@RequestMapping("/api/qa/sessions")
public class QaSessionHistoryController {
    @GetMapping("/{sessionId}/answers")
    public ApiResponse<PageVO<QaSessionHistoryItemVO>> page(
            @PathVariable String sessionId,
            @RequestHeader(
                    value = "X-QA-Session-Token",
                    required = false) String token,
            @RequestParam(
                    value = "page_no",
                    defaultValue = "1") long pageNo,
            @RequestParam(
                    value = "page_size",
                    defaultValue = "10") long pageSize) {
        if (pageNo < 1 || pageSize < 1 || pageSize > 100) {
            throw new ApiOperationException(
                    400, "Page parameters are invalid");
        }
        return ApiResponse.success(
                service.page(sessionId, token, pageNo, pageSize));
    }
}
```

- [ ] **Step 7: Run focused and full backend tests**

Run:

```powershell
cd backend
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' `
  -Dtest=QaSessionAccessVerifierTest,QaAskPreparationServiceTest,QaSessionHistoryServiceTest,QaSessionHistoryControllerTest,QaAskSecurityRegressionTest test
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' test
```

Expected: focused and full suites pass with no external services.

- [ ] **Step 8: Commit**

```powershell
git add -- backend/src/main/java/com/laborlaw/ragkbdemo/security/QaSessionAccessVerifier.java `
  backend/src/main/java/com/laborlaw/ragkbdemo/service/QaAskPreparationService.java `
  backend/src/main/java/com/laborlaw/ragkbdemo/service/QaSessionHistoryService.java `
  backend/src/main/java/com/laborlaw/ragkbdemo/controller/QaSessionHistoryController.java `
  backend/src/main/java/com/laborlaw/ragkbdemo/vo/QaSessionHistoryItemVO.java `
  backend/src/test/java/com/laborlaw/ragkbdemo/security/QaSessionAccessVerifierTest.java `
  backend/src/test/java/com/laborlaw/ragkbdemo/service/QaAskPreparationServiceTest.java `
  backend/src/test/java/com/laborlaw/ragkbdemo/service/QaSessionHistoryServiceTest.java `
  backend/src/test/java/com/laborlaw/ragkbdemo/controller/QaSessionHistoryControllerTest.java `
  backend/src/test/java/com/laborlaw/ragkbdemo/qa/QaAskSecurityRegressionTest.java
git commit -m "feat: expose secure session QA history"
```

---

### Task 3: Import the Eight Fixed Local Datasets

**Files:**
- Create: `backend/src/main/resources/local-knowledge-manifest.json`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/local/LocalKnowledgeManifest.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/local/LocalKnowledgeDatasetService.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/controller/LocalKnowledgeImportController.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/vo/LocalKnowledgeImportVO.java`
- Modify: `backend/src/main/resources/application.yml`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/local/LocalKnowledgeManifestTest.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/local/LocalKnowledgeDatasetServiceTest.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/controller/LocalKnowledgeImportControllerTest.java`

**Interfaces:**
- Consumes: `LegalDocumentMapper`,
  `LegacyKnowledgeIngestionService#importLegacy(long)`, and the existing formal
  indexing transaction/compensation boundary.
- Produces:
  - `List<LocalKnowledgeImportVO> LocalKnowledgeDatasetService.importAll(Path dataRoot)`
  - property-gated `POST /api/admin/local/knowledge/import`.

- [ ] **Step 1: Add the fixed manifest**

Create a JSON array with exactly these entries:

```json
[
  {"key":"labor-contract-law","file":"LaborContractLaw.json","title":"中华人民共和国劳动合同法","docType":"LAW","topics":"劳动合同","effectiveStatus":"EFFECTIVE"},
  {"key":"labor-law","file":"LaborLaw.json","title":"中华人民共和国劳动法","docType":"LAW","topics":"劳动关系","effectiveStatus":"EFFECTIVE"},
  {"key":"labor-dispute-arbitration","file":"LawonMediationandArbitrationofLaborDisputes.json","title":"中华人民共和国劳动争议调解仲裁法","docType":"LAW","topics":"调解,仲裁","effectiveStatus":"EFFECTIVE"},
  {"key":"labor-contract-regulation","file":"Regulation.json","title":"中华人民共和国劳动合同法实施条例","docType":"REGULATION","topics":"劳动合同,实施条例","effectiveStatus":"EFFECTIVE"},
  {"key":"work-injury-insurance","file":"RegulationsonWorkInjuryInsurance.json","title":"工伤保险条例","docType":"REGULATION","topics":"工伤保险","effectiveStatus":"EFFECTIVE"},
  {"key":"social-insurance-law","file":"TheSocialInsuranceLaw.json","title":"中华人民共和国社会保险法","docType":"LAW","topics":"社会保险","effectiveStatus":"EFFECTIVE"},
  {"key":"labor-dispute-interpretation-1","file":"explanation1.json","title":"劳动争议司法解释资料一","docType":"JUDICIAL_INTERPRETATION","topics":"劳动争议,司法解释","effectiveStatus":"EFFECTIVE"},
  {"key":"labor-dispute-interpretation-2","file":"explanation2.json","title":"劳动争议司法解释资料二","docType":"JUDICIAL_INTERPRETATION","topics":"劳动争议,司法解释","effectiveStatus":"EFFECTIVE"}
]
```

No source URL is invented; absent URLs remain null.

- [ ] **Step 2: Write manifest and path-containment RED tests**

```java
@Test
void rejectsManifestPathEscape() {
    LocalKnowledgeManifest.Entry entry = new Entry(
            "escape", "../secret.json", "title",
            "LAW", "topic", "EFFECTIVE");

    assertThatThrownBy(() -> service.resolveDataset(DATA_ROOT, entry))
            .isInstanceOf(ApiOperationException.class)
            .hasMessage("Local dataset path is invalid");
}
```

Also assert exactly eight unique keys/files and reject missing `id`, `title`,
and both `content`/`full_text`.

- [ ] **Step 3: Implement parsing and stable source upsert**

Normalize each array item to:

```java
public record LocalArticle(
        String id, String title, String content, String fullText) {
    public String render() {
        String value = StringUtils.hasText(fullText)
                ? fullText.trim()
                : content.trim();
        return value;
    }
}
```

Join rendered articles with `"\n\n"`. Upsert `legal_document` using:

```java
String groupCode = "local-json:" + entry.key();
LegalDocument source = legalDocumentMapper.selectOne(
        new LambdaQueryWrapper<LegalDocument>()
                .eq(LegalDocument::getGroupCode, groupCode)
                .last("LIMIT 1"));
if (source == null) {
    source = new LegalDocument();
    source.setGroupCode(groupCode);
}
source.setSourceTitle(entry.title());
source.setSourceUrl(null);
source.setDocType(entry.docType());
source.setTopicTags(entry.topics());
source.setEffectiveStatus(entry.effectiveStatus());
source.setStatus("active");
source.setRawText(joinedText);
if (source.getId() == null) {
    legalDocumentMapper.insert(source);
} else {
    legalDocumentMapper.updateById(source);
}
```

Then call `legacyKnowledgeIngestionService.importLegacy(source.getId())`.
Same file content returns the existing successful ingestion job; changed content
creates a new formal version through the existing pipeline.

- [ ] **Step 4: Write orchestration and failure RED tests**

Prove:

- all eight entries are invoked in manifest order;
- unchanged content reuses the same legacy row;
- changed content updates the row but not its ID;
- parsing failure prevents ingestion for that file;
- an ingestion failure returns a safe failed result and does not continue
  silently;
- no arbitrary path appears in the controller request.

- [ ] **Step 5: Implement safe result and local-only controller**

Use:

```java
public record LocalKnowledgeImportVO(
        String key,
        String file,
        String status,
        String jobKey,
        long documentId,
        long documentVersionId,
        int chunksTotal,
        int chunksIndexed
) { }
```

Gate the controller:

```java
@RestController
@RequestMapping("/api/admin/local/knowledge")
@ConditionalOnProperty(
        name = "local.knowledge.import-enabled",
        havingValue = "true")
public class LocalKnowledgeImportController {
    @PostMapping("/import")
    public ApiResponse<List<LocalKnowledgeImportVO>> importAll() {
        return ApiResponse.success(service.importAll(
                Path.of(properties.getDataDir())));
    }
}
```

Bind only:

```yaml
local:
  knowledge:
    import-enabled: ${LOCAL_KNOWLEDGE_IMPORT_ENABLED:false}
    data-dir: ${LOCAL_KNOWLEDGE_DATA_DIR:../request/data}
```

- [ ] **Step 6: Run focused and full backend tests**

Run:

```powershell
cd backend
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' `
  -Dtest=LocalKnowledgeManifestTest,LocalKnowledgeDatasetServiceTest,LocalKnowledgeImportControllerTest,LegacyKnowledgeIngestionServiceTest test
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' test
```

Expected: all tests pass without a real database, Elasticsearch, or Zhipu.

- [ ] **Step 7: Commit**

```powershell
git add -- backend/src/main/resources/local-knowledge-manifest.json `
  backend/src/main/resources/application.yml `
  backend/src/main/java/com/laborlaw/ragkbdemo/local `
  backend/src/main/java/com/laborlaw/ragkbdemo/controller/LocalKnowledgeImportController.java `
  backend/src/main/java/com/laborlaw/ragkbdemo/vo/LocalKnowledgeImportVO.java `
  backend/src/test/java/com/laborlaw/ragkbdemo/local `
  backend/src/test/java/com/laborlaw/ragkbdemo/controller/LocalKnowledgeImportControllerTest.java
git commit -m "feat: import bundled legal datasets safely"
```

---

### Task 4: Add Frontend QA API and Session State Machine

**Files:**
- Create: `frontend/src/api/qaAsk.js`
- Create: `frontend/src/qa/sessionStore.js`
- Create: `frontend/src/qa/useQaConversation.js`
- Test: `frontend/src/api/qaAsk.test.js`
- Test: `frontend/src/qa/sessionStore.test.js`
- Test: `frontend/src/qa/useQaConversation.test.js`

**Interfaces:**
- Consumes: existing Axios instance from `frontend/src/api/http.js`.
- Produces:
  - `askQuestion({sessionId, clientRequestId, question, jurisdictionCode, asOfDate}, token)`
  - `loadQaSession()`, `saveQaSession(session)`, `clearQaSession()`
  - `useQaConversation()` with `state`, `submit`, `retry`, `newSession`.

- [ ] **Step 1: Write API header and response RED tests**

```javascript
it('sends the session token only when an existing session is used', async () => {
  mockedHttp.post.mockResolvedValue({ status: 'COMPLETED' })

  await askQuestion({
    sessionId: '01K00000000000000000000000',
    clientRequestId: 'request-1',
    question: '未签劳动合同怎么办？',
    jurisdictionCode: 'CN'
  }, 'secret-token')

  expect(mockedHttp.post).toHaveBeenCalledWith('/api/qa/ask',
    expect.objectContaining({ sessionId: '01K00000000000000000000000' }),
    { headers: { 'X-QA-Session-Token': 'secret-token' } })
})
```

First-session requests must omit both `sessionId` and the token header.

- [ ] **Step 2: Implement the QA API**

```javascript
export function askQuestion(payload, sessionToken) {
  const headers = payload.sessionId && sessionToken
    ? { 'X-QA-Session-Token': sessionToken }
    : undefined
  const body = {
    clientRequestId: payload.clientRequestId,
    question: payload.question,
    jurisdictionCode: payload.jurisdictionCode || 'CN',
    ...(payload.asOfDate ? { asOfDate: payload.asOfDate } : {}),
    ...(payload.sessionId ? { sessionId: payload.sessionId } : {})
  }
  return http.post('/api/qa/ask', body, headers ? { headers } : {})
}
```

- [ ] **Step 3: Write sessionStorage RED tests**

Test malformed JSON, missing fields, scoped clearing, and that unrelated
`sessionStorage` entries survive:

```javascript
it('clears only QA session keys', () => {
  sessionStorage.setItem('unrelated', 'keep')
  saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })

  clearQaSession()

  expect(loadQaSession()).toBeNull()
  expect(sessionStorage.getItem('unrelated')).toBe('keep')
})
```

- [ ] **Step 4: Implement the session store**

Use one namespaced key:

```javascript
const STORAGE_KEY = 'laborlaw.qa.session.v1'

export function saveQaSession(value) {
  if (!value?.sessionId || !value?.sessionToken) {
    throw new TypeError('invalid QA session')
  }
  sessionStorage.setItem(STORAGE_KEY, JSON.stringify({
    sessionId: value.sessionId,
    sessionToken: value.sessionToken
  }))
}
```

`loadQaSession` returns null and removes the key when JSON or fields are
invalid.

- [ ] **Step 5: Write state-machine RED tests**

Use fake timers and prove:

- first request saves issued credentials;
- follow-up reuses credentials;
- `GENERATING` repeats the exact same body and request ID;
- polling stops at the configured deadline;
- 401/403 clears the stored QA session;
- manual retry reuses the previous request ID;
- `newSession` clears only QA state.

```javascript
it('polls GENERATING with the same idempotency key', async () => {
  api.askQuestion
    .mockResolvedValueOnce({ status: 'GENERATING', sessionId: SESSION_ID,
      sessionToken: TOKEN, answerId: ANSWER_ID })
    .mockResolvedValueOnce({ status: 'COMPLETED', sessionId: SESSION_ID,
      answerId: ANSWER_ID, answer: completedAnswer(), citations: [] })

  const conversation = useQaConversation({ api, pollIntervalMs: 10 })
  const promise = conversation.submit('未签合同怎么办？')
  await vi.advanceTimersByTimeAsync(10)
  await promise

  expect(api.askQuestion.mock.calls[1][0].clientRequestId)
    .toBe(api.askQuestion.mock.calls[0][0].clientRequestId)
})
```

- [ ] **Step 6: Implement `useQaConversation`**

Keep the state shape explicit:

```javascript
const state = reactive({
  phase: 'idle',
  question: '',
  request: null,
  result: null,
  error: null
})
```

Valid phases are `idle`, `submitting`, `generating`, `completed`,
`insufficient`, `refused`, and `failed`. Do not use recursive unbounded
polling; use a loop bounded by elapsed time and abort when `newSession` changes
the generation counter.

- [ ] **Step 7: Run frontend tests and commit**

Run:

```powershell
cd frontend
npm.cmd test -- src/api/qaAsk.test.js src/qa/sessionStore.test.js src/qa/useQaConversation.test.js
npm.cmd test
```

Expected: focused and full frontend suites pass.

Commit:

```powershell
git add -- frontend/src/api/qaAsk.js frontend/src/api/qaAsk.test.js `
  frontend/src/qa/sessionStore.js frontend/src/qa/sessionStore.test.js `
  frontend/src/qa/useQaConversation.js frontend/src/qa/useQaConversation.test.js
git commit -m "feat: add browser QA session workflow"
```

---

### Task 5: Replace Demonstration Consultation and History UI

**Files:**
- Create: `frontend/src/views/QaConsultView.vue`
- Create: `frontend/src/views/QaConsultView.test.js`
- Modify: `frontend/src/App.vue`
- Modify: `frontend/src/App.test.js`
- Modify: `frontend/src/api/qaHistory.js`
- Modify: `frontend/src/views/QaHistoryView.vue`
- Modify: `frontend/src/views/QaHistoryView.test.js`
- Modify: `frontend/src/styles.css`

**Interfaces:**
- Consumes: `useQaConversation`, `loadQaSession`, and backend
  `QaSessionHistoryItemVO`.
- Produces:
  - real consultation rendering with `data-testid` state anchors;
  - `getQaSessionHistory(sessionId, token, params)`;
  - current-session history page.

- [ ] **Step 1: Write consultation component RED tests**

Test submit, disabled state, completed answer, citations, insufficient, refused,
failed, new session, and no hard-coded source cards:

```javascript
it('renders only citations returned by the backend', async () => {
  conversation.state.result = completedResult({
    citations: [{
      citationNo: 1,
      sourceTitle: '中华人民共和国劳动合同法',
      articleNo: '第八十二条',
      quote: '应当向劳动者每月支付二倍的工资。'
    }]
  })
  conversation.state.phase = 'completed'

  const wrapper = mountView()

  expect(wrapper.text()).toContain('中华人民共和国劳动合同法')
  expect(wrapper.text()).toContain('第八十二条')
  expect(wrapper.text()).not.toContain('人社部门劳动保障监察指引')
})
```

- [ ] **Step 2: Implement `QaConsultView.vue`**

Use the existing panel classes, but bind all answer content to
`conversation.state.result`. Provide these stable test IDs:

```html
<section data-testid="qa-consult">
  <el-input data-testid="qa-question" />
  <el-button data-testid="qa-submit">生成答复</el-button>
  <div v-if="state.phase === 'generating'"
       data-testid="qa-generating">正在生成</div>
  <section v-if="state.result?.answer"
           data-testid="qa-answer"></section>
  <article v-for="citation in state.result?.citations || []"
           :key="citation.citationNo"
           data-testid="qa-citation"></article>
</section>
```

Disable submit for trimmed questions shorter than 2 or longer than 2000
characters. Render backend disclaimer verbatim.

- [ ] **Step 3: Replace the inline App consultation**

Remove `sourceCards`, hard-coded answer text, process steps, and evidence list
from `App.vue`. Import and render:

```vue
<QaConsultView
  v-if="activeView === 'consult'"
  @open-history="activeView = 'history'"
/>
```

Keep health checking and unrelated navigation behavior.

- [ ] **Step 4: Write current-session history API RED tests**

```javascript
it('uses the session endpoint and token header', async () => {
  await getQaSessionHistory(SESSION_ID, TOKEN, {
    pageNo: 1, pageSize: 10
  })

  expect(http.get).toHaveBeenCalledWith(
    `/api/qa/sessions/${encodeURIComponent(SESSION_ID)}/answers`,
    {
      params: { pageNo: 1, pageSize: 10 },
      headers: { 'X-QA-Session-Token': TOKEN }
    })
})
```

Assert the module no longer contains `/api/qa/records` or
`/api/qa/citations`.

- [ ] **Step 5: Implement the session history page**

With no stored session:

```vue
<el-empty
  description="当前标签页还没有问答会话"
  data-testid="qa-history-empty"
/>
```

With a session, call the new endpoint and render question, status, structured
answer, citations, creation time, and completion time. On HTTP 401/403, call
`clearQaSession`, clear the table, and show
`当前会话已失效，请重新发起咨询`.

Remove global administrator filters (`topic_id`, `claim_id`,
`document_version_id`, and `chunk_ref_id`) from the ordinary page.

- [ ] **Step 6: Run frontend tests and build**

Run:

```powershell
cd frontend
npm.cmd test -- src/views/QaConsultView.test.js src/views/QaHistoryView.test.js src/App.test.js
npm.cmd test
npm.cmd run build
```

Expected: tests pass and Vite creates `frontend/dist`.

- [ ] **Step 7: Commit**

```powershell
git add -- frontend/src/views/QaConsultView.vue `
  frontend/src/views/QaConsultView.test.js frontend/src/App.vue `
  frontend/src/App.test.js frontend/src/api/qaHistory.js `
  frontend/src/views/QaHistoryView.vue `
  frontend/src/views/QaHistoryView.test.js frontend/src/styles.css
git commit -m "feat: connect QA frontend to real sessions"
```

---

### Task 6: Add the Portable Local Runtime

**Files:**
- Modify: `.gitignore`
- Create: `config/dev.env.example.ps1`
- Create: `scripts/local-stack-common.ps1`
- Create: `scripts/setup-local-deps.ps1`
- Modify: `scripts/start-local-mysql.ps1`
- Create: `scripts/start-local-elasticsearch.ps1`
- Create: `scripts/start-local-stack.ps1`
- Create: `scripts/import-local-knowledge.ps1`
- Create: `scripts/stop-local-stack.ps1`
- Test: `scripts/tests/local-stack-contract.Tests.ps1`

**Interfaces:**
- Consumes: official MySQL/Elasticsearch archives, `.local/dev.env.ps1`,
  backend JAR, and frontend npm scripts.
- Produces: idempotent setup/start/import/stop commands and verified PID files.

- [ ] **Step 1: Write script contract RED tests**

Pester is optional on the machine, so the committed contract test is also
callable as a plain PowerShell script. It must assert:

```powershell
$required = @(
  'config/dev.env.example.ps1',
  'scripts/local-stack-common.ps1',
  'scripts/setup-local-deps.ps1',
  'scripts/start-local-mysql.ps1',
  'scripts/start-local-elasticsearch.ps1',
  'scripts/start-local-stack.ps1',
  'scripts/import-local-knowledge.ps1',
  'scripts/stop-local-stack.ps1'
)
foreach ($path in $required) {
  if (-not (Test-Path -LiteralPath (Join-Path $projectRoot $path))) {
    throw "Missing local-stack file: $path"
  }
}
```

Also scan for:

- no literal `ZAI_API_KEY` value;
- no `Remove-Item -Recurse` without a resolved `.local` containment guard;
- Elasticsearch config contains `network.host: 127.0.0.1`,
  `discovery.type: single-node`, and `xpack.security.enabled: false`;
- PID shutdown verifies executable path and command line belong to this project.

- [ ] **Step 2: Add the environment template**

Create `config/dev.env.example.ps1`:

```powershell
$env:DB_URL='jdbc:mysql://127.0.0.1:3306/legal_contract_assistant?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true'
$env:DB_USERNAME='laborlaw_app'
$env:DB_PASSWORD='replace-with-a-local-non-empty-password'
$env:ADMIN_API_TOKEN='replace-with-a-local-admin-token'
$env:ZAI_API_KEY='replace-with-your-zhipu-api-key'
$env:RAG_AI_ELASTICSEARCH_URL='http://127.0.0.1:9200'
$env:RAG_AI_KNOWLEDGE_INDEX='legal_knowledge_index_v1'
$env:RAG_AI_EMBEDDING_BASE_URL='https://open.bigmodel.cn/api/paas/v4'
$env:RAG_AI_EMBEDDING_API_KEY=$env:ZAI_API_KEY
$env:RAG_AI_EMBEDDING_MODEL='embedding-3'
$env:RAG_AI_EMBEDDING_DIMENSION='2048'
$env:RAG_AI_CHAT_BASE_URL='https://open.bigmodel.cn/api/paas/v4'
$env:RAG_AI_CHAT_API_KEY=$env:ZAI_API_KEY
$env:RAG_AI_CHAT_MODEL='glm-4.7'
$env:RAG_AI_CHAT_STRUCTURED_OUTPUT_MODE='JSON_OBJECT'
$env:LOCAL_KNOWLEDGE_IMPORT_ENABLED='true'
$env:LOCAL_KNOWLEDGE_DATA_DIR='../request/data'
$env:VITE_API_BASE_URL='http://127.0.0.1:8080'
$env:VITE_ADMIN_API_TOKEN=$env:ADMIN_API_TOKEN
```

The setup script copies this file to `.local/dev.env.ps1` only when the target
does not exist.

- [ ] **Step 3: Implement common safety helpers**

Provide exact helpers:

```powershell
function Assert-UnderLocalRoot([string]$Path) {
  $resolvedLocal = [IO.Path]::GetFullPath($script:LocalRoot)
  $resolvedTarget = [IO.Path]::GetFullPath($Path)
  if (-not $resolvedTarget.StartsWith(
      $resolvedLocal + [IO.Path]::DirectorySeparatorChar,
      [StringComparison]::OrdinalIgnoreCase)) {
    throw "Path is outside project .local: $resolvedTarget"
  }
  return $resolvedTarget
}

function Wait-TcpPort(
    [string]$HostName, [int]$Port, [int]$TimeoutSeconds) {
  $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
  do {
    $client = [Net.Sockets.TcpClient]::new()
    try {
      $client.Connect($HostName, $Port)
      return
    } catch {
      Start-Sleep -Milliseconds 500
    } finally {
      $client.Dispose()
    }
  } while ((Get-Date) -lt $deadline)
  throw "Timed out waiting for ${HostName}:$Port"
}
```

PID records contain PID, executable absolute path, project root, and start
time. Stop refuses a mismatch.

- [ ] **Step 4: Implement pinned dependency setup**

Use:

```powershell
$mysqlVersion = '8.4.10'
$mysqlArchive = "mysql-$mysqlVersion-winx64.zip"
$mysqlUrl = "https://cdn.mysql.com/Downloads/MySQL-8.4/$mysqlArchive"
$esVersion = '8.19.0'
$esArchive = "elasticsearch-$esVersion-windows-x86_64.zip"
$esUrl = "https://artifacts.elastic.co/downloads/elasticsearch/$esArchive"
$esChecksumUrl = "$esUrl.sha512"
```

Download to `.local/downloads`, verify the Elasticsearch SHA-512 file, verify
both ZIPs with `System.IO.Compression.ZipFile.OpenRead`, extract to a temporary
directory beneath `.local`, verify `mysqld.exe` and `elasticsearch.bat`, then
move the verified directory into its final `.local` location. Never overwrite a
working install.

For MySQL, record and display the archive SHA-256 after download and verify ZIP
integrity and executable presence; do not claim an upstream checksum when the
vendor endpoint does not provide one.

- [ ] **Step 5: Implement MySQL and Elasticsearch startup**

MySQL startup:

- generate `.local/mysql/my.ini` with absolute project-local `basedir`,
  `datadir`, log, PID, `bind-address=127.0.0.1`, `port=3306`,
  `character-set-server=utf8mb4`, and
  `collation-server=utf8mb4_unicode_ci`;
- initialize only when the data directory has no MySQL system tables;
- create `legal_contract_assistant` and `laborlaw_app@localhost` using the
  non-empty password loaded from `.local/dev.env.ps1`;
- grant only that database.

Elasticsearch startup writes:

```yaml
cluster.name: laborlaw-local
node.name: laborlaw-local-1
network.host: 127.0.0.1
http.port: 9200
discovery.type: single-node
xpack.security.enabled: false
path.data: D:/AI_project/LaborLaw-import-wy-core/.local/elasticsearch-data
path.logs: D:/AI_project/LaborLaw-import-wy-core/.local/logs/elasticsearch
```

Generate the absolute paths at runtime; do not hard-code the checkout path in
the committed script.

- [ ] **Step 6: Implement ordered full-stack start/import/stop**

`start-local-stack.ps1`:

1. validates `.local/dev.env.ps1` and rejects placeholder values;
2. starts MySQL and waits for SQL readiness;
3. starts Elasticsearch and waits for
   `GET /_cluster/health?wait_for_status=yellow`;
4. starts the backend with Flyway enabled and waits for `/api/health`;
5. starts Vite and waits for HTTP 200;
6. writes verified PID metadata under `.local/run`.

`import-local-knowledge.ps1` sends:

```powershell
Invoke-RestMethod `
  -Method Post `
  -Uri 'http://127.0.0.1:8080/api/admin/local/knowledge/import' `
  -Headers @{ 'X-Admin-Token' = $env:ADMIN_API_TOKEN }
```

`stop-local-stack.ps1` stops frontend, backend, Elasticsearch, and MySQL in
that order only after verifying each PID record.

- [ ] **Step 7: Run script contracts and a no-secret scan**

Run:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass `
  -File scripts/tests/local-stack-contract.Tests.ps1
rg -n "replace-with-your-zhipu-api-key|gho_|sk-[A-Za-z0-9]" `
  --glob '!config/dev.env.example.ps1' .
```

Expected: contract script exits 0 and the secret scan finds no credential.

- [ ] **Step 8: Commit**

```powershell
git add -- .gitignore config/dev.env.example.ps1 `
  scripts/local-stack-common.ps1 scripts/setup-local-deps.ps1 `
  scripts/start-local-mysql.ps1 scripts/start-local-elasticsearch.ps1 `
  scripts/start-local-stack.ps1 scripts/import-local-knowledge.ps1 `
  scripts/stop-local-stack.ps1 scripts/tests/local-stack-contract.Tests.ps1
git commit -m "feat: automate the portable local stack"
```

---

### Task 7: Run Real E2E and Complete Documentation

**Files:**
- Create: `scripts/verify-local-stack.ps1`
- Modify: `README.md`
- Modify: `docs/mysql-setup.md`
- Modify: `docs/qa-ask-api.md`
- Modify: `frontend/.env.example`
- Test: `scripts/tests/local-stack-contract.Tests.ps1`

**Interfaces:**
- Consumes: all prior tasks and the user-filled `.local/dev.env.ps1`.
- Produces: a reproducible verification command and accurate operational
  documentation.

- [ ] **Step 1: Add verification assertions**

`verify-local-stack.ps1` must fail unless all conditions hold:

```powershell
$health = Invoke-RestMethod 'http://127.0.0.1:8080/api/health'
if ($health.code -ne 0 -or $health.data.status -ne 'ok') {
  throw 'Backend health failed'
}

$ai = Invoke-RestMethod 'http://127.0.0.1:8080/api/ai/ping'
foreach ($name in 'elasticsearch','embedding','chat') {
  if (-not $ai.data.$name.success) {
    throw "AI dependency failed: $name"
  }
}
```

Also assert:

- Flyway history contains successful versions 1 through 6;
- the formal index mapping reports `content_vector.dims == 2048`;
- all eight stable `local-json:*` sources exist;
- rerunning import does not increase the successful version count;
- public knowledge document count is non-zero.

- [ ] **Step 2: Add a real QA and history verification**

Generate one request ID and preserve the issued session token only in memory:

```powershell
$askBody = @{
  clientRequestId = [guid]::NewGuid().ToString()
  question = '入职两个月仍未签订书面劳动合同，可以主张什么权利？'
  jurisdictionCode = 'CN'
} | ConvertTo-Json

$ask = Invoke-RestMethod -Method Post `
  -Uri 'http://127.0.0.1:8080/api/qa/ask' `
  -ContentType 'application/json; charset=utf-8' `
  -Body $askBody
```

If the response is `GENERATING`, repeat the same payload with the returned
session ID and token until terminal or the bounded deadline. Require:

- terminal status is `COMPLETED` or `INSUFFICIENT`;
- a `COMPLETED` answer has at least one citation;
- history queried with the issued token contains the same `answerId`;
- the same session ID with a different valid-shaped token returns 403.

Never write the session token to disk or output it.

- [ ] **Step 3: Update documentation accurately**

Document exact commands:

```powershell
Copy-Item config/dev.env.example.ps1 .local/dev.env.ps1
notepad .local/dev.env.ps1
.\scripts\setup-local-deps.ps1
.\scripts\start-local-stack.ps1
.\scripts\import-local-knowledge.ps1
.\scripts\verify-local-stack.ps1
.\scripts\stop-local-stack.ps1
```

Update MySQL references from V1-V3 to V1-V6. Document Zhipu model codes,
`JSON_OBJECT`, the 2048-dimension invariant, current-session history, local-only
import gating, and that local E2E is not production validation.

- [ ] **Step 4: Run every automated verification**

Run:

```powershell
cd backend
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' test
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' package -DskipTests

cd ..\frontend
npm.cmd test
npm.cmd run build

cd ..
powershell.exe -NoProfile -ExecutionPolicy Bypass `
  -File scripts/tests/local-stack-contract.Tests.ps1
git diff --check
git status --short
```

Expected: backend tests and package pass; frontend tests and build pass; script
contracts and whitespace check pass; only the two protected user documents are
uncommitted outside this task's intended files.

- [ ] **Step 5: Run the real local stack**

After the user has filled `ZAI_API_KEY`:

```powershell
.\scripts\setup-local-deps.ps1
.\scripts\start-local-stack.ps1
.\scripts\import-local-knowledge.ps1
.\scripts\verify-local-stack.ps1
```

Expected: all real assertions in Steps 1 and 2 pass. If any external dependency
fails, use `systematic-debugging`; report the exact failing boundary and do not
claim the real E2E passed.

- [ ] **Step 6: Commit**

```powershell
git add -- scripts/verify-local-stack.ps1 `
  scripts/tests/local-stack-contract.Tests.ps1 README.md `
  docs/mysql-setup.md docs/qa-ask-api.md frontend/.env.example
git commit -m "docs: verify the local real-service workflow"
```

- [ ] **Step 7: Request independent whole-branch review**

Review the base-to-head diff for:

- secrets and machine-local artifacts;
- session isolation and token handling;
- Zhipu protocol compatibility;
- importer idempotency and activation ordering;
- path/process safety in PowerShell;
- frontend state and retry semantics;
- real E2E evidence versus documented limitations.

Fix every Critical or Important finding, rerun the affected tests, and request
re-review until no Critical or Important issue remains.

---

## Final Completion Gate

Before claiming completion:

- use `superpowers:verification-before-completion`;
- run fresh backend tests, backend package, frontend tests, frontend build,
  script contract checks, `git diff --check`, and `git status --short`;
- confirm `.local/` and all credentials are ignored and absent from commits;
- confirm the two protected user documents remain unstaged;
- state separately whether the real Zhipu/MySQL/Elasticsearch E2E passed;
- use `superpowers:finishing-a-development-branch` to offer merge, PR, keep, or
  discard choices.
