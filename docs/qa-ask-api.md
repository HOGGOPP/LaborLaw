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

## Milestone 1 agent contract (version 1)

Package A defines the wire format and Java interfaces. The current service still runs the original
retrieval and generation path. Later packages will implement routing, calculation, verification and
storage. During rollout, clients must handle a successful response without `agent_trace`.

Add `"supportsAgentTrace": true` to the request above to advertise support. This is a client
capability. Server enablement is separate and defaults to off. Only a JSON boolean `true` opts in.
Omission, `false` and `null` keep strict whole-answer behavior. Strings and numbers return HTTP 400.
Existing fields stay camelCase. A null trace is omitted entirely, including on history items.

| Situation | Public response |
| --- | --- |
| Legacy client | No trace or parameter cards. All core questions must be supported for `COMPLETED`. A replay of a partial result returns `INSUFFICIENT` without partial text or citations. |
| Opted in, some core questions supported | `COMPLETED` with `data.agent_trace.partial` set to `true`. Only supported conclusions appear in the answer. |
| No supported conclusion | `INSUFFICIENT`. An opted-in client may receive missing parameter descriptors with `partial` set to `false`. |
| Refusal or failure | Existing `REFUSED` and `FAILED` handling applies. |

There is no new terminal status. `GENERATING` remains an in-progress retry response.
The following excerpt from `data` shows an answered item and an item awaiting a parameter.
Citation 1 refers to the public `citationNo` in the accompanying `data.citations`.
Both ask and history require every trace citation number to occur in that answer's public citations.

```json
{
  "answerId": "01K10000000000000000000000",
  "status": "COMPLETED",
  "agent_trace": {
    "version": 1,
    "route": "AGENT",
    "partial": true,
    "steps": [
      {"type": "RETRIEVE", "item_id": "i1", "hit_count": 3, "elapsed_ms": 15},
      {"type": "TOOL", "item_id": "i2", "tool": "calc_double_wage", "elapsed_ms": 1}
    ],
    "items": [
      {"item_id": "i1", "status": "ANSWERED", "citation_nos": [1]},
      {"item_id": "i2", "status": "MISSING_PARAMS", "citation_nos": []}
    ],
    "missing_params": [
      {
        "item_id": "i2",
        "tool": "calc_double_wage",
        "key": "unpaid_months",
        "type": "integer",
        "label": "差额月数",
        "required": true,
        "format": "months",
        "constraints": {"min": 1, "max": 11}
      }
    ]
  }
}
```

Only the trace uses snake_case field names. Routes are `FAST_PATH` and `AGENT`. Step types are
`ROUTE`, `PLAN`, `RETRIEVE`, `TOOL`, `VERIFY`, `GENERATE` and `FALLBACK`. Step fields `item_id`,
`tool` and `hit_count` are omitted when inapplicable. Item statuses are `ANSWERED`, `INSUFFICIENT`,
`MISSING_PARAMS`, `REFUSED` and `FAILED`. Use empty arrays for absent steps, items, citations and
missing parameters. Ignore unsupported trace versions and disable their cards.

### Same-session continuation

Send a **new** `clientRequestId` for a recalculation, the same `sessionId` and the original
`X-QA-Session-Token` header. Copy the public 26-character `answerId` and the exact server-assigned
`item_id` to `parentAnswerId` and `itemId`. Keep parameter values out of `question`.

```json
{
  "sessionId": "01K00000000000000000000000",
  "clientRequestId": "web-20260726-0002",
  "question": "请按补充的月份重新计算。",
  "supportsAgentTrace": true,
  "continuation": {
    "parentAnswerId": "01K10000000000000000000000",
    "itemId": "i2",
    "params": {"unpaid_months": "3"}
  }
}
```

`continuation` requires opt-in and an existing session ID. Send a nonempty map keyed by the
card's exact `key` with nonblank string values of up to 64 characters. The server generates short
item IDs such as `i1` and `i2` matching `(?:i|q|item[-_]?)[1-9][0-9]{0,2}`. The service handling recalculation must verify session ownership of
the parent answer, the outstanding item and its allowed keys, types and ranges before invoking a
tool. Clients cannot select a tool or a rule via this map. A retry of the same recalculation uses
the same new idempotency key.

| Card key | Type and format | Optional metadata |
| --- | --- | --- |
| `monthly_wage` | `decimal`, `money` | `constraints` with min 0 and scale 2 |
| `unpaid_months` | `integer`, `months` | `constraints` with min 1 and max 11 |
| `service_months` | `integer`, `months` | `constraints` with min 0 |
| `start_date`, `end_date`, `event_date` | `date`, `yyyy-MM-dd` | Omitted |
| `applicant` | `enum`, `single` | `"options": ["EMPLOYER", "INDIVIDUAL"]` |

**Privacy boundary.** `continuation.params` is request-scoped. Never put raw wages, account or
identity information, user text, tool values, prompts, provider output or internal IDs into
`agent_trace`. Do not log the request or store its parameters in history. Only retain the typed
public projection with server-defined labels, constraints and options. History is display-only by
default, even when a saved trace describes missing parameters. History does not return
`continuation`, `sessionToken`, `chunkRefId` or `documentVersionId`.

