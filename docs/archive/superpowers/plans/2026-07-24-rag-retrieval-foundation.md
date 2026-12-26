# RAG Retrieval Foundation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Complete the internal persistence mappings, retrieval domain, legal retrieval service, and provider-neutral chat generation gateway required by the future `/api/qa/ask` workflow.

**Architecture:** Keep MyBatis persistence, retrieval policy, Elasticsearch protocol, and chat protocol in separate units. `LegalRetrievalService` depends only on `EmbeddingGateway` and `RetrievalCandidateGateway`; the future QA orchestrator depends only on `LegalRetrievalService` and `ChatGenerationGateway`. Runtime dependency outages return explicit degraded retrieval results, while schema/protocol mismatches throw safe domain exceptions.

**Tech Stack:** Java 17, Spring Boot 3.5.3, MyBatis-Plus 3.5.17, Jackson, JDK `HttpClient`, JUnit 5, AssertJ, Mockito, Maven

## Global Constraints

- Work only in `D:\AI_project\LaborLaw-import-wy-core` on branch `codex/import-wy-core`.
- Preserve and do not stage the pre-existing modification to `docs/superpowers/specs/2026-07-18-labor-law-database-design.md`.
- Do not add `POST /api/qa/ask` and do not modify `frontend/**`.
- Do not change the public behavior of `/api/ai/ping`, knowledge management, or indexing endpoints.
- Do not log full questions, vectors, credentials, authorization headers, prompts, long quotes, or raw provider responses.
- Do not commit real passwords, tokens, API keys, local configuration, dependency directories, logs, or build output.
- Mock and local HTTP-server tests prove internal boundaries only; they do not prove real MySQL, Elasticsearch, Embedding, or Chat connectivity.
- Do not treat legacy `legal_chunk.id` or `legal_chunk.document_id` as `kb_chunk_ref.id` or `kb_document_version.id`.
- Follow TDD for each task: observe the intended failure, add the minimum implementation, then run focused and regression tests.

## File Map

### Persistence

- `entity/QaSession.java`: maps `qa_session`.
- `entity/QaAnswerClaim.java`: maps `qa_answer_claim`.
- `entity/AiGenerationRun.java`: maps `ai_generation_run`.
- `mapper/QaSessionMapper.java`, `QaAnswerClaimMapper.java`, `AiGenerationRunMapper.java`: MyBatis-Plus access only.
- `domain/qa/QaSessionStatus.java`, `QaAnswerStatus.java`, `AiGenerationRunStatus.java`: centralized persisted status names.
- `db/QaPersistenceMappingContractTest.java`: reflects on all six main QA mappings and their status sets.

### Retrieval

- `rag/retrieval/RagRetrievalRequest.java`: validated immutable request.
- `rag/retrieval/RagRetrievalHit.java`: citation-ready post-filter hit.
- `rag/retrieval/RagRetrievalResult.java`: immutable hits plus degraded diagnostic.
- `rag/retrieval/RetrievalCandidate.java`: adapter-to-service candidate including filtering metadata.
- `rag/retrieval/EmbeddingGateway.java`: query embedding boundary.
- `rag/retrieval/RetrievalCandidateGateway.java`: candidate search boundary.
- `rag/retrieval/RagRetrievalException.java`: safe contract/config failure.
- `rag/retrieval/LegalRetrievalService.java`: filter, deduplicate, sort, and truncate policy.
- `rag/retrieval/ExistingEmbeddingGateway.java`: reuses `EsIndexService.embedText`.
- `rag/retrieval/ElasticsearchRetrievalCandidateGateway.java`: OpenAI-independent Elasticsearch `_search` adapter.

### Generation

- `rag/generation/ChatGenerationRequest.java`: validated provider-neutral request.
- `rag/generation/ChatGenerationResponse.java`: provider-neutral response.
- `rag/generation/ChatGenerationGateway.java`: generation boundary.
- `rag/generation/ChatGenerationException.java`: safe error-code exception.
- `rag/generation/OpenAiCompatibleChatGenerationGateway.java`: JDK HTTP/Jackson adapter.

---

### Task 1: Complete QA Persistence Mappings

