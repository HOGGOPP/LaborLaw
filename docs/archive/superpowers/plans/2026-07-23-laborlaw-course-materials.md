# Labor Law Course Materials Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Create six project-specific Codex prompt lessons that continue development of the existing labor-contract legal assistant.

**Architecture:** Keep the original course materials read-only and create a parallel six-lesson curriculum under `D:\AI_project\course-materials-laborlaw`. Each lesson is a self-contained Markdown prompt with current-baseline checks, sequenced implementation tasks, explicit safety boundaries, fresh verification commands, and a handoff to the next lesson.

**Tech Stack:** Markdown, Java 17, Spring Boot 3.5.3, MyBatis-Plus, Flyway, MySQL 8, Elasticsearch, Vue 3, Vite, Vitest, Testcontainers, GitHub Actions

## Global Constraints

- Treat `D:\AI_project\course-materials` as read-only.
- Use `D:\AI_project\LaborLaw-import-wy-core` as the only current project baseline.
- Write all new course material beneath `D:\AI_project\course-materials-laborlaw`.
- Do not include real passwords, tokens, API keys, personal paths, or machine-specific configuration.
- Do not copy `.DS_Store`, generated artifacts, dependency directories, or unrelated repair-order resources.
- Use the current `ApiResponse`, package names, Vue structure, database design, and API naming.
- Do not reintroduce `eos_repair_order`, `kb_qa_log`, `kb_qa_reference`, repair equipment examples, or `group_code=G01`.
- Require every lesson executor to preserve user changes and avoid destructive Git commands.
- Require fresh tests and builds before claiming completion.

---

## File Map

- Create `D:\AI_project\course-materials-laborlaw\README.md`: curriculum purpose, order, prerequisites, and safe usage.
- Create `D:\AI_project\course-materials-laborlaw\lesson-01-baseline-security-flyway\prompt.md`: repository baseline, credential hygiene, and Flyway.
- Create `D:\AI_project\course-materials-laborlaw\lesson-02-rag-data-and-retrieval\prompt.md`: minimum QA persistence model and retrieval boundary.
- Create `D:\AI_project\course-materials-laborlaw\lesson-03-qa-ask-closed-loop\prompt.md`: real `/api/qa/ask` backend workflow.
- Create `D:\AI_project\course-materials-laborlaw\lesson-04-qa-frontend-history\prompt.md`: live consultation UI and history.
- Create `D:\AI_project\course-materials-laborlaw\lesson-05-legal-document-ingestion\prompt.md`: document ingestion and publishing workflow.
- Create `D:\AI_project\course-materials-laborlaw\lesson-06-auth-integration-ci\prompt.md`: identity isolation, integration tests, and CI.

### Task 1: Create curriculum shell and README

**Files:**
- Create: `D:\AI_project\course-materials-laborlaw\README.md`
- Create directories: the six lesson directories listed in the file map

**Interfaces:**
- Consumes: approved design at `docs/superpowers/specs/2026-07-23-laborlaw-course-materials-design.md`
- Produces: stable directory names used by Tasks 2–7

- [ ] **Step 1: Confirm the output path does not overlap the read-only source**

Run:

```powershell
$source = (Resolve-Path 'D:\AI_project\course-materials').Path
$target = 'D:\AI_project\course-materials-laborlaw'
if ($target.StartsWith($source + '\')) { throw 'Output overlaps source materials' }
```

Expected: command exits successfully without output.

- [ ] **Step 2: Create the six directories**

Create exactly the six directories in the file map. Do not copy the source tree.

- [ ] **Step 3: Write the curriculum README**

Include these sections:

```markdown
# 劳动合同法律助手后续开发课程

## 课程定位
## 使用前提
## 六课路线
## 推荐使用方式
## 安全边界
## 完成标准
```

The route must list all six lessons in order and state that later lessons assume earlier lessons have been implemented and freshly verified.

- [ ] **Step 4: Verify the shell**

Run:

```powershell
Get-ChildItem 'D:\AI_project\course-materials-laborlaw' -Directory |
  Sort-Object Name |
  Select-Object -ExpandProperty Name
```

Expected: exactly six `lesson-01` through `lesson-06` directory names.

### Task 2: Write Lesson 1 — baseline, security, and Flyway

**Files:**
- Create: `D:\AI_project\course-materials-laborlaw\lesson-01-baseline-security-flyway\prompt.md`

**Interfaces:**
- Consumes: current repository state, `backend/db/init.sql`, `backend/src/main/resources/db/init.sql`, `backend/pom.xml`, and `application.yml`
- Produces: a prompt whose implementation leaves a safe Flyway-managed minimum schema for Lesson 2

- [ ] **Step 1: Write the lesson framing**

Use these headings:

```markdown
# 第一课：项目基线、安全配置与 Flyway
## 当前项目基线
## 学习目标
## 开始前检查
## 使用方式
```

State that the repository already has backend/frontend scaffolding, knowledge administration, indexing, QA history, and 51 backend plus 22 frontend tests at the historical handoff, but all claims must be reverified.

