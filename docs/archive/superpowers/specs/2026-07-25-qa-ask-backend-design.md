# QA Ask Backend MVP Design

## 1. Purpose

Build the first AI question-answering milestone on top of the completed formal
legacy knowledge ingestion and RAG foundations:

- establish a formal-index-compatible Elasticsearch fixture;
- expose `POST /api/qa/ask`;
- support isolated anonymous sessions and idempotent retries;
- retrieve only published formal evidence;
- generate and strictly validate a structured legal answer;
- persist messages, generation state, claims, and citation snapshots atomically;
- prevent anonymous enumeration of global QA data.

This milestone covers the backend only. Frontend integration and real MySQL,
Elasticsearch, Embedding, and Chat end-to-end verification are separate later
milestones.

## 2. Preconditions and Baseline

The implementation starts from `main` after PR #1. The existing components are
reused rather than reimplemented:

- `LegalRetrievalService`
- `EmbeddingGateway`
- `RetrievalCandidateGateway`
- `ChatGenerationGateway`
- the OpenAI-compatible Embedding, Elasticsearch, and Chat adapters
- V2 QA and AI tables, entities, and mappers
- V3 `LABOR_LAW_QA` prompt seed
- the formal `legal_knowledge_index_v1` mapping and ingestion gateway

Before the QA controller is implemented, a shared local HTTP fixture must prove
that a document written through `ElasticsearchKnowledgeIndexGateway` can be
returned through `ElasticsearchRetrievalCandidateGateway` with:

- positive `chunk_ref_id`;
- positive `document_version_id`;
- the exact formal mapping field names;
- only `PUBLISHED` documents accepted by the retrieval service.

The fixture is compatibility evidence, not real Elasticsearch verification.

## 3. Scope

### 3.1 Included

- formal-index write-to-retrieval compatibility fixture;
- schema migrations after V4;
- anonymous session access-token hashing and verification;
- public answer identifiers;
- a structured prompt version derived from `LABOR_LAW_QA`;
- `POST /api/qa/ask`;
- server-controlled retrieval parameters;
- short-transaction preparation, completion, and failure persistence;
- structured generation parsing and evidence whitelist enforcement;
- safe `COMPLETED`, `INSUFFICIENT`, `REFUSED`, `GENERATING`, and `FAILED`
  outcomes;
- administrator-only global QA record and citation queries;
- focused, security, controller, service, persistence, and full regression
  tests;
- backend packaging verification.

### 3.2 Excluded

- frontend changes;
- ordinary-user login or account-bound sessions;
- session-history UI and its anonymous history endpoint;
- streaming responses;
- asynchronous queues, workers, schedulers, or leases;
- automatic recovery scheduling;
- real external-service availability claims;
- changes to V1-V4 or the legacy `legal_chunk_index_g5` index.

## 4. Chosen Architecture

Use a three-stage synchronous orchestrator with short transactions:

```text
prepare transaction
-> external retrieval and generation
-> completion transaction
```

External failures use a separate failure transaction. No database transaction
remains open during Embedding, Elasticsearch, or Chat calls.

This approach is preferred over:

- one long transaction, which would hold connections and locks during slow
  provider calls;
- an asynchronous worker, which would require leases, scheduling, polling, and
  stale-task recovery beyond this milestone.

### 4.1 `QaAskController`

Owns the public HTTP contract and Jakarta Validation. It receives the optional
session token header and delegates to `QaAskService`. It does not access
mappers, Elasticsearch, or model clients.

### 4.2 `QaAskPreparationService`

Owns the preparation transaction:

- create a new anonymous session or validate an existing session;
- hash and compare the session access token;
- persist the redacted USER message;
- create an ASSISTANT placeholder message;
- create a `GENERATING` answer;
- create a `RUNNING` generation run;
- update `last_active_at`;
- reuse an existing request by `(session_id, client_request_id)`.

It returns a preparation context containing internal IDs, public IDs, the
redacted question, prompt version, and whether the request is new, already
terminal, or already generating.

### 4.3 `QaAskService`

Owns orchestration outside database transactions:

- handle idempotent terminal and in-progress results;
- call `LegalRetrievalService`;
- turn accepted hits into immutable numbered context blocks;
- skip Chat when evidence is insufficient;
- call `ChatGenerationGateway` when evidence exists;
- parse and validate the structured result;
- delegate terminal persistence to the completion or failure service.

### 4.4 `StructuredLegalAnswerParser`

Strictly parses the provider JSON into a dedicated domain object. It rejects
unknown fields, missing fields, incompatible types, invalid claim types,
unknown citations, duplicate citations, and configured size-limit violations.

### 4.5 `QaAnswerCompletionService`

Owns one completion transaction:

- update the ASSISTANT message with an application-rendered answer;
- update the structured `qa_answer`;
- insert validated `qa_answer_claim` rows;
- insert citation snapshots copied from retrieval hits;
- update `ai_generation_run` with a terminal status and safe metrics.

Any write failure rolls back the complete terminal result. The controller must
not return success after a persistence failure.