**Files:**
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/entity/QaSession.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/entity/QaAnswerClaim.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/entity/AiGenerationRun.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/mapper/QaSessionMapper.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/mapper/QaAnswerClaimMapper.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/mapper/AiGenerationRunMapper.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/domain/qa/QaSessionStatus.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/domain/qa/QaAnswerStatus.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/domain/qa/AiGenerationRunStatus.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/db/QaPersistenceMappingContractTest.java`
- Audit without unnecessary edits: `backend/src/main/java/com/laborlaw/ragkbdemo/entity/QaMessage.java`
- Audit without unnecessary edits: `backend/src/main/java/com/laborlaw/ragkbdemo/entity/QaAnswer.java`
- Audit without unnecessary edits: `backend/src/main/java/com/laborlaw/ragkbdemo/entity/QaAnswerCitation.java`

**Interfaces:**
- Consumes: Flyway V2 table definitions for `qa_session`, `qa_message`, `qa_answer`, `qa_answer_claim`, `qa_answer_citation`, and `ai_generation_run`.
- Produces: `BaseMapper<QaSession>`, `BaseMapper<QaAnswerClaim>`, `BaseMapper<AiGenerationRun>` and the three status enums used by the future QA state machine.

- [ ] **Step 1: Write the failing mapping contract test**

Create `QaPersistenceMappingContractTest.java`:

```java
package com.laborlaw.ragkbdemo.db;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.laborlaw.ragkbdemo.domain.qa.AiGenerationRunStatus;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import com.laborlaw.ragkbdemo.domain.qa.QaSessionStatus;
import com.laborlaw.ragkbdemo.entity.AiGenerationRun;
import com.laborlaw.ragkbdemo.entity.QaAnswer;
import com.laborlaw.ragkbdemo.entity.QaAnswerCitation;
import com.laborlaw.ragkbdemo.entity.QaAnswerClaim;
import com.laborlaw.ragkbdemo.entity.QaMessage;
import com.laborlaw.ragkbdemo.entity.QaSession;
import com.laborlaw.ragkbdemo.mapper.AiGenerationRunMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerClaimMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerCitationMapper;
import com.laborlaw.ragkbdemo.mapper.QaMessageMapper;
import com.laborlaw.ragkbdemo.mapper.QaSessionMapper;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class QaPersistenceMappingContractTest {

    @Test
    void mapsAllMainQaTablesAndMappers() {
        assertMapping(QaSession.class, "qa_session", QaSessionMapper.class);
        assertMapping(QaMessage.class, "qa_message", QaMessageMapper.class);
        assertMapping(QaAnswer.class, "qa_answer", QaAnswerMapper.class);
        assertMapping(QaAnswerClaim.class, "qa_answer_claim", QaAnswerClaimMapper.class);
        assertMapping(QaAnswerCitation.class, "qa_answer_citation", QaAnswerCitationMapper.class);
        assertMapping(AiGenerationRun.class, "ai_generation_run", AiGenerationRunMapper.class);
    }

    @Test
    void mapsRequiredFieldsToExpectedJavaTypes() {
        assertFields(QaSession.class, Map.ofEntries(
                Map.entry("id", Long.class),
                Map.entry("publicId", String.class),
                Map.entry("accountId", Long.class),
                Map.entry("title", String.class),
                Map.entry("sourceChannel", String.class),
                Map.entry("status", String.class),
                Map.entry("lastActiveAt", LocalDateTime.class),
                Map.entry("expiresAt", LocalDateTime.class),
                Map.entry("closedAt", LocalDateTime.class),
                Map.entry("createdAt", LocalDateTime.class),
                Map.entry("updatedAt", LocalDateTime.class)
        ));
        assertFields(QaAnswerClaim.class, Map.ofEntries(
                Map.entry("id", Long.class),
                Map.entry("answerId", Long.class),
                Map.entry("claimNo", Integer.class),
                Map.entry("claimType", String.class),
                Map.entry("claimText", String.class),
                Map.entry("supportStatus", String.class),
                Map.entry("sortOrder", Integer.class),
                Map.entry("createdAt", LocalDateTime.class)
        ));
        assertFields(AiGenerationRun.class, Map.ofEntries(
                Map.entry("id", Long.class),
                Map.entry("runKey", String.class),
                Map.entry("sessionId", Long.class),
                Map.entry("questionMessageId", Long.class),
                Map.entry("answerId", Long.class),
                Map.entry("promptVersionId", Long.class),
                Map.entry("modelProvider", String.class),
                Map.entry("modelName", String.class),
                Map.entry("status", String.class),
                Map.entry("retrievalTrace", String.class),
                Map.entry("retrievedChunkCount", Integer.class),
                Map.entry("inputTokens", Integer.class),
                Map.entry("outputTokens", Integer.class),
                Map.entry("latencyMs", Integer.class),
                Map.entry("startedAt", LocalDateTime.class),
                Map.entry("finishedAt", LocalDateTime.class),
                Map.entry("errorCode", String.class),
                Map.entry("errorMessage", String.class)
        ));
        assertThat(fieldType(QaAnswer.class, "citationCoverage")).isEqualTo(BigDecimal.class);
    }

    @Test
    void exposesCompletePersistedStatusSets() {
        assertThat(Set.of(QaSessionStatus.values()))
                .extracting(Enum::name)
                .containsExactlyInAnyOrder("ACTIVE", "CLOSED", "EXPIRED");
        assertThat(Set.of(QaAnswerStatus.values()))
                .extracting(Enum::name)
                .containsExactlyInAnyOrder(
                        "GENERATING", "COMPLETED", "REFUSED", "INSUFFICIENT", "FAILED");
        assertThat(Set.of(AiGenerationRunStatus.values()))
                .extracting(Enum::name)
                .containsExactlyInAnyOrder("RUNNING", "SUCCEEDED", "FAILED", "CANCELED");
    }

    private static void assertMapping(
            Class<?> entityType,
            String tableName,
            Class<?> mapperType
    ) {
        assertThat(entityType.getAnnotation(TableName.class).value()).isEqualTo(tableName);
        assertThat(BaseMapper.class).isAssignableFrom(mapperType);
    }

    private static void assertFields(Class<?> type, Map<String, Class<?>> expected) {
        expected.forEach((name, fieldType) ->
                assertThat(fieldType(type, name))
                        .as("%s.%s", type.getSimpleName(), name)
                        .isEqualTo(fieldType));
    }

    private static Class<?> fieldType(Class<?> type, String name) {
        try {
            Field field = type.getDeclaredField(name);
            return field.getType();
        } catch (NoSuchFieldException ex) {
            throw new AssertionError(type.getSimpleName() + "." + name + " is missing", ex);
        }
    }
}
```

- [ ] **Step 2: Run the test and confirm the intended RED state**

Run from `backend`:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' -Dtest=QaPersistenceMappingContractTest test
```

Expected: test compilation fails because `QaSession`, `QaAnswerClaim`,
`AiGenerationRun`, their mappers, and status enums do not exist. A dependency
download or unrelated compiler failure is not the intended RED state and must
be resolved before continuing.

- [ ] **Step 3: Add the three entities**

Create `QaSession.java`:

```java
package com.laborlaw.ragkbdemo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("qa_session")
public class QaSession {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private String publicId;
    private Long accountId;
    private String title;
    private String sourceChannel;
    private String status;
    private LocalDateTime lastActiveAt;
    private LocalDateTime expiresAt;
    private LocalDateTime closedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
```

Create `QaAnswerClaim.java`:

```java
package com.laborlaw.ragkbdemo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("qa_answer_claim")
public class QaAnswerClaim {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long answerId;
    private Integer claimNo;
    private String claimType;
    private String claimText;
    private String supportStatus;
    private Integer sortOrder;
    private LocalDateTime createdAt;
}
```

Create `AiGenerationRun.java`:

```java
package com.laborlaw.ragkbdemo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("ai_generation_run")
public class AiGenerationRun {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private String runKey;
    private Long sessionId;
    private Long questionMessageId;
    private Long answerId;
    private Long promptVersionId;
    private String modelProvider;
    private String modelName;
    private String status;
    private String retrievalTrace;
    private Integer retrievedChunkCount;
    private Integer inputTokens;
    private Integer outputTokens;
    private Integer latencyMs;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private String errorCode;
    private String errorMessage;
}
```

- [ ] **Step 4: Add mappers and status enums**

Create the three mapper interfaces:

```java
package com.laborlaw.ragkbdemo.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.laborlaw.ragkbdemo.entity.QaSession;

public interface QaSessionMapper extends BaseMapper<QaSession> {
}
```

```java
package com.laborlaw.ragkbdemo.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.laborlaw.ragkbdemo.entity.QaAnswerClaim;

public interface QaAnswerClaimMapper extends BaseMapper<QaAnswerClaim> {
}
```

```java
package com.laborlaw.ragkbdemo.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.laborlaw.ragkbdemo.entity.AiGenerationRun;

public interface AiGenerationRunMapper extends BaseMapper<AiGenerationRun> {
}
```

Create the three enums under `domain/qa`:

```java
package com.laborlaw.ragkbdemo.domain.qa;

public enum QaSessionStatus {
    ACTIVE, CLOSED, EXPIRED
}
```

```java
package com.laborlaw.ragkbdemo.domain.qa;

public enum QaAnswerStatus {
    GENERATING, COMPLETED, REFUSED, INSUFFICIENT, FAILED
}
```

```java
package com.laborlaw.ragkbdemo.domain.qa;

public enum AiGenerationRunStatus {
    RUNNING, SUCCEEDED, FAILED, CANCELED
}
```

