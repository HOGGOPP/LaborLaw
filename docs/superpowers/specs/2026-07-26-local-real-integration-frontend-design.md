# Local Real-Service Integration and Frontend Design

**Date:** 2026-07-26
**Status:** User-approved design
**Branch:** `codex/qa-ask-mvp`

## 1. Goal

Turn the existing backend QA MVP and demonstration frontend into a repeatable
local real-service workflow. The delivered workflow must:

- run project-local MySQL 8 and Elasticsearch without a system-wide install;
- use Zhipu AI `glm-4.7` for chat and `embedding-3` for embeddings;
- import all eight JSON legal datasets under `request/data`;
- submit real questions through `POST /api/qa/ask`;
- preserve anonymous session credentials in `sessionStorage`;
- expose only the current anonymous session's history to the public frontend;
- connect the existing legal-source and knowledge-management pages to real data;
- keep contract review and feedback processing outside this phase.

The result remains a legal information and consultation aid, not legal advice.

## 2. Confirmed Decisions

| Decision | Selection |
| --- | --- |
| Runtime topology | Local MySQL + local Elasticsearch + cloud Zhipu API |
| Chat model | `glm-4.7` |
| Embedding model | `embedding-3` |
| Embedding dimension | 2048 |
| Secret handling | Git-ignored `.local/dev.env.ps1` filled by the user |
| Initial knowledge corpus | All eight JSON files in `request/data` |
| Browser session storage | `sessionStorage` |
| Public history scope | Current anonymous session only |
| Local dependency installation | Portable archives under `.local/` |
| Out of scope | Contract review and feedback processing |

## 3. Architecture

```text
Vue frontend
  |- real QA ask flow
  |- current-session history
  |- public legal-source queries
  `- administrator knowledge management
             |
Spring Boot backend
  |- QA orchestration and trusted citations
  |- Zhipu-compatible structured output mode
  |- session-scoped history query
  `- controlled local knowledge import
             |
  |- MySQL 8: metadata, sessions, answers, claims, citations
  |- Elasticsearch: searchable 2048-dimensional legal chunks
  `- Zhipu API: glm-4.7 and embedding-3
```

No Docker dependency or additional application tier is introduced.

Machine-local state lives only in ignored paths:

- `.local/mysql/`
- `.local/elasticsearch/`
- `.local/dev.env.ps1`
- `.local/logs/`
- `.local/run/`

Committed files may include templates and automation, but never credentials,
runtime data, downloaded archives, logs, or PID files.

## 4. Local Runtime Automation

Provide focused PowerShell entry points with one responsibility each:

1. `setup-local-deps` downloads pinned MySQL 8 and Elasticsearch archives from
   their official distributions, verifies the download, and extracts them
   beneath `.local/`.
2. `start-local-stack` loads `.local/dev.env.ps1`, starts MySQL and
   Elasticsearch on loopback interfaces, waits on readiness conditions, then
   starts the backend and frontend.
3. `import-local-knowledge` runs the controlled eight-file import.
4. `verify-local-stack` checks migrations, Elasticsearch mapping and document
   count, Zhipu connectivity, public knowledge queries, real QA, and
   current-session history.
5. `stop-local-stack` stops only processes whose verified PID metadata belongs
   to this project.

The scripts must be safe to rerun. They must resolve and validate project-local
paths before any cleanup or process termination. Startup failures identify the
failed component and its log file without exposing secrets.

MySQL uses a project-specific application account with a non-empty local
password. The backend runs Flyway V1 through V6 against an empty
`legal_contract_assistant` database. Elasticsearch runs as a local single node
bound to `127.0.0.1`.

## 5. Zhipu Compatibility

Use the OpenAI-compatible base URL:

```text
https://open.bigmodel.cn/api/paas/v4
```

The same user-provided API key can authenticate:

- `POST /chat/completions` with model `glm-4.7`;
- `POST /embeddings` with model `embedding-3`.

Zhipu documents `response_format={"type":"json_object"}` rather than the
OpenAI `json_schema` request mode currently emitted by the backend. The chat
gateway therefore gains a configurable structured-output mode:

- retain `json_schema` for providers that support it;
- use `json_object` for Zhipu;
- include the complete response schema and explicit JSON-only instruction in
  the system message when using `json_object`;
- always run the returned content through the existing strict parser, trusted
  citation resolver, and completion-boundary grounding validation.

Provider configuration must be generic rather than a hostname check. No code
path may infer behavior by inspecting `open.bigmodel.cn`.

Embedding requests use `embedding-3` at 2048 dimensions. The same configured
dimension is used for index creation, document ingestion, and query-time
validation. A dimension mismatch fails safely before Elasticsearch search.

## 6. Knowledge Import

The controlled importer accepts exactly the eight repository datasets:

- `LaborContractLaw.json`
- `LaborLaw.json`
- `LawonMediationandArbitrationofLaborDisputes.json`
- `Regulation.json`
- `RegulationsonWorkInjuryInsurance.json`
- `TheSocialInsuranceLaw.json`
- `explanation1.json`
- `explanation2.json`

It is a local command, not an HTTP endpoint that accepts arbitrary server file
paths.

The importer owns a committed manifest for these fixed files. The manifest
provides each document's stable key, title, type, jurisdiction, authority,
effective status, and source label; the JSON files provide article content.

For each file the importer:

1. resolves the path beneath `request/data` and rejects path escape;
2. validates the expected JSON shape and required legal-source metadata;
3. calculates SHA-256;
4. maps the dataset to a stable document key;
5. skips an already successful import with the same hash;
6. creates a new knowledge-document version when the hash changes;
7. creates normalized chunk references;
8. calls `embedding-3` and writes the formal Elasticsearch mapping;
9. activates the new version only after all required writes succeed.

The importer must not make a partial version publicly retrievable. Failed
imports remain diagnosable and retryable. Repeated runs must not duplicate the
same document version or Elasticsearch chunks.

## 7. Real QA Frontend

Replace the hard-coded consultation answer and source cards with a dedicated QA
API module and explicit UI state machine:

```text
idle -> submitting -> generating -> terminal
                            |-> retryable failure
