# Legacy Knowledge Ingestion Design

## 1. Purpose

Build the next backend milestone before `/api/qa/ask`: promote an existing
`legal_document` into the formal knowledge model and write Elasticsearch
documents that contain trustworthy `kb_chunk_ref.id` and
`kb_document_version.id` values.

The flow is non-destructive. It leaves `legal_document`, `legal_chunk`, and the
legacy `legal_chunk_index_g5` index unchanged. It is an internal development
baseline, not a claim of production readiness or verified connectivity to real
MySQL, Elasticsearch, Embedding, or Chat services.

## 2. Scope

### Included

- A Flyway V4 bridge table from one legacy document to one formal
  `kb_document`.
- Formal mappings for document versions, ingestion jobs, and legacy links.
- A synchronous, idempotent promotion service with separate database and
  external-system phases.
- A protected administrator POST endpoint and a protected job-status GET
  endpoint.
- A new formal Elasticsearch index configuration.
- Elasticsearch staging, activation, compensation, and deterministic retry.
- Local contract, service, HTTP-adapter, controller, regression, packaging,
  and frontend verification.
- Updated handoff documentation with exact results and remaining limits.

### Excluded

- `POST /api/qa/ask`.
- Frontend feature changes.
- PDF or Word upload, object storage, and parsing.
- An asynchronous queue, scheduler, or worker.
- Destructive migration of legacy tables or legacy Elasticsearch data.
- A general authentication, QA isolation, or production-hardening redesign.
- Claims of real external connectivity.

## 3. Chosen Approach

Use a separate synchronous promotion flow rather than extending
`LegalDocumentIndexService`. This keeps legacy behavior stable and provides a
clean boundary that can later be invoked by an asynchronous worker.

The alternatives were rejected for this milestone:

- Dual-writing from `LegalDocumentIndexService` would couple formal state to a
  service that already mixes legacy document and indexing statuses.
- Building a queue and worker now would add locking, scheduling, recovery, and
  operational scope before the formal document contract is proven.

## 4. Public API

Both endpoints live below `/api/admin/**` and are protected by the existing
administrator token and audit interceptors.

### Start or retry an import

`POST /api/admin/knowledge/imports/legacy/{legacyDocumentId}`

The endpoint is idempotent. It creates a new import, returns an existing
successful or running import, or retries an existing failed import.

### Inspect an import

`GET /api/admin/knowledge/imports/{jobKey}`

Both success responses use the existing `ApiResponse` envelope. The response
data contains:

- `job_key`
- `legacy_document_id`
- `document_id`
- `document_version_id`
- `status`
- `attempt_no`
- `chunks_total`
- `chunks_indexed`
- `error_code`
- `created_at`
- `started_at`
- `finished_at`

HTTP behavior:

- `200`: created, completed, running, retried, or idempotently reused.
- `400`: blank content, disabled legacy document, or an unapproved effective
  status.
- `401` or `403`: existing administrator authentication failure.
- `404`: legacy document or ingestion job does not exist.
- `503`: Embedding or Elasticsearch is temporarily unavailable after the job
  has been safely marked `FAILED`. A dedicated ingestion exception handler
  returns the safe failed-job projection in `ApiResponse.data`, including the
  `job_key`, so the caller can use the status endpoint.
- `500`: unexpected database or server failure through the existing safe
  global handler.

## 5. Database Model

Flyway migration `V4__legacy_knowledge_ingestion_bridge.sql` creates
`kb_legacy_import_link`:

- `id BIGINT UNSIGNED AUTO_INCREMENT`
- `legacy_document_id BIGINT UNSIGNED NOT NULL`
- `document_id BIGINT UNSIGNED NOT NULL`
- `created_at DATETIME(3) NOT NULL`
- `updated_at DATETIME(3) NOT NULL`
- primary key on `id`
- unique key on `legacy_document_id`
- unique key on `document_id`
- foreign key to `legal_document(id)` with `ON DELETE RESTRICT`
- foreign key to `kb_document(id)` with `ON DELETE CASCADE`

The bridge establishes identity without guessing from a title or URL and keeps
legacy provenance out of the formal document columns.

Add MyBatis-Plus entities and mappers for:

- `KbLegacyImportLink`
- `KbDocumentVersion`
- `KbIngestionJob`

Reuse the existing `KnowledgeDocument`, `KbChunkRef`, and their mappers.

## 6. Mapping Rules

A legacy record is eligible only when:

- it exists;
- `raw_text` is nonblank;
- its legacy `status` is not `disabled`;
- normalized `effective_status` is one of `EFFECTIVE`, `ACTIVE`, `有效`, or
  `现行有效`.

Normalization trims whitespace and compares Latin values without case
sensitivity. Empty and unknown effective statuses are rejected.

Formal document defaults:

- `title`: legacy `source_title`, which must be nonblank.
- `document_type`: normalized legacy `doc_type`. `LAW` maps to `LAW`,
  `JUDICIAL_INTERPRETATION` maps to `JUDICIAL_INTERPRETATION`, `POLICY` maps
  to `POLICY`, and the legacy-only `LOCAL_LAW` and `REGULATION` values map to
  formal `LAW`. A blank value defaults to `LAW`; any other value is rejected.
- `canonical_source_url`: legacy `source_url`.
- `jurisdiction_code`: `CN`.
- `scope_text`: normalized legacy topic tags.
- `authority_level`: the existing legal-type authority mapping.
- initial `status`: `DRAFT`.

Formal version defaults:

- `version_no`: `legacy-` plus the first 12 hexadecimal characters of the
  UTF-8 content SHA-256.
- `content_sha256`: the complete 64-character hash.
- `source_url`: legacy source URL.
- `language_code`: `zh-CN`.
- initial `validity_status`: `PENDING`.
- initial `review_status`: `PENDING`.

The existing 26-character public-ID generation behavior is extracted into a
shared generator without changing its output contract. It supplies
`kb_document.public_id` and `kb_ingestion_job.job_key`.

On complete success:

- ingestion job becomes `SUCCEEDED`;
- version becomes `EFFECTIVE` and `APPROVED`;
- document becomes `PUBLISHED`;
- `kb_document.current_version_id` becomes the new version ID;
- chunk references from the previously current version become `SUPERSEDED`.

## 7. Idempotency and Concurrency

Identity and keys are deterministic:

- bridge: one legacy document to one formal document;
- version: unique `(document_id, content_sha256)` through the existing schema;
- job idempotency key:
  `legacy-import:{legacyDocumentId}:{fullContentSha256}`;
- chunk key: `c{chunkNo}:{first12ChunkSha256}`; uniqueness is already scoped by
  `document_version_id`;
- Elasticsearch document ID:
  `kb-v{documentVersionId}-c{chunkNo}-{first12ChunkSha256}`.

The ES ID does not depend on the auto-incremented chunk-reference ID because
`kb_chunk_ref.es_document_id` is non-null at insert time. The persisted positive
chunk-reference ID is added to the ES payload after the insert.

Behavior:

- A repeated request with unchanged content and a `SUCCEEDED` job returns the
  existing result.
- A repeated request with an active `RUNNING` job returns its current status
  and does not start another execution.
- A repeated request with a `FAILED` job increments `attempt_no`, clears safe
  error fields, and reuses the same version and chunk references.
- Changed content creates a new version beneath the bridged formal document.
- Unique-key races are recovered by rolling back the losing preparation
  transaction, re-reading the winning rows, and returning their state rather
  than exposing a server error.

This synchronous milestone has no worker lease. A process crash can leave a job
`RUNNING`; operational recovery of a stale running job remains a documented
limitation for the later asynchronous-worker milestone.

## 8. Component Boundaries

### `LegacyKnowledgeIngestionController`

Owns the two administrator routes, path validation, and `ApiResponse` mapping.
It contains no persistence or Elasticsearch logic.

### `LegacyKnowledgeIngestionService`

Orchestrates eligibility validation, preparation, chunking, Embedding, staging,
activation, compensation, finalization, and safe failure recording. It is not
annotated as one long database transaction.

It validates and deterministically splits the legacy text before preparation.
The resulting chunk descriptors contain sequence, section metadata, content,
and hashes but no database IDs. The preparation transaction then creates or
reuses the formal version and job before inserting chunk references with the
now-known version ID and deterministic ES document IDs. Embeddings are computed
only after this transaction commits.

### `LegacyIngestionPersistenceService`

Owns short transactional operations:

- prepare or reuse the bridge, document, version, job, and chunk references;
- mark a retry `RUNNING`;
- finalize a successful version and supersede the old version's chunks;
- mark a failed job with a safe error code and message;
- load a job-status projection.

Keeping this service separate ensures Spring transaction proxies commit the
database preparation phase before external HTTP calls begin.

### `KnowledgeIndexGateway`

A provider-neutral interface for the formal index:

- initialize the configured formal index;
- stage deterministic documents as `INGESTING`;
- activate one job's deterministic documents as `PUBLISHED`;
- supersede the previous version's documents as `SUPERSEDED`;
- restore previous documents to `PUBLISHED` during compensation;
- compensate by deleting the new job's documents.

The Elasticsearch adapter uses JDK `HttpClient`, Jackson, fixed timeouts, safe
diagnostic codes, and no sensitive logging.

### Existing dependencies

- Reuse `EsIndexService.splitLegalDocument` for this milestone's deterministic
  legal-text chunking.
- Reuse the existing `EmbeddingGateway` for vector generation and dimension
  enforcement.
- Keep `LegalDocumentIndexService` and the legacy index unchanged.

## 9. Elasticsearch Contract

Add a formal index setting:

`RAG_AI_KNOWLEDGE_INDEX=legal_knowledge_index_v1`