- [ ] **Step 5: Run focused and existing read-only QA tests**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' '-Dtest=QaPersistenceMappingContractTest,ReadOnlyQueryControllerTest' test
```

Expected: both test classes pass with zero failures. If the existing three
entities require corrections, update only fields that differ from Flyway V2
and rerun this command.

- [ ] **Step 6: Commit the persistence unit**

```powershell
git add -- backend/src/main/java/com/laborlaw/ragkbdemo/entity backend/src/main/java/com/laborlaw/ragkbdemo/mapper backend/src/main/java/com/laborlaw/ragkbdemo/domain/qa backend/src/test/java/com/laborlaw/ragkbdemo/db/QaPersistenceMappingContractTest.java
git commit -m "feat: complete QA persistence mappings"
```

Before committing, use `git diff --cached --name-only` and ensure the pre-existing
database design document is not staged.

---

### Task 2: Define the Retrieval Domain and Dependency Boundaries

**Files:**
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/retrieval/RagRetrievalRequest.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/retrieval/RagRetrievalHit.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/retrieval/RagRetrievalResult.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/retrieval/RetrievalCandidate.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/retrieval/EmbeddingGateway.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/retrieval/RetrievalCandidateGateway.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/retrieval/RagRetrievalException.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/rag/retrieval/RagRetrievalDomainTest.java`

**Interfaces:**
- Consumes: Java 17 records and `LocalDate`.
- Produces:
  - `RagRetrievalRequest(String question, int topK, double minScore, String jurisdictionCode, LocalDate asOfDate)`
  - `List<Double> EmbeddingGateway.embed(String question)`
  - `int EmbeddingGateway.expectedDimension()`
  - `List<RetrievalCandidate> RetrievalCandidateGateway.search(List<Double> vector, int candidateLimit)`

- [ ] **Step 1: Write the failing domain test**

Create `RagRetrievalDomainTest.java`:

```java
package com.laborlaw.ragkbdemo.rag.retrieval;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RagRetrievalDomainTest {

    @Test
    void normalizesAndAcceptsValidRequest() {
        RagRetrievalRequest request = new RagRetrievalRequest(
                "  公司拖欠工资怎么办？  ", 5, 0.65, " CN ", LocalDate.of(2026, 7, 24));

        assertThat(request.question()).isEqualTo("公司拖欠工资怎么办？");
        assertThat(request.jurisdictionCode()).isEqualTo("CN");
    }

    @Test
    void rejectsInvalidRequestBounds() {
        LocalDate date = LocalDate.of(2026, 7, 24);
        assertThatThrownBy(() -> new RagRetrievalRequest(" ", 5, 0.5, "CN", date))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("question must not be blank");
        assertThatThrownBy(() -> new RagRetrievalRequest("q", 0, 0.5, "CN", date))
                .hasMessage("topK must be between 1 and 10");
        assertThatThrownBy(() -> new RagRetrievalRequest("q", 11, 0.5, "CN", date))
                .hasMessage("topK must be between 1 and 10");
        assertThatThrownBy(() -> new RagRetrievalRequest("q", 5, -0.01, "CN", date))
                .hasMessage("minScore must be between 0 and 1");
        assertThatThrownBy(() -> new RagRetrievalRequest("q", 5, 1.01, "CN", date))
                .hasMessage("minScore must be between 0 and 1");
        assertThatThrownBy(() -> new RagRetrievalRequest("q", 5, 0.5, " ", date))
                .hasMessage("jurisdictionCode must not be blank");
        assertThatThrownBy(() -> new RagRetrievalRequest("q", 5, 0.5, "CN", null))
                .hasMessage("asOfDate must not be null");
    }

    @Test
    void resultDefensivelyCopiesHitsAndRequiresSafeDiagnostic() {
        List<RagRetrievalHit> mutable = new ArrayList<>();
        mutable.add(hit(1L));
        RagRetrievalResult result = new RagRetrievalResult(mutable, false, null);
        mutable.clear();

        assertThat(result.hits()).hasSize(1);
        assertThatThrownBy(() -> result.hits().add(hit(2L)))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new RagRetrievalResult(List.of(), true, " "))
                .hasMessage("diagnosticCode is required for degraded results");
    }

    private RagRetrievalHit hit(Long id) {
        return new RagRetrievalHit(
                id, 10L, 0.9, "劳动合同法", "LAW", "第一章", "第1条",
                "https://example.test/law", "引用", 1,
                LocalDate.of(2020, 1, 1), null);
    }
}
```

- [ ] **Step 2: Run the test and confirm RED**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' -Dtest=RagRetrievalDomainTest test
```

Expected: test compilation fails because the retrieval records do not exist.

- [ ] **Step 3: Implement the three public retrieval records**

Create `RagRetrievalRequest.java`:

```java
package com.laborlaw.ragkbdemo.rag.retrieval;

import java.time.LocalDate;

public record RagRetrievalRequest(
        String question,
        int topK,
        double minScore,
        String jurisdictionCode,
        LocalDate asOfDate
) {
    public RagRetrievalRequest {
        question = normalize(question);
        jurisdictionCode = normalize(jurisdictionCode);
        if (question.isEmpty()) {
            throw new IllegalArgumentException("question must not be blank");
        }
        if (topK < 1 || topK > 10) {
            throw new IllegalArgumentException("topK must be between 1 and 10");
        }
        if (!Double.isFinite(minScore) || minScore < 0 || minScore > 1) {
            throw new IllegalArgumentException("minScore must be between 0 and 1");
        }
        if (jurisdictionCode.isEmpty()) {
            throw new IllegalArgumentException("jurisdictionCode must not be blank");
        }
        if (asOfDate == null) {
            throw new IllegalArgumentException("asOfDate must not be null");
        }
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }
}
```

Create `RagRetrievalHit.java`:

```java
package com.laborlaw.ragkbdemo.rag.retrieval;

import java.time.LocalDate;

public record RagRetrievalHit(
        Long chunkRefId,
        Long documentVersionId,
        double score,
        String sourceTitle,
        String sourceLabel,
        String section,
        String articleNo,
        String sourceUrl,
        String quote,
        Integer authorityLevel,
        LocalDate effectiveFrom,
        LocalDate effectiveTo
) {
}
```

Create `RagRetrievalResult.java`:

```java
package com.laborlaw.ragkbdemo.rag.retrieval;

import java.util.List;

public record RagRetrievalResult(
        List<RagRetrievalHit> hits,
        boolean degraded,
        String diagnosticCode
) {
    public RagRetrievalResult {
        hits = List.copyOf(hits == null ? List.of() : hits);
        if (degraded && (diagnosticCode == null || diagnosticCode.isBlank())) {
            throw new IllegalArgumentException(
                    "diagnosticCode is required for degraded results");
        }
        if (!degraded) {
            diagnosticCode = null;
        }
    }

    public static RagRetrievalResult success(List<RagRetrievalHit> hits) {
        return new RagRetrievalResult(hits, false, null);
    }

    public static RagRetrievalResult degraded(String diagnosticCode) {
        return new RagRetrievalResult(List.of(), true, diagnosticCode);
    }
}
```

- [ ] **Step 4: Add the internal candidate and dependency interfaces**

Create `RetrievalCandidate.java`:

```java
package com.laborlaw.ragkbdemo.rag.retrieval;

import java.time.LocalDate;