- [ ] **Step 2: Write four executable prompt tasks**

Add fenced `text` prompts for:

1. Audit Git state, two SQL baselines, tracked configuration, and current entities without modifying user files.
2. Replace unsafe default credentials with environment variables and sanitized examples.
3. Add Flyway and create versioned migrations for the minimum current/RAG schema without using startup `DROP TABLE`.
4. Add migration validation tests and update run documentation.

Each prompt must specify exact likely files, non-goals, failure behavior, and reporting requirements.

- [ ] **Step 3: Add verification and handoff**

Require:

```powershell
cd D:\AI_project\LaborLaw-import-wy-core\backend
mvn test
mvn package -DskipTests
```

Also require a scan proving no real credential or generated artifact was added. End with “第二课输入” describing the migrated QA and knowledge tables.

- [ ] **Step 4: Check prohibited legacy terms**

Run:

```powershell
rg -n "维修工单|eos_repair_order|kb_qa_log|kb_qa_reference|group_code" `
  'D:\AI_project\course-materials-laborlaw\lesson-01-baseline-security-flyway\prompt.md'
```

Expected: no matches.

### Task 3: Write Lesson 2 — RAG data and retrieval

**Files:**
- Create: `D:\AI_project\course-materials-laborlaw\lesson-02-rag-data-and-retrieval\prompt.md`

**Interfaces:**
- Consumes: Flyway-managed tables from Lesson 1 and existing legal document/index services
- Produces: entities, mappers, internal retrieval/model contracts, and unit-tested service boundaries for Lesson 3

- [ ] **Step 1: Write the lesson framing and prerequisites**

Explain why this lesson uses `qa_session`, `qa_message`, `qa_answer`, `qa_answer_claim`, `qa_answer_citation`, and `ai_generation_run`, and why it does not add the final public ask endpoint.

- [ ] **Step 2: Write four executable prompt tasks**

Add fenced `text` prompts for:

1. Audit and complete the six entity/Mapper mappings against Flyway migrations.
2. Define immutable internal retrieval request/hit/result objects.
3. Implement a retrieval service over the existing Elasticsearch and embedding clients with score threshold, `topK`, and published-document filtering.
4. Define a chat-generation gateway and add Mock tests for no hit, weak hit, dimension mismatch, timeout, and malformed response.

Require Controller independence from Elasticsearch response JSON and model-provider DTOs.

- [ ] **Step 3: Add exact verification**

Require targeted tests for each new service followed by full `mvn test`. Completion checks must distinguish Mock verification from real external-service integration.

- [ ] **Step 4: Check lesson continuity**

Verify the final section names the exact services and objects Lesson 3 will consume and states that `/api/qa/ask` still does not exist at this milestone.

### Task 4: Write Lesson 3 — real QA closed loop

**Files:**
- Create: `D:\AI_project\course-materials-laborlaw\lesson-03-qa-ask-closed-loop\prompt.md`

**Interfaces:**
- Consumes: retrieval and chat-generation boundaries from Lesson 2
- Produces: `POST /api/qa/ask` with persisted question, structured answer, citations, and terminal status

- [ ] **Step 1: Define the API contract**

The lesson must require:

```text
POST /api/qa/ask
request: session_id?, client_request_id, question
response: session_id, answer_id, status, conclusion_summary,
          action_steps, evidence_checklist, cautions,
          disclaimer_text, citations