### 4.6 `QaGenerationRecoveryService`

Provides an explicit callable recovery boundary for records that remain
`GENERATING` or `RUNNING` beyond a configured threshold. This milestone does
not schedule it automatically.

## 5. Database Changes

Published V1-V4 migrations remain immutable.

### 5.1 Session and answer identifiers

A new migration adds:

- `qa_session.access_token_hash CHAR(64) NULL`;
- `qa_answer.public_id CHAR(26)`, backfilled for existing rows, made non-null,
  and protected by a unique key.

Existing sessions with a null access-token hash are not accessible through the
anonymous QA API. New anonymous sessions must always persist a SHA-256 token
hash.

The raw token is returned once when a new session is created. It is never
stored, logged, placed in an error, or returned for later requests.

### 5.2 Structured prompt version

A later migration inserts an immutable `LABOR_LAW_QA` prompt version that:

- instructs the model to use only supplied evidence;
- defines numbered evidence references;
- requires strict structured JSON;
- forbids invented laws, source metadata, or guarantees;
- requires cautious handling when evidence is insufficient.

The migration activates this version by updating
`ai_prompt.current_version_id`. V3 and its `v1.0` prompt remain unchanged.

Every generation run references the exact prompt version used.

## 6. Public API

### 6.1 Request

```http
POST /api/qa/ask
Content-Type: application/json
X-QA-Session-Token: required only when sessionId is present
```

```json
{
  "sessionId": null,
  "clientRequestId": "01K0EXAMPLECLIENTREQUEST",
  "question": "试用期最长可以约定多久？",
  "jurisdictionCode": "CN",
  "asOfDate": "2026-07-25"
}
```

Validation:

- `sessionId` is optional and must match the project's 26-character public-ID
  format when present;
- `clientRequestId` is required, trimmed, and at most 64 characters;
- `question` is required and contains 2-2000 characters after trimming;
- `jurisdictionCode` defaults to and currently only accepts `CN`;
- `asOfDate` defaults to the server's current local date;
- `topK` and `minScore` are bounded server configuration, not client input.

### 6.2 Response

```json
{
  "sessionId": "01K0EXAMPLESESSIONPUBLIC00",
  "sessionToken": "returned-only-for-a-new-session",
  "answerId": "01K0EXAMPLEANSWERPUBLIC000",
  "status": "COMPLETED",
  "answer": {
    "conclusionSummary": "……",
    "actionSteps": [],
    "evidenceChecklist": [],
    "cautions": [],
    "disclaimer": "本回答仅供参考，不构成正式法律意见。"
  },
  "citations": [
    {
      "citationNo": 1,
      "chunkRefId": 1,
      "documentVersionId": 2,
      "sourceTitle": "中华人民共和国劳动合同法",
      "sourceLabel": "legacy-import",
      "section": "第二章",
      "articleNo": "第十九条",
      "quote": "……",
      "sourceUrl": "https://example.test/law",
      "relevanceScore": 0.91
    }
  ],
  "degraded": false,
  "diagnosticCode": null
}
```

`sessionToken` is non-null only in the first response for a newly created
session, including a controlled terminal failure after preparation. This
prevents an external-service failure from leaving the client unable to reuse
the already-persisted session.

### 6.3 HTTP and terminal-state semantics

- `200 COMPLETED`: supported structured answer;
- `200 INSUFFICIENT`: no adequate evidence or no support for a core claim;
- `200 REFUSED`: out-of-scope, prohibited assistance, or safety refusal;
- `202 GENERATING`: an idempotent duplicate is already running;
- `400`: request validation failure;
- `401`: required session token is absent;
- `403`: session ID and token do not match;
- `502 FAILED`: provider JSON or structured protocol is invalid;
- `503 FAILED`: Embedding, Search, or Chat timeout, rate limit, or server
  unavailability;
- `500 FAILED`: final persistence or unclassified internal failure.

Failed responses expose only public IDs, fixed messages, and safe diagnostic
codes. They never expose provider bodies, vectors, credentials, internal URLs,
index names, SQL details, or exception causes.

## 7. Anonymous Session Isolation and Idempotency

- MVP sessions are anonymous and use `qa_session.account_id = NULL`.
- Ordinary-user accounts and account-bound sessions remain a V1.1 feature.
- `sessionId` is a public identifier, not an authorization credential.
- Existing-session requests require both `sessionId` and
  `X-QA-Session-Token`.
- The server hashes the presented token and compares hashes without logging
  either value.
- Closed or expired sessions reject new questions.
- Session creation uses a cryptographically strong token.
- `(session_id, client_request_id)` remains the database-backed idempotency
  boundary.
- A duplicate terminal request returns the persisted result.
- A duplicate `GENERATING` request returns `202` and does not call retrieval or
  Chat again.
- Sequence-number uniqueness conflicts receive a small bounded retry; retries
  never form an unbounded loop.

The existing anonymous global endpoints leak cross-session QA data once real
questions are stored. Global QA records and citation queries therefore move
behind the existing administrator authentication boundary under:

- `/api/admin/qa/records`;
- `/api/admin/qa/citations`.