public record RetrievalCandidate(
        Long chunkRefId,
        Long documentVersionId,
        double score,
        String sourceTitle,
        String sourceLabel,
        String section,
        String articleNo,
        String sourceUrl,
        String quote,
        Integer authorityLevel,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        String documentStatus,
        String jurisdictionCode
) {
}
```

Create `EmbeddingGateway.java`:

```java
package com.laborlaw.ragkbdemo.rag.retrieval;

import java.util.List;

public interface EmbeddingGateway {
    List<Double> embed(String question);
    int expectedDimension();
}
```

Create `RetrievalCandidateGateway.java`:

```java
package com.laborlaw.ragkbdemo.rag.retrieval;

import java.util.List;

public interface RetrievalCandidateGateway {
    List<RetrievalCandidate> search(List<Double> vector, int candidateLimit);
}
```

Create `RagRetrievalException.java`:

```java
package com.laborlaw.ragkbdemo.rag.retrieval;

public class RagRetrievalException extends RuntimeException {
    private final String diagnosticCode;

    public RagRetrievalException(String diagnosticCode, String message) {
        super(message);
        this.diagnosticCode = diagnosticCode;
    }

    public RagRetrievalException(String diagnosticCode, String message, Throwable cause) {
        super(message, cause);
        this.diagnosticCode = diagnosticCode;
    }

    public String getDiagnosticCode() {
        return diagnosticCode;
    }
}
```

- [ ] **Step 5: Run the domain test and commit**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' -Dtest=RagRetrievalDomainTest test
```

Expected: all domain tests pass.

Commit:

```powershell
git add -- backend/src/main/java/com/laborlaw/ragkbdemo/rag/retrieval backend/src/test/java/com/laborlaw/ragkbdemo/rag/retrieval/RagRetrievalDomainTest.java
git commit -m "feat: define RAG retrieval domain"
```

---

### Task 3: Implement Legal Retrieval Policy and Adapters

**Files:**
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/retrieval/LegalRetrievalService.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/retrieval/ExistingEmbeddingGateway.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/retrieval/ElasticsearchRetrievalCandidateGateway.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/rag/retrieval/LegalRetrievalServiceTest.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/rag/retrieval/ElasticsearchRetrievalCandidateGatewayTest.java`

**Interfaces:**
- Consumes: `EmbeddingGateway`, `RetrievalCandidateGateway`, `RagRetrievalRequest`, and the existing `EsIndexService`.
- Produces: `RagRetrievalResult LegalRetrievalService.retrieve(RagRetrievalRequest request)`.
- Elasticsearch document contract: every returned hit must contain `chunk_ref_id`, `document_version_id`, `document_status`, `jurisdiction_code`, `source_title`, `source_label`, `content`, `authority_level`, and optional effective dates. Missing citation IDs are a protocol error, never a legacy-ID fallback.

- [ ] **Step 1: Write failing service policy tests**

Create `LegalRetrievalServiceTest.java` with these fixtures and tests:

```java
package com.laborlaw.ragkbdemo.rag.retrieval;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LegalRetrievalServiceTest {
    private static final LocalDate AS_OF = LocalDate.of(2026, 7, 24);

    @Test
    void filtersDeduplicatesSortsAndTruncates() {
        EmbeddingGateway embedding = embedding(List.of(0.1, 0.2), 2);
        RetrievalCandidateGateway candidates = (vector, limit) -> List.of(
                candidate(3L, 30L, 0.95, 3, "PUBLISHED", "CN",
                        AS_OF.minusYears(1), null, "相同 引用正文"),
                candidate(2L, 20L, 0.80, 1, "PUBLISHED", "CN",
                        AS_OF.minusYears(1), null, "更权威正文"),
                candidate(4L, 30L, 0.94, 3, "PUBLISHED", "CN",
                        AS_OF.minusYears(1), null, "相同引用正文"),
                candidate(5L, 50L, 0.99, 1, "DRAFT", "CN",
                        AS_OF.minusYears(1), null, "未发布"),
                candidate(6L, 60L, 0.99, 1, "PUBLISHED", "US",
                        AS_OF.minusYears(1), null, "错误辖区"),
                candidate(7L, 70L, 0.99, 1, "PUBLISHED", "CN",
                        AS_OF.minusYears(2), AS_OF.minusDays(1), "已失效"),
                candidate(8L, 80L, 0.40, 1, "PUBLISHED", "CN",
                        AS_OF.minusYears(1), null, "低分")
        );
        LegalRetrievalService service = new LegalRetrievalService(embedding, candidates);

        RagRetrievalResult result = service.retrieve(
                new RagRetrievalRequest("工资问题", 2, 0.6, "CN", AS_OF));

        assertThat(result.degraded()).isFalse();
        assertThat(result.hits()).extracting(RagRetrievalHit::chunkRefId)
                .containsExactly(2L, 3L);
    }

    @Test
    void returnsEmptySuccessWhenThereAreNoCandidates() {
        LegalRetrievalService service = new LegalRetrievalService(
                embedding(List.of(0.1, 0.2), 2), (vector, limit) -> List.of());

        RagRetrievalResult result = service.retrieve(
                new RagRetrievalRequest("工资问题", 5, 0.6, "CN", AS_OF));

        assertThat(result.hits()).isEmpty();
        assertThat(result.degraded()).isFalse();
    }

    @Test
    void rejectsEmbeddingDimensionMismatch() {
        LegalRetrievalService service = new LegalRetrievalService(
                embedding(List.of(0.1), 2), (vector, limit) -> List.of());

        assertThatThrownBy(() -> service.retrieve(
                new RagRetrievalRequest("工资问题", 5, 0.6, "CN", AS_OF)))
                .isInstanceOf(RagRetrievalException.class)
                .extracting(ex -> ((RagRetrievalException) ex).getDiagnosticCode())
                .isEqualTo("EMBEDDING_DIMENSION_MISMATCH");
    }

    @Test
    void returnsDifferentDegradedCodesForEmbeddingAndSearchOutages() {
        EmbeddingGateway failedEmbedding = new EmbeddingGateway() {
            public List<Double> embed(String question) {
                throw new RagRetrievalException(
                        "EMBEDDING_UNAVAILABLE", "embedding unavailable");
            }
            public int expectedDimension() {
                return 2;
            }
        };
        LegalRetrievalService embeddingService =
                new LegalRetrievalService(failedEmbedding, (vector, limit) -> List.of());
        assertThat(embeddingService.retrieve(request()).diagnosticCode())
                .isEqualTo("EMBEDDING_UNAVAILABLE");

        LegalRetrievalService searchService = new LegalRetrievalService(
                embedding(List.of(0.1, 0.2), 2),
                (vector, limit) -> {
                    throw new RagRetrievalException(
                            "SEARCH_UNAVAILABLE", "search unavailable");
                });
        assertThat(searchService.retrieve(request()).diagnosticCode())
                .isEqualTo("SEARCH_UNAVAILABLE");
    }

    private RagRetrievalRequest request() {
        return new RagRetrievalRequest("工资问题", 5, 0.6, "CN", AS_OF);
    }

    private EmbeddingGateway embedding(List<Double> vector, int dimension) {
        return new EmbeddingGateway() {
            public List<Double> embed(String question) {
                return vector;
            }
            public int expectedDimension() {
                return dimension;
            }
        };
    }

    private RetrievalCandidate candidate(
            long chunkId,
            long versionId,
            double score,
            int authority,
            String status,
            String jurisdiction,
            LocalDate from,
            LocalDate to,
            String quote
    ) {
        return new RetrievalCandidate(
                chunkId, versionId, score, "来源" + versionId, "LAW", "章节",
                "第1条", "https://example.test/" + versionId, quote, authority,
                from, to, status, jurisdiction);
    }
}
```

- [ ] **Step 2: Run the service test and confirm RED**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' -Dtest=LegalRetrievalServiceTest test
```