```

Require validation, idempotency using `client_request_id`, and no exposure of internal vectors or raw provider responses.

- [ ] **Step 2: Write five executable prompt tasks**

Add fenced `text` prompts for:

1. Add request/response DTOs and controller tests first.
2. Persist the user message plus generating placeholders in a short transaction.
3. Retrieve and filter evidence outside the database transaction.
4. Generate and validate structured model output, then persist claims and citation snapshots atomically.
5. Persist `COMPLETED`, `INSUFFICIENT`, `REFUSED`, or `FAILED` terminal state and support safe idempotent retry.

- [ ] **Step 3: Add legal safety requirements**

Require source-grounded claims, a fixed disclaimer, cautious handling of insufficient evidence, redaction before persistence, bounded logging, and no claim that the answer is formal legal advice.

- [ ] **Step 4: Add verification**

Require controller/service tests for success, no evidence, provider failure, malformed JSON, duplicate request, and citation persistence; then run full Maven tests.

### Task 5: Write Lesson 4 — consultation frontend and history

**Files:**
- Create: `D:\AI_project\course-materials-laborlaw\lesson-04-qa-frontend-history\prompt.md`

**Interfaces:**
- Consumes: `/api/qa/ask`, `/api/qa/records`, and citation query APIs
- Produces: real consultation experience with structured answer and history views

- [ ] **Step 1: Record the UI scope**

State that the existing `AiQaView.vue` is upgraded rather than replaced by a parallel page. Exclude SSE, Markdown HTML injection, contract review, and authentication changes.

- [ ] **Step 2: Write four executable prompt tasks**

Add fenced `text` prompts for:

1. Add a typed/structured frontend API module for asking questions.
2. Replace static consultation data with request lifecycle state and duplicate-submit prevention.
3. Render conclusion, steps, evidence checklist, cautions, disclaimer, and expandable citations.
4. Integrate QA history and citation detail without duplicating existing history components.

- [ ] **Step 3: Require accessible error states**

Cover backend unavailable, validation failure, insufficient evidence, empty citations, retry, stale response, and clearing pending work when starting a new conversation.

- [ ] **Step 4: Add verification**

Require focused Vitest tests, full `npm test`, and `npm run build`. State that API mocks validate UI behavior but do not prove backend/ES/model connectivity.

### Task 6: Write Lesson 5 — legal document ingestion

**Files:**
- Create: `D:\AI_project\course-materials-laborlaw\lesson-05-legal-document-ingestion\prompt.md`

**Interfaces:**
- Consumes: Flyway schema, knowledge administration, legal indexing, and frontend knowledge pages
- Produces: idempotent file-to-published-index workflow with observable job status

- [ ] **Step 1: Define the first supported file scope**

Select UTF-8 plain text and text-based PDF only. Require explicit rejection of scanned/image-only PDF until an OCR pipeline exists.

- [ ] **Step 2: Write five executable prompt tasks**

Add fenced `text` prompts for:

1. Add safe multipart upload with size/type checks and SHA-256 deduplication.
2. Persist file object, knowledge document, document version, and ingestion job.
3. Parse and normalize supported content with page/section provenance.
4. Chunk, embed, index, retry, and publish using explicit job/document states.
5. Add frontend upload, progress, retry, and failure-detail behavior.

- [ ] **Step 3: Add authority and version rules**

Require issuing authority, canonical source URL, jurisdiction, authority level, effective dates, version lineage, and published-only retrieval eligibility.

- [ ] **Step 4: Add verification**

Require parser/chunker tests, idempotency and retry tests, controller upload tests, frontend tests, full Maven tests, full npm tests, and production build.

### Task 7: Write Lesson 6 — identity, integration tests, and CI

**Files:**
- Create: `D:\AI_project\course-materials-laborlaw\lesson-06-auth-integration-ci\prompt.md`

**Interfaces:**
- Consumes: working QA and ingestion flows from Lessons 1–5
- Produces: minimally isolated users, stricter operations, reproducible integration tests, and CI

- [ ] **Step 1: Define security scope**

Require a minimal authenticated identity for QA ownership, preserve configurable admin accounts temporarily, and explicitly defer full production SSO and enterprise RBAC.

- [ ] **Step 2: Write five executable prompt tasks**

Add fenced `text` prompts for:

1. Add authentication and session ownership checks.
2. Enforce QA history/citation isolation and administrator authorization.
3. Move CORS to environment-specific allowlists and add privacy-safe logging/retention checks.
4. Add Testcontainers integration tests for MySQL migrations and Elasticsearch retrieval/indexing.
5. Add GitHub Actions for backend tests, frontend tests, production build, and repository hygiene scans.

- [ ] **Step 3: Add CI failure semantics**

Require CI to fail on migration errors, test failures, build failures, tracked secrets, or tracked dependency/build output. External paid model calls must remain mocked in default CI.

- [ ] **Step 4: Add final acceptance**

Require commands for Maven tests, npm tests, npm build, Git status, tracked artifact scan, and a concise report of remaining production gaps.

### Task 8: Cross-lesson audit

**Files:**
- Verify: `D:\AI_project\course-materials-laborlaw\README.md`
- Verify: all six `prompt.md` files

**Interfaces:**
- Consumes: Tasks 1–7 outputs
- Produces: a coherent and safe six-lesson package

- [ ] **Step 1: Verify all expected files exist**

Run:

```powershell
$root = 'D:\AI_project\course-materials-laborlaw'
$prompts = Get-ChildItem $root -Directory |
  Where-Object Name -match '^lesson-0[1-6]-' |
  ForEach-Object { Join-Path $_.FullName 'prompt.md' }
if ($prompts.Count -ne 6) { throw "Expected 6 prompts, found $($prompts.Count)" }
$prompts | ForEach-Object {
  if (-not (Test-Path $_)) { throw "Missing $_" }
}
```

Expected: command exits successfully.

- [ ] **Step 2: Scan for prohibited scenario residue and placeholders**

Run:

```powershell
rg -n "维修工单|eos_repair_order|kb_qa_log|kb_qa_reference|group_code|G01|TBD|TODO|填入真实|DB_PASSWORD:\S+" `
  'D:\AI_project\course-materials-laborlaw'
```

Expected: no matches.

- [ ] **Step 3: Verify required structure**

For every prompt, confirm the presence of learning goals, preflight checks, sequential tasks, safety boundaries, verification commands, completion checklist, and next-lesson handoff.

- [ ] **Step 4: Confirm source materials are unchanged**

Compare source prompt file hashes captured before execution with hashes after execution. Expected: all six SHA-256 hashes are identical.

- [ ] **Step 5: Report completion**

List the seven created Markdown files, summarize each lesson in one sentence, report audit results, and state that no project implementation code or original course material was modified.