### Backend integration

All interfaces below live in `com.laborlaw.ragkbdemo.agent.api`. Share one
`RequestBudget.start(properties.getTotalBudget())` across calls, parallel tasks and fallback.
Use `cap(Duration)` for per-operation timeouts and skip a millisecond-based call at zero.

| Method | Result |
| --- | --- |
| `AgentRouter.route(String redactedQuestion, RequestBudget budget)` | `AgentTrace.Route` |
| `Planner.plan(String redactedQuestion, RequestBudget budget)` | `AgentPlan` |
| `PlanExecutor.execute(AgentPlan plan, QaAskPreparation preparation, String jurisdictionCode, LocalDate asOfDate, RequestBudget budget)` | `AgentOutcome` |
| `ToolRegistry.invoke(ToolInvocation invocation, RequestBudget budget)` | `ToolRegistry.ToolResult` |
| `ItemVerifier.verify(AgentPlan.Item item, EvidenceContext evidence, StructuredLegalAnswer candidate, ToolRegistry.ToolResult toolResult, RequestBudget budget)` | `AgentOutcome.ItemResult` |

Old constructors default to `false` and `null`. When integrating the service, pass
`command.supportsAgentTrace()` and `command.continuation()` into the extended preparation after
authorization. Keep raw command text away from the planner. Plan items have unique IDs and list
dependencies that occur earlier in the plan. A null tool rule indicates retrieval only.
`AgentOutcome.Completion` holds the verified answer, trusted evidence, generation response and
elapsed time for the existing completion transaction. Keep the full outcome internal. Only
`agentTrace` is eligible for trace storage.

| Tool | Allowed `ToolRegistry.Rule` identifiers |
| --- | --- |
| `calc_double_wage` | `ART_82_DIFFERENCE_1_TO_11_MONTHS` |
| `calc_severance` | `ART_47_N`, `N_PLUS_ONE`, `ART_87_2N` |
| `calc_deadline` | `INJURY_EMPLOYER_30_DAYS`, `INJURY_INDIVIDUAL_ONE_YEAR`, `LABOR_ARBITRATION_ONE_YEAR` |

Version 1 reserves only these national rule identifiers. No automatic regional annual base lookup
or holiday adjustment is included.

## Client timeout behavior

QA ask request timeout: 240 seconds. The frontend applies this only to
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

The `rag.agent` settings below are also allowlisted in `Invoke-WithBackendEnvironment`.
The long-query BM25 settings are candidates for later integration. Package A leaves the existing
search gateway unchanged.

| Setting under `rag.agent` | Environment variable | Default | Bounds or meaning |
| --- | --- | --- | --- |
| `enabled` | `RAG_AGENT_ENABLED` | `false` | Server gate |
| `total-budget` | `RAG_AGENT_TOTAL_BUDGET` | `220s` | Positive and below 240s |
| `max-retrieval-steps` | `RAG_AGENT_MAX_RETRIEVAL_STEPS` | `3` | 1–3 per request |
| `max-concurrency` | `RAG_AGENT_MAX_CONCURRENCY` | `2` | 1–2 per request |
| `bm25-long-query-enabled` | `RAG_AGENT_BM25_LONG_QUERY_ENABLED` | `false` | Candidate gate |
| `bm25-long-query-threshold` | `RAG_AGENT_BM25_LONG_QUERY_THRESHOLD` | `80` | 1–2000 characters |
| `bm25-long-query-min-match-percent` | `RAG_AGENT_BM25_LONG_QUERY_MIN_MATCH_PERCENT` | `30` | 1–100 for `minimum_should_match` |

The stable QA tuning variables are `RAG_QA_TOP_K`, `RAG_QA_MIN_SCORE`, `RAG_QA_MAX_QUOTE_CHARS`, `RAG_QA_MAX_CONTEXT_CHARS`, `RAG_QA_SESSION_DAYS`, `RAG_QA_SEQUENCE_RETRIES`, and `RAG_QA_STALE_AFTER`. Defaults and allowed bounds are enforced by the backend configuration.
For the credentialed local workflow, Zhipu uses
`https://open.bigmodel.cn/api/paas/v4`, chat model `glm-4.7`, embedding model
`embedding-3`, and structured-output mode `JSON_OBJECT`. The embedding request,
formal Elasticsearch `content_vector` mapping, imported vectors, and
query-time validation must all use 2048 dimensions.

## Verification boundary

The automated QA tests use mocks and fixtures to verify request handling, safe error boundaries, persistence mappings, and response contracts. Their success is **not** validation of a real MySQL database, Elasticsearch formal index, embedding provider, or chat provider. Run `.\scripts\verify-local-stack.ps1` after the credentialed local stack and import are ready. This loopback E2E is **not production validation** of production credentials, topology, security policy, capacity, monitoring, backups, or legal-content governance.