Expected: compilation fails because `LegalRetrievalService` does not exist.

- [ ] **Step 3: Implement the retrieval policy**

Create `LegalRetrievalService.java`:

```java
package com.laborlaw.ragkbdemo.rag.retrieval;

import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Service
public class LegalRetrievalService {
    private static final int CANDIDATE_MULTIPLIER = 4;
    private static final int MAX_CANDIDATES = 40;
    private static final Set<String> DEGRADED_CODES = Set.of(
            "EMBEDDING_UNAVAILABLE", "SEARCH_UNAVAILABLE");

    private final EmbeddingGateway embeddingGateway;
    private final RetrievalCandidateGateway candidateGateway;

    public LegalRetrievalService(
            EmbeddingGateway embeddingGateway,
            RetrievalCandidateGateway candidateGateway
    ) {
        this.embeddingGateway = embeddingGateway;
        this.candidateGateway = candidateGateway;
    }

    public RagRetrievalResult retrieve(RagRetrievalRequest request) {
        List<Double> vector;
        try {
            vector = List.copyOf(embeddingGateway.embed(request.question()));
        } catch (RagRetrievalException ex) {
            return degradeOrRethrow(ex);
        }
        int expected = embeddingGateway.expectedDimension();
        if (vector.size() != expected) {
            throw new RagRetrievalException(
                    "EMBEDDING_DIMENSION_MISMATCH",
                    "embedding dimension does not match configured index dimension");
        }

        List<RetrievalCandidate> candidates;
        try {
            int candidateLimit = Math.min(
                    MAX_CANDIDATES, request.topK() * CANDIDATE_MULTIPLIER);
            candidates = candidateGateway.search(vector, candidateLimit);
        } catch (RagRetrievalException ex) {
            return degradeOrRethrow(ex);
        }

        Set<Long> versions = new HashSet<>();
        Set<String> normalizedQuotes = new HashSet<>();
        List<RetrievalCandidate> accepted = new ArrayList<>();
        candidates.stream()
                .filter(candidate -> candidate.score() >= request.minScore())
                .filter(candidate -> "PUBLISHED".equalsIgnoreCase(
                        candidate.documentStatus()))
                .filter(candidate -> request.jurisdictionCode().equalsIgnoreCase(
                        candidate.jurisdictionCode()))
                .filter(candidate -> candidate.effectiveFrom() == null
                        || !candidate.effectiveFrom().isAfter(request.asOfDate()))
                .filter(candidate -> candidate.effectiveTo() == null
                        || !candidate.effectiveTo().isBefore(request.asOfDate()))
                .sorted(candidateOrder())
                .forEach(candidate -> {
                    String normalizedQuote = normalizeQuote(candidate.quote());
                    if (versions.add(candidate.documentVersionId())
                            && normalizedQuotes.add(normalizedQuote)) {
                        accepted.add(candidate);
                    }
                });

        List<RagRetrievalHit> hits = accepted.stream()
                .limit(request.topK())
                .map(this::toHit)
                .toList();
        return RagRetrievalResult.success(hits);
    }

    private RagRetrievalResult degradeOrRethrow(RagRetrievalException ex) {
        if (DEGRADED_CODES.contains(ex.getDiagnosticCode())) {
            return RagRetrievalResult.degraded(ex.getDiagnosticCode());
        }
        throw ex;
    }

    private Comparator<RetrievalCandidate> candidateOrder() {
        return Comparator
                .comparing(
                        RetrievalCandidate::authorityLevel,
                        Comparator.nullsLast(Integer::compareTo))
                .thenComparing(
                        RetrievalCandidate::score,
                        Comparator.reverseOrder())
                .thenComparing(
                        RetrievalCandidate::chunkRefId,
                        Comparator.nullsLast(Long::compareTo));
    }

    private String normalizeQuote(String quote) {
        String value = quote == null ? "" : quote;
        return Normalizer.normalize(value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("[\\p{P}\\p{S}\\s]+", "");
    }

    private RagRetrievalHit toHit(RetrievalCandidate candidate) {
        return new RagRetrievalHit(
                candidate.chunkRefId(),
                candidate.documentVersionId(),
                candidate.score(),
                candidate.sourceTitle(),
                candidate.sourceLabel(),
                candidate.section(),
                candidate.articleNo(),
                candidate.sourceUrl(),
                candidate.quote(),
                candidate.authorityLevel(),
                candidate.effectiveFrom(),
                candidate.effectiveTo());
    }
}
```

- [ ] **Step 4: Run the service policy test GREEN**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' -Dtest=LegalRetrievalServiceTest test
```

Expected: all four service tests pass.

- [ ] **Step 5: Add the existing embedding adapter**

Create `ExistingEmbeddingGateway.java`:

```java
package com.laborlaw.ragkbdemo.rag.retrieval;

import com.laborlaw.ragkbdemo.exception.EsOperationException;
import com.laborlaw.ragkbdemo.service.EsIndexService;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class ExistingEmbeddingGateway implements EmbeddingGateway {
    private final EsIndexService esIndexService;

    public ExistingEmbeddingGateway(EsIndexService esIndexService) {
        this.esIndexService = esIndexService;
    }

    @Override
    public List<Double> embed(String question) {
        try {
            List<Double> vector = esIndexService.embedText(question);
            int expected = expectedDimension();
            if (vector == null || vector.size() < expected) {
                throw new RagRetrievalException(
                        "EMBEDDING_DIMENSION_MISMATCH",
                        "embedding dimension is smaller than the index dimension");
            }
            if (vector.size() == expected) {
                return List.copyOf(vector);
            }
            return List.copyOf(vector.subList(0, expected));
        } catch (RagRetrievalException ex) {
            throw ex;
        } catch (EsOperationException | IllegalStateException ex) {
            throw new RagRetrievalException(
                    "EMBEDDING_UNAVAILABLE", "embedding service is unavailable", ex);
        }
    }

    @Override
    public int expectedDimension() {
        return esIndexService.contentVectorDimension();
    }
}
```

- [ ] **Step 6: Write the failing Elasticsearch adapter tests**

Create `ElasticsearchRetrievalCandidateGatewayTest.java` using an in-process
`HttpServer`. The test server must return this exact success response:

```json
{
  "hits": {
    "hits": [
      {
        "_score": 0.91,
        "_source": {
          "chunk_ref_id": 11,
          "document_version_id": 22,
          "document_status": "PUBLISHED",
          "jurisdiction_code": "CN",
          "source_title": "劳动合同法",
          "source_label": "LAW",
          "section": "第一章",
          "article_no": "第1条",
          "source_url": "https://example.test/law",
          "content": "引用正文",
          "authority_level": 1,
          "effective_from": "2020-01-01",
          "effective_to": null
        }
      }
    ]
  }
}
```

The test class must assert:

```java
assertThat(result).singleElement().satisfies(candidate -> {
    assertThat(candidate.chunkRefId()).isEqualTo(11L);
    assertThat(candidate.documentVersionId()).isEqualTo(22L);
    assertThat(candidate.score()).isEqualTo(0.91);
    assertThat(candidate.quote()).isEqualTo("引用正文");
});
assertThat(capturedPath.get()).isEqualTo("/es/legal_chunk_index_g5/_search");
assertThat(capturedBody.get()).contains("\"knn\"");
assertThat(capturedBody.get()).contains("\"content_vector\"");
assertThat(capturedBody.get()).contains("\"k\":8");
```

Add two more tests:

```java
assertThatThrownBy(() -> gateway.search(List.of(0.1, 0.2), 8))
        .isInstanceOf(RagRetrievalException.class)
        .extracting(ex -> ((RagRetrievalException) ex).getDiagnosticCode())
        .isEqualTo("SEARCH_PROTOCOL_ERROR");