The setting is distinct from `EsIndexService.DEFAULT_INDEX_NAME`. The retrieval
adapter reads the formal setting; legacy initialization and indexing continue
to use `legal_chunk_index_g5`.

Every formal document contains:

- `chunk_ref_id`
- `document_version_id`
- `ingestion_job_id`
- `document_status`
- `jurisdiction_code`
- `source_title`
- `source_label`
- `section`
- `article_no`
- `source_url`
- `content`
- `content_vector`
- `authority_level`
- `effective_from`
- `effective_to`

`source_label` uses a nonblank legacy group code when available and otherwise
the fixed value `legacy-import`. Missing legacy dates remain null.

The service first computes every chunk and embedding in memory. If any
embedding fails, it writes no Elasticsearch documents. It then stages all
documents with `document_status=INGESTING`. Retrieval accepts only
`PUBLISHED`.

After all stage writes succeed, activation changes the complete new set to
`PUBLISHED`. The previous current version's deterministic documents are then
changed to `SUPERSEDED` before database finalization. If staging, activation,
or supersession fails, compensation deletes every new document and restores
every previous document to `PUBLISHED` before the database job becomes
`FAILED`. If database finalization fails after those ES transitions, the
orchestrator attempts the same compensation before surfacing a safe server
failure. When the database itself is unavailable, a job may remain `RUNNING`;
the next operator retry must reconcile both new and previous deterministic ES
IDs before executing again. A retry reconstructs and overwrites the same IDs.

MySQL and Elasticsearch do not share a transaction. This design provides
idempotent retry and compensation, not strict distributed atomicity. The
absence of `/api/qa/ask` in this milestone further limits exposure while the
contract is being established.

## 10. Errors and Security

Persist and expose only fixed safe codes:

- `INGESTION_CONFIGURATION_ERROR`
- `INGESTION_EMBEDDING_UNAVAILABLE`
- `INGESTION_SEARCH_UNAVAILABLE`
- `INGESTION_SEARCH_PROTOCOL_ERROR`
- `INGESTION_COMPENSATION_INCOMPLETE`

`LegacyKnowledgeIngestionException` carries only a safe diagnostic code,
HTTP status, and failed-job projection. Its controller advice serializes that
projection for `503` responses without attaching the sensitive lower-level
exception.

Safe error messages must not include:

- legacy content or chunk text;
- vectors;
- question or prompt text;
- Authorization headers, usernames, passwords, or API keys;
- Elasticsearch, Embedding, or provider response bodies;
- raw parser or Jackson exception messages.

Logs may contain job key, numeric IDs, counts, elapsed time, state transitions,
and safe diagnostic codes. Bottom-level HTTP or parsing exceptions must not be
attached when their messages may echo request or response content.

## 11. Testing Strategy

### Migration contract

Verify the V4 table name, columns, unique keys, foreign keys, and delete rules.
The current machine has no available Docker daemon, so this milestone does not
claim a real MySQL/Testcontainers migration execution.

### Persistence and orchestration

Test:

- first import;
- unchanged-content idempotency;
- changed-content new version;
- unique-key race recovery;
- running-job reuse;
- failed-job retry and attempt increment;
- old chunk supersession only after success;
- database preparation rollback;
- safe job failure recording.

### Local HTTP adapter

Use JDK `HttpServer` to verify:

- the formal index path and mapping;
- all required payload fields;
- deterministic document IDs;
- `INGESTING` staging, new-version `PUBLISHED` activation, previous-version
  `SUPERSEDED`, and compensation restoration to `PUBLISHED`;
- authentication without credential leakage;
- timeout, authentication, HTTP, malformed-response, partial-item, and
  compensation failures;
- safe exception chains.

### Controller

Verify:

- administrator authentication and authorization;
- POST and GET response structure;
- idempotent and running responses;
- `400`, `404`, and `503` behavior;
- audit participation;
- absence of sensitive response content.

### Regression and handoff

Run focused tests, the complete backend suite, backend packaging, the existing
22 frontend tests, and the frontend production build. Confirm no frontend
source changes and no `/api/qa/ask` endpoint. Update
`docs/next-conversation-prompt.md` with exact fresh counts and all remaining
real-integration limits.

## 12. Acceptance Criteria

The milestone is accepted when local tests prove that:

1. An eligible legacy document produces one formal document, one formal
   version, one ingestion job, and stable formal chunk references.
2. Formal Elasticsearch payloads contain real positive `chunk_ref_id` and
   `document_version_id` values from those persisted rows.
3. The retrieval adapter reads the new formal index and never falls back to
   legacy identifiers.
4. Unchanged imports are idempotent, changed content creates a new version, and
   failed imports can be retried without duplicate rows or ES documents.
5. A version becomes published only after complete activation and old-version
   supersession; failures restore the previous searchable version and leave the
   new version observable but non-published.
6. No new QA endpoint or frontend feature is added.
7. Tests, packaging, and builds pass with exact results recorded in the
   handoff.
