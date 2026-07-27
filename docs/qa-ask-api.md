# QA ask API

## Public request

`POST /api/qa/ask`

Send JSON with a client-generated idempotency key. `sessionId` is omitted for the first question and must be the 26-character public session id for later questions. For an existing session, send the session secret in `X-QA-Session-Token`.

```http
POST /api/qa/ask
Content-Type: application/json
X-QA-Session-Token: <required only when sessionId is supplied>

{
  "sessionId": "01K00000000000000000000000",
  "clientRequestId": "web-20260726-0001",
  "question": "劳动合同到期后继续工作应注意什么？",
  "jurisdictionCode": "CN",
  "asOfDate": "2026-07-26"
}
```

`clientRequestId` is required (1-64 characters), `question` is required (2-2000 characters), and the only supported jurisdiction is `CN`. `asOfDate` is optional.

A successful terminal response is HTTP 200. New sessions include `sessionToken`; keep it client-side and send it only in the request header, never in URLs or logs.

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "sessionId": "01K00000000000000000000000",
    "sessionToken": "<issued-once-for-this-session>",
    "answerId": "01K10000000000000000000000",
    "status": "COMPLETED",
    "answer": {
      "conclusionSummary": "...",
      "actionSteps": ["..."],
      "evidenceChecklist": ["..."],
      "cautions": ["..."],
      "disclaimer": "本回答仅供参考，不构成正式法律意见。"
    },
    "citations": [],
    "degraded": false,
    "diagnosticCode": null
  }
}
```

The disclaimer is fixed: `本回答仅供参考，不构成正式法律意见。` It is not a substitute for a lawyer, arbitration body, or court.

## Client timeout behavior

QA ask request timeout: 210 seconds. The frontend applies this only to
`POST /api/qa/ask` because retrieval and provider generation can legitimately
take longer than an ordinary API call. Default API request timeout remains 8 seconds
for health, history, knowledge, and administrator requests; changing the ask
timeout does not weaken those shorter failure bounds.

## Session token and retries

The server creates a session token only with a new session and returns that issued secret once in the public response. It stores only a hash. Later responses do not repeat it: use the original `sessionId` plus `X-QA-Session-Token`.

For an existing session, retry the same `clientRequestId` to retrieve the already created question/answer state. A `GENERATING` duplicate returns HTTP 202 and does not start another provider call. A terminal duplicate returns its stored terminal state. Do not retry a new-session request without the returned session id: that would create another session rather than identify an idempotent operation.
## Current session history

`GET /api/qa/sessions/{sessionId}/answers` returns only the current session's
answers. Send the issued secret in `X-QA-Session-Token`; a missing token returns
401 and an invalid, expired, inactive, or different valid-shaped token returns
403. The token is not a global account credential and must not appear in URLs,
logs, or persisted verification artifacts.

## States and HTTP status

| State or outcome | HTTP status | Notes |
| --- | ---: | --- |
| `COMPLETED`, `REFUSED`, `INSUFFICIENT` | 200 | Terminal public answers. |
| `GENERATING` | 202 | Existing idempotent request remains in progress. |
| invalid request | 400 | Validation or redaction leaves no usable question. |
| existing session without token | 401 | Add `X-QA-Session-Token`. |
| invalid, expired, or inactive session/token | 403 | Do not expose token details. |
| retrieval/chat availability failure | 503 | `FAILED`, with a safe diagnostic code. |
| provider protocol or answer structure failure | 502 | `FAILED`, with a safe diagnostic code. |
| QA persistence failure | 500 | `FAILED`, with a safe diagnostic code. |

Safe diagnostics include retrieval availability, chat availability/protocol, answer structure, stale generation, and QA persistence conditions. Provider bodies, credentials, raw vectors, raw tokens, and unredacted questions are not public error content.

## Administrator-only global queries

These global queries are under `/api/admin/**` and require `X-Admin-Token` for an account with `KNOWLEDGE_READ` (or a role that includes it):

- `GET /api/admin/qa/records` — optional `answer_status`, `topic_id`, `page_no`, and `page_size` filters.
- `GET /api/admin/qa/citations` — optional `claim_id`, `document_version_id`, `chunk_ref_id`, `page_no`, and `page_size` filters.

A missing configuration returns 503; missing credentials return 401; insufficient role returns 403. Do not use the public session token in place of the admin token.

## QA environment variables

The stable QA tuning variables are `RAG_QA_TOP_K`, `RAG_QA_MIN_SCORE`, `RAG_QA_MAX_QUOTE_CHARS`, `RAG_QA_MAX_CONTEXT_CHARS`, `RAG_QA_SESSION_DAYS`, `RAG_QA_SEQUENCE_RETRIES`, and `RAG_QA_STALE_AFTER`. Defaults and allowed bounds are enforced by the backend configuration.
For the credentialed local workflow, Zhipu uses
`https://open.bigmodel.cn/api/paas/v4`, chat model `glm-4.7`, embedding model
`embedding-3`, and structured-output mode `JSON_OBJECT`. The embedding request,
formal Elasticsearch `content_vector` mapping, imported vectors, and
query-time validation must all use 2048 dimensions.

## Verification boundary

The automated QA tests use mocks and fixtures to verify request handling, safe error boundaries, persistence mappings, and response contracts. Their success is **not** validation of a real MySQL database, Elasticsearch formal index, embedding provider, or chat provider. Run `.\scripts\verify-local-stack.ps1` after the credentialed local stack and import are ready. This loopback E2E is **not production validation** of production credentials, topology, security policy, capacity, monitoring, backups, or legal-content governance.