```

Use the assertion above when the response omits `chunk_ref_id` or
`document_version_id`. For an HTTP 503 response, assert diagnostic code
`SEARCH_UNAVAILABLE`.

- [ ] **Step 7: Run the adapter test and confirm RED**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' -Dtest=ElasticsearchRetrievalCandidateGatewayTest test
```

Expected: compilation fails because the adapter does not exist.

- [ ] **Step 8: Implement the Elasticsearch candidate adapter**

Create `ElasticsearchRetrievalCandidateGateway.java` with:

```java
package com.laborlaw.ragkbdemo.rag.retrieval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.config.RagAiProperties;
import com.laborlaw.ragkbdemo.service.EsIndexService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class ElasticsearchRetrievalCandidateGateway
        implements RetrievalCandidateGateway {
    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    private final RagAiProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Autowired
    public ElasticsearchRetrievalCandidateGateway(
            RagAiProperties properties,
            ObjectMapper objectMapper
    ) {
        this(properties, objectMapper,
                HttpClient.newBuilder().connectTimeout(TIMEOUT).build());
    }

    ElasticsearchRetrievalCandidateGateway(
            RagAiProperties properties,
            ObjectMapper objectMapper,
            HttpClient httpClient
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    @Override
    public List<RetrievalCandidate> search(
            List<Double> vector,
            int candidateLimit
    ) {
        Map<String, Object> knn = new LinkedHashMap<>();
        knn.put("field", "content_vector");
        knn.put("query_vector", vector);
        knn.put("k", candidateLimit);
        knn.put("num_candidates", Math.min(100, candidateLimit * 2));
        Map<String, Object> body = Map.of(
                "size", candidateLimit,
                "knn", knn,
                "_source", List.of(
                        "chunk_ref_id", "document_version_id", "document_status",
                        "jurisdiction_code", "source_title", "source_label",
                        "section", "article_no", "source_url", "content",
                        "authority_level", "effective_from", "effective_to"));
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(searchUri())
                    .timeout(TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(body),
                            StandardCharsets.UTF_8));
            addBasicAuth(builder);
            HttpResponse<String> response = httpClient.send(
                    builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() == 401 || response.statusCode() == 403) {
                throw new RagRetrievalException(
                        "SEARCH_CONFIGURATION_ERROR",
                        "search authentication is not configured correctly");
            }
            if (response.statusCode() >= 400 && response.statusCode() < 500) {
                throw new RagRetrievalException(
                        "SEARCH_PROTOCOL_ERROR",
                        "search request is incompatible with the configured index");
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new RagRetrievalException(
                        "SEARCH_UNAVAILABLE", "search service is unavailable");
            }
            return parseCandidates(response.body());
        } catch (RagRetrievalException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RagRetrievalException(
                    "SEARCH_UNAVAILABLE", "search request was interrupted", ex);
        } catch (Exception ex) {
            throw new RagRetrievalException(
                    "SEARCH_UNAVAILABLE", "search service is unavailable", ex);
        }
    }

    private List<RetrievalCandidate> parseCandidates(String json) {
        try {
            JsonNode hits = objectMapper.readTree(json).path("hits").path("hits");
            if (!hits.isArray()) {
                throw protocolError();
            }
            List<RetrievalCandidate> result = new ArrayList<>();
            for (JsonNode hit : hits) {
                JsonNode source = hit.path("_source");
                if (!source.hasNonNull("chunk_ref_id")
                        || !source.hasNonNull("document_version_id")) {
                    throw protocolError();
                }
                result.add(new RetrievalCandidate(
                        source.path("chunk_ref_id").longValue(),
                        source.path("document_version_id").longValue(),
                        hit.path("_score").doubleValue(),
                        text(source, "source_title"),
                        text(source, "source_label"),
                        text(source, "section"),
                        text(source, "article_no"),
                        text(source, "source_url"),
                        text(source, "content"),
                        source.path("authority_level").isNumber()
                                ? source.path("authority_level").intValue() : null,
                        date(source, "effective_from"),
                        date(source, "effective_to"),
                        text(source, "document_status"),
                        text(source, "jurisdiction_code")));
            }
            return List.copyOf(result);
        } catch (RagRetrievalException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new RagRetrievalException(
                    "SEARCH_PROTOCOL_ERROR", "search response is incompatible", ex);
        }
    }

    private URI searchUri() {
        RagAiProperties.Elasticsearch es = properties.getElasticsearch();
        if (es == null || !StringUtils.hasText(es.getUrl())) {
            throw new RagRetrievalException(
                    "SEARCH_CONFIGURATION_ERROR",
                    "search endpoint is not configured");
        }
        String base = es.getUrl().trim().replaceAll("/+$", "");
        return URI.create(base + "/" + EsIndexService.DEFAULT_INDEX_NAME + "/_search");
    }

    private void addBasicAuth(HttpRequest.Builder builder) {
        RagAiProperties.Elasticsearch es = properties.getElasticsearch();
        if (!StringUtils.hasText(es.getUsername())
                || !StringUtils.hasText(es.getPassword())) {
            return;
        }
        String raw = es.getUsername().trim() + ":" + es.getPassword().trim();
        builder.header("Authorization", "Basic " + Base64.getEncoder()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8)));
    }

    private String text(JsonNode source, String field) {
        JsonNode node = source.path(field);
        return node.isMissingNode() || node.isNull() ? null : node.asText();
    }

    private LocalDate date(JsonNode source, String field) {
        String value = text(source, field);
        return value == null || value.isBlank() ? null : LocalDate.parse(value);
    }

    private RagRetrievalException protocolError() {
        return new RagRetrievalException(
                "SEARCH_PROTOCOL_ERROR", "search response is incompatible");
    }
}
```