An anonymous session-specific history endpoint is deferred to the frontend
milestone.

## 8. Retrieval and Evidence Context

`LegalRetrievalService` remains authoritative for:

- question Embedding and dimension validation;
- formal-index candidate search;
- `PUBLISHED` status;
- jurisdiction, effective-date, and score filters;
- version and normalized-quote deduplication;
- authority, score, and stable-ID ordering;
- top-K truncation;
- controlled Embedding/Search degradation.

Accepted hits are copied into immutable context blocks numbered `[1]`, `[2]`,
and so on. Each block contains bounded text and trusted metadata from the
retrieval result. The model never receives database credentials, vectors, or
unbounded document content.

An empty accepted-hit list is a valid `INSUFFICIENT` outcome and does not call
Chat. Retrieval infrastructure degradation is a `FAILED` outcome with a safe
diagnostic code; it is not misreported as insufficient legal evidence.

## 9. Structured Generation and Citation Whitelist

The model result contains:

```json
{
  "conclusionSummary": "……",
  "claims": [
    {
      "claimNo": 1,
      "claimType": "CONCLUSION",
      "claimText": "……",
      "citationNos": [1]
    }
  ],
  "actionSteps": [],
  "evidenceChecklist": [],
  "cautions": []
}
```

Rules:

- allowed claim types are `CONCLUSION`, `LEGAL_BASIS`, `PROCEDURE`, and `RISK`;
- every deterministic `CONCLUSION` and `LEGAL_BASIS` claim has at least one
  valid citation;
- citation numbers must exist in the current request's context map;
- duplicates within one claim are removed;
- configured list counts and string lengths are enforced;
- source title, label, location, URL, quote, score, chunk ID, and version ID are
  always copied from `RagRetrievalHit`, never trusted from model output;
- an unsupported core conclusion becomes `INSUFFICIENT`;
- invalid JSON, unknown evidence, or size violations become a fixed protocol
  failure.

The fixed legal disclaimer is application-owned and cannot be changed by the
model.

## 10. Persistence Mapping

On successful structured generation:

- `qa_message` stores the redacted question and an application-rendered
  ASSISTANT answer;
- `qa_answer` stores the public ID, terminal status, conclusion, action steps,
  evidence checklist, cautions, disclaimer, and citation coverage;
- `qa_answer_claim` stores validated claims;
- `qa_answer_citation` stores one trusted snapshot per claim and evidence hit;
- `ai_generation_run` stores the terminal status, prompt version, provider and
  model names, counts, latency, token usage, and a retrieval trace containing
  only IDs, ranks, and scores.

The complete provider response, complete prompt, context text, and vectors are
not persisted.

## 11. Fixture and Testing Strategy

### 11.1 Formal-index compatibility fixture

A reusable JDK `HttpServer` fixture:

1. receives the real formal-index initialization request;
2. verifies and retains the actual mapping;
3. accepts staged documents from the real ingestion gateway;
4. applies status transitions;
5. answers the real retrieval adapter's `_search` request from retained JSON.

Fixture data includes positive formal IDs and documents in `PUBLISHED`,
`INGESTING`, and `SUPERSEDED` states, plus jurisdiction, date, and score
variations. The end-to-end adapter test proves only `PUBLISHED` evidence reaches
the final retrieval result.

### 11.2 TDD coverage

Tests are written before each behavior and cover:

1. migration and entity mapping contracts;
2. token creation, hashing, mismatch, expiry, and closed-session isolation;
3. new sessions, existing sessions, idempotent replay, and bounded sequence
   conflict retries;
4. formal-index write-to-retrieval compatibility;
5. deterministic context numbering and quote limits;
6. valid JSON, malformed JSON, unknown evidence, duplicates, unsupported
   claims, and oversized output;
7. completion atomicity and rollback;
8. timeout, 429, 5xx, and provider protocol failures;
9. controller HTTP contracts;
10. administrator protection for global QA queries;
11. secret and sensitive-content absence from responses, logs, and exception
    chains;
12. the complete backend regression suite and packaging.

## 12. Acceptance Criteria

The backend milestone is accepted when:

1. the compatibility fixture proves the formal writer and retrieval adapter use
   the same mapping;
2. retrieval returns only `PUBLISHED` formal documents with positive chunk and
   version IDs;
3. `/api/qa/ask` returns a non-static structured result;
4. anonymous sessions require the correct token after creation;
5. idempotent retries do not duplicate messages, answers, or provider calls;
6. every returned citation belongs to that request's retrieval result;
7. insufficient evidence never produces invented legal citations;
8. session, two messages, generation run, answer, claims, and citations reach a
   consistent terminal state;
9. a persistence failure never returns success;
10. anonymous callers cannot enumerate global QA records or citations;
11. secrets, vectors, provider bodies, question text, and internal causes do not
    leak through logs or APIs;
12. focused tests, the complete backend suite, and backend packaging pass with
    fresh evidence.

Real MySQL, Elasticsearch, Embedding, and Chat integration remains explicitly
unverified until the later end-to-end milestone.