terminal = completed | insufficient | refused | failed
```

Request behavior:

1. create a `clientRequestId` with `crypto.randomUUID()`;
2. omit `sessionId` on the first question;
3. save the issued `sessionId` and one-time `sessionToken` in
   `sessionStorage`;
4. send both the existing `sessionId` and `X-QA-Session-Token` on later
   questions;
5. poll a `GENERATING` response by repeating the same request with the same
   `clientRequestId`;
6. cap polling by elapsed time and expose a manual retry that preserves the
   idempotency key.

The page renders only backend-provided content:

- conclusion summary;
- action steps;
- evidence checklist;
- cautions;
- fixed disclaimer;
- trusted citation cards.

`COMPLETED`, `INSUFFICIENT`, `REFUSED`, and `FAILED` have distinct visible
states. "Continue" reuses the current session. "New session" clears only the
QA session entries from `sessionStorage`.

Contract review and feedback pages retain explicit demonstration or
not-connected states. They must not present static content as a real model
result.

## 8. Current-Session History

Add a session-scoped public endpoint:

```http
GET /api/qa/sessions/{sessionId}/answers?page_no=1&page_size=10
X-QA-Session-Token: <session token>
```

The endpoint:

- reuses the existing session ID and token validation rules;
- returns only answers owned by the validated session;
- orders results by session sequence descending;
- returns question, answer status, structured answer, safe diagnostic state,
  and trusted citations;
- returns 401 when the required token is absent;
- returns 403 for invalid, expired, inactive, or mismatched credentials;
- does not accept an administrator token as a session credential.

The ordinary "QA history" page uses only this endpoint. With no active browser
session it shows an empty state and a link back to consultation.

Existing `/api/admin/qa/records` and `/api/admin/qa/citations` remain available
for administrator audit but are not called by the ordinary history page. The
obsolete frontend calls to `/api/qa/records` and `/api/qa/citations` are
removed.

## 9. Knowledge Pages

The existing public legal-source page continues to use:

- `GET /api/knowledge/documents`
- `GET /api/knowledge/chunk-refs`

The knowledge-management page continues to use authenticated
`/api/admin/knowledge/**` operations and `X-Admin-Token`. It displays real
empty, loading, success, and error states. Administrator credentials remain
separate from QA session credentials.

This phase does not add a browser-facing arbitrary file upload or a new public
ingestion endpoint.

## 10. Security and Failure Handling

- `ZAI_API_KEY` is loaded only into backend-related processes.
- The frontend never calls Zhipu directly.
- API keys, administrator tokens, session tokens, raw vectors, provider bodies,
  and unredacted questions are excluded from logs.
- MySQL does not use an empty-password root account for the application.
- Elasticsearch listens only on loopback.
- Session and administrator credentials are never interchangeable.
- Zhipu authentication, rate-limit, timeout, unavailable, and protocol
  failures map to the existing safe diagnostic model.
- Invalid provider JSON remains a 502 protocol/structure failure.
- No trusted retrieval evidence produces `INSUFFICIENT` without a Chat call.
- An expired or rejected session causes the frontend to clear its stored
  session credentials and request a new session.
- Import failures cannot publish incomplete knowledge versions.

## 11. Testing

### Backend automation

- Zhipu `json_object` request contract and schema-in-prompt tests;
- existing OpenAI `json_schema` mode regression tests;
- `embedding-3` 2048-dimension request and mismatch tests;
- import validation, path containment, hashing, idempotency, version activation,
  and partial-failure tests;
- current-session history authorization, isolation, pagination, ordering, and
  citation tests;
- existing QA, security, migration, and retrieval suites.

### Frontend automation

- first question and issued-session persistence;
- follow-up header propagation;
- same-request polling for HTTP 202;
- terminal-state rendering;
- trusted citation rendering;
- session reset and invalid-token cleanup;
- current-session history and no-session empty state;
- knowledge and administrator request regression tests.

### Real local verification

The final run must prove:

1. MySQL starts and Flyway reports successful V1 through V6;
2. all eight datasets import once and a rerun is idempotent;
3. the formal Elasticsearch index has the expected 2048-dimensional mapping
   and searchable documents;
4. Zhipu Chat and Embedding connectivity succeeds;
5. a real labor-law question returns a terminal grounded result;
6. a completed answer contains trusted citations;
7. the answer reappears in the same browser session's history;
8. another or invalid session cannot read it;
9. backend tests, frontend tests, frontend build, backend package, and Git
   whitespace checks pass.

## 12. Scope Boundary

This phase includes local infrastructure automation, Zhipu compatibility,
initial knowledge ingestion, real consultation, current-session history, public
legal sources, and administrator knowledge management.

It excludes:

- production deployment or production credential management;
- Docker packaging;
- multi-user authentication;
- cross-device anonymous-session restoration;
- contract review;
- feedback processing;
- a general-purpose browser upload pipeline;
- claims that one local E2E run validates production reliability or legal
  correctness.