The adapter intentionally rejects legacy index documents without real
`chunk_ref_id` and `document_version_id`. Do not weaken this check.

- [ ] **Step 9: Run retrieval tests and existing indexing regression tests**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' '-Dtest=RagRetrievalDomainTest,LegalRetrievalServiceTest,ElasticsearchRetrievalCandidateGatewayTest,EsIndexServiceTest,LegalDocumentIndexServiceTest' test
```

Expected: all selected tests pass and existing indexing behavior is unchanged.

- [ ] **Step 10: Commit the retrieval implementation**

```powershell
git add -- backend/src/main/java/com/laborlaw/ragkbdemo/rag/retrieval backend/src/test/java/com/laborlaw/ragkbdemo/rag/retrieval
git commit -m "feat: add legal knowledge retrieval service"
```

---

### Task 4: Add the Provider-Neutral Chat Generation Gateway

**Files:**
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/generation/ChatGenerationRequest.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/generation/ChatGenerationResponse.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/generation/ChatGenerationGateway.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/generation/ChatGenerationException.java`
- Create: `backend/src/main/java/com/laborlaw/ragkbdemo/rag/generation/OpenAiCompatibleChatGenerationGateway.java`
- Create: `backend/src/test/java/com/laborlaw/ragkbdemo/rag/generation/ChatGenerationGatewayTest.java`

**Interfaces:**
- Consumes: `RagAiProperties.chat`, Jackson, and JDK `HttpClient`.
- Produces:
  - `ChatGenerationResponse ChatGenerationGateway.generate(ChatGenerationRequest request)`
  - safe error codes `CHAT_CONFIGURATION_ERROR`, `CHAT_TIMEOUT`, `CHAT_HTTP_ERROR`, `CHAT_EMPTY_RESPONSE`, and `CHAT_PROTOCOL_ERROR`.

- [ ] **Step 1: Write failing request validation and local HTTP adapter tests**

Create `ChatGenerationGatewayTest.java` using `HttpServer` following the existing
`AiPingServiceTest` pattern. Include these assertions:

```java
assertThatThrownBy(() -> new ChatGenerationRequest(
        " ", "问题", List.of("依据"), "{}", "req-1"))
        .hasMessage("systemPrompt must not be blank");
assertThatThrownBy(() -> new ChatGenerationRequest(
        "system", " ", List.of("依据"), "{}", "req-1"))
        .hasMessage("question must not be blank");
```

For a 200 response:

```json
{
  "model": "qwen2.5:7b",
  "choices": [
    {
      "finish_reason": "stop",
      "message": {"content": "{\"conclusion_summary\":\"可主张工资\"}"}
    }
  ],
  "usage": {"prompt_tokens": 12, "completion_tokens": 8}
}
```

Assert:

```java
assertThat(response.rawText()).contains("conclusion_summary");
assertThat(response.modelName()).isEqualTo("qwen2.5:7b");
assertThat(response.finishReason()).isEqualTo("stop");
assertThat(response.inputTokens()).isEqualTo(12);
assertThat(response.outputTokens()).isEqualTo(8);
assertThat(capturedPath.get()).isEqualTo("/v1/chat/completions");
assertThat(capturedBody.get()).contains("\"stream\":false");
assertThat(capturedBody.get()).contains("\"response_format\"");
```

Add separate server responses and assert exact diagnostic codes:

- HTTP 503 -> `CHAT_HTTP_ERROR`
- `{"choices":[]}` -> `CHAT_EMPTY_RESPONSE`
- `{not-json` -> `CHAT_PROTOCOL_ERROR`

For timeout, construct the adapter with `Duration.ofMillis(50)`, let the server
handler wait 200 ms, and assert `CHAT_TIMEOUT`.

- [ ] **Step 2: Run the generation test and confirm RED**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' -Dtest=ChatGenerationGatewayTest test
```

Expected: compilation fails because the generation types do not exist.

- [ ] **Step 3: Add request, response, interface, and exception**

Create `ChatGenerationRequest.java`:

```java
package com.laborlaw.ragkbdemo.rag.generation;

import java.util.List;

public record ChatGenerationRequest(
        String systemPrompt,
        String question,
        List<String> contextBlocks,
        String responseSchema,
        String requestId
) {
    public ChatGenerationRequest {
        systemPrompt = normalize(systemPrompt);
        question = normalize(question);
        responseSchema = normalize(responseSchema);
        requestId = normalize(requestId);
        contextBlocks = List.copyOf(contextBlocks == null ? List.of() : contextBlocks);
        if (systemPrompt.isEmpty()) {
            throw new IllegalArgumentException("systemPrompt must not be blank");
        }
        if (question.isEmpty()) {
            throw new IllegalArgumentException("question must not be blank");
        }
        if (responseSchema.isEmpty()) {
            throw new IllegalArgumentException("responseSchema must not be blank");
        }
        if (requestId.isEmpty()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }
}
```

Create `ChatGenerationResponse.java`:

```java
package com.laborlaw.ragkbdemo.rag.generation;

public record ChatGenerationResponse(
        String rawText,
        String modelName,
        String finishReason,
        int inputTokens,
        int outputTokens
) {
}
```

Create `ChatGenerationGateway.java`:

```java
package com.laborlaw.ragkbdemo.rag.generation;

public interface ChatGenerationGateway {
    ChatGenerationResponse generate(ChatGenerationRequest request);
}
```

Create `ChatGenerationException.java`:

```java
package com.laborlaw.ragkbdemo.rag.generation;

public class ChatGenerationException extends RuntimeException {
    private final String diagnosticCode;

    public ChatGenerationException(String diagnosticCode, String message) {
        super(message);
        this.diagnosticCode = diagnosticCode;
    }

    public ChatGenerationException(
            String diagnosticCode,
            String message,
            Throwable cause
    ) {
        super(message, cause);
        this.diagnosticCode = diagnosticCode;
    }

    public String getDiagnosticCode() {
        return diagnosticCode;
    }
}
```

- [ ] **Step 4: Implement the OpenAI-compatible adapter**

Create `OpenAiCompatibleChatGenerationGateway.java`:

```java
package com.laborlaw.ragkbdemo.rag.generation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.laborlaw.ragkbdemo.config.RagAiProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

@Component
public class OpenAiCompatibleChatGenerationGateway
        implements ChatGenerationGateway {
    private static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(3);

    private final RagAiProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Duration timeout;

    @Autowired
    public OpenAiCompatibleChatGenerationGateway(
            RagAiProperties properties,
            ObjectMapper objectMapper
    ) {
        this(properties, objectMapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build(),
                DEFAULT_TIMEOUT);
    }

    OpenAiCompatibleChatGenerationGateway(
            RagAiProperties properties,
            ObjectMapper objectMapper,
            HttpClient httpClient,
            Duration timeout
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.timeout = timeout;
    }

    @Override
    public ChatGenerationResponse generate(ChatGenerationRequest request) {
        RagAiProperties.ModelEndpoint chat = properties.getChat();
        if (chat == null
                || !StringUtils.hasText(chat.getBaseUrl())
                || !StringUtils.hasText(chat.getModel())) {
            throw new ChatGenerationException(
                    "CHAT_CONFIGURATION_ERROR", "chat endpoint is not configured");
        }
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint(chat))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .header("X-Request-Id", request.requestId())
                    .POST(HttpRequest.BodyPublishers.ofString(
                            buildBody(chat, request), StandardCharsets.UTF_8));
            if (StringUtils.hasText(chat.getApiKey())) {
                builder.header("Authorization", "Bearer " + chat.getApiKey().trim());
            }
            HttpResponse<String> response = httpClient.send(
                    builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ChatGenerationException(
                        "CHAT_HTTP_ERROR", "chat service returned a non-success status");
            }
            return parse(response.body());
        } catch (ChatGenerationException ex) {
            throw ex;
        } catch (HttpTimeoutException ex) {
            throw new ChatGenerationException(
                    "CHAT_TIMEOUT", "chat service timed out", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ChatGenerationException(
                    "CHAT_TIMEOUT", "chat request was interrupted", ex);
        } catch (Exception ex) {
            throw new ChatGenerationException(
                    "CHAT_PROTOCOL_ERROR", "chat response is incompatible", ex);
        }
    }

    private String buildBody(
            RagAiProperties.ModelEndpoint chat,
            ChatGenerationRequest request
    ) throws Exception {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", chat.getModel().trim());
        root.put("stream", false);
        ArrayNode messages = root.putArray("messages");
        messages.addObject()
                .put("role", "system")
                .put("content", request.systemPrompt());
        String context = String.join("\n\n", request.contextBlocks());
        messages.addObject()
                .put("role", "user")
                .put("content", context + "\n\n用户问题：\n" + request.question());
        ObjectNode format = root.putObject("response_format");
        format.put("type", "json_schema");
        ObjectNode schema = format.putObject("json_schema");
        schema.put("name", "legal_answer");
        schema.put("strict", true);
        schema.set("schema", objectMapper.readTree(request.responseSchema()));
        return objectMapper.writeValueAsString(root);
    }

    private ChatGenerationResponse parse(String body) {
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.isEmpty()) {
                throw new ChatGenerationException(
                        "CHAT_EMPTY_RESPONSE", "chat response did not contain a choice");
            }
            JsonNode choice = choices.get(0);
            String content = choice.path("message").path("content").asText("");
            if (content.isBlank()) {
                throw new ChatGenerationException(
                        "CHAT_EMPTY_RESPONSE", "chat response content was empty");
            }
            JsonNode usage = root.path("usage");
            return new ChatGenerationResponse(
                    content,
                    root.path("model").asText(""),
                    choice.path("finish_reason").asText(""),
                    usage.path("prompt_tokens").asInt(0),
                    usage.path("completion_tokens").asInt(0));
        } catch (ChatGenerationException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ChatGenerationException(
                    "CHAT_PROTOCOL_ERROR", "chat response is incompatible", ex);
        }
    }

    private URI endpoint(RagAiProperties.ModelEndpoint chat) {
        String base = chat.getBaseUrl().trim().replaceAll("/+$", "");
        return URI.create(base + "/chat/completions");
    }
}
```

- [ ] **Step 5: Run generation and AI ping regression tests**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' '-Dtest=ChatGenerationGatewayTest,AiPingServiceTest,AiPingControllerTest' test
```

Expected: all selected tests pass. Confirm the test-captured request body does
not contain an API key and the existing `/api/ai/ping` tests remain unchanged.

- [ ] **Step 6: Commit the generation gateway**

```powershell
git add -- backend/src/main/java/com/laborlaw/ragkbdemo/rag/generation backend/src/test/java/com/laborlaw/ragkbdemo/rag/generation
git commit -m "feat: add chat generation gateway"
```

---

### Task 5: Full Verification and Handoff

**Files:**
- Modify: `docs/next-conversation-prompt.md`
- Verify only: `frontend/**`

**Interfaces:**
- Consumes: all Task 1–4 outputs.
- Produces: fresh verification evidence and an updated handoff that identifies the legacy-index compatibility limit.

- [ ] **Step 1: Run all focused Lesson 2 tests**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' '-Dtest=QaPersistenceMappingContractTest,RagRetrievalDomainTest,LegalRetrievalServiceTest,ElasticsearchRetrievalCandidateGatewayTest,ChatGenerationGatewayTest' test
```

Expected: every listed test class passes with zero failures.

- [ ] **Step 2: Run the complete backend suite and package**

Run:

```powershell
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' test
& 'D:\AI_project\course-materials\lesson-01-project-bootstrap\resources\toolchain\apache-maven-3.9.9\bin\mvn.cmd' package -DskipTests
```

Expected: both commands exit with code 0. Record the exact backend test count
from Surefire rather than copying the historical count.

- [ ] **Step 3: Confirm the frontend was not changed and still passes**

Run:

```powershell
git diff --name-only 706ca62..HEAD -- frontend
Set-Location ..\frontend
npm.cmd test -- --run
npm.cmd run build
```

Expected: the Git command prints no frontend paths; 22 frontend tests pass; the
Vite production build succeeds. Return to the repository root after this step.

- [ ] **Step 4: Run safety and scope scans**

Run from the repository root:

```powershell
rg -n "RequestMapping.*api/qa|PostMapping.*ask|/api/qa/ask" backend/src/main/java
rg -n "Authorization|apiKey|password|question|query_vector" backend/src/main/java/com/laborlaw/ragkbdemo/rag
git status --short
git diff --check
```

Expected:

- No new `/api/qa/ask` Controller exists.
- Authentication headers are only constructed inside adapters and never logged.
- No logging statement contains a full question or vector.
- `git diff --check` reports no whitespace errors.
- The pre-existing database design document remains unstaged and unchanged by
  this implementation.

- [ ] **Step 5: Update the handoff with exact fresh results**

Update `docs/next-conversation-prompt.md` with:

- the exact new backend test count;
- the unchanged frontend test count;
- focused test and package outcomes;
- completed persistence, retrieval, and generation contracts;
- the explicit limitation that existing legacy ES documents do not yet contain
  trustworthy `chunk_ref_id` and `document_version_id`;
- the statement that real MySQL, Elasticsearch, Embedding, and Chat integration
  remains unverified;
- the next recommended milestone: Lesson 3 `/api/qa/ask`, after the ingestion
  path emits the retrieval document contract or a compatible index fixture is
  available.

Do not claim real external connectivity.

- [ ] **Step 6: Commit the verification handoff**

```powershell
git add -- docs/next-conversation-prompt.md
git commit -m "docs: record RAG retrieval foundation"
```

- [ ] **Step 7: Review final branch state**

Run:

```powershell
git status --short --branch
git log -8 --oneline --decorate
```

Expected: only the preserved pre-existing database design document modification
remains in the working tree. Do not merge, push, delete the branch, or clean the
worktree without a separate user choice.
