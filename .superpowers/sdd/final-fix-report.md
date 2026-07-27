# Final fix report

Date: 2026-07-27
Branch: `codex/qa-ask-mvp`

## Outcome

The final review wave is complete. All seven actionable diff-review findings were fixed, the full automated suites passed, a newly built backend was exercised against the real local stack with `embedding-3` and `glm-4.7`, and all four project-local processes were stopped cleanly.

Code commits:

- `ed32f5b` — `fix: harden local stack and vector validation`
- `bbd7d6a` — `feat: expose local contract review demo`

## Finding disposition

| Finding | Disposition and evidence |
| --- | --- |
| Native process-handle TOCTOU | Fixed. `Get-ProcessIdentity` eagerly acquires and retains `SafeProcessHandle`; shutdown validates and uses the retained `Process`/handle pair. Normal checks, PID writes, mismatches, and stop paths now dispose the identity deterministically. Windows PowerShell 5.1 confirmed `Microsoft.Win32.SafeHandles.SafeProcessHandle` with a valid open handle. Contract fake kill/wait/dispose semantics pass, and two real four-process stop sequences completed. |
| Spring/JVM override bypass | Fixed. Backend launch uses an exact environment scope, scrubs inherited `SPRING_*`, `SERVER_*`, `JAVA_TOOL_OPTIONS`, `_JAVA_OPTIONS`, `JDK_JAVA_OPTIONS`, and related application namespaces, restores the caller exactly, and forwards only approved backend variables. Loopback/database/Flyway/index/model invariants are pinned as non-secret command-line properties; database passwords remain child-only environment values. Semantic override-isolation tests pass. |
| Verify-script MySQL environment leakage | Fixed. Every MySQL query in real verification runs through `Invoke-WithMySqlClientEnvironment`, which exposes only the required `MYSQL_PWD` value for the child invocation and restores the caller. |
| Mutation-target semantic test was nested | Fixed. Exact DB, Elasticsearch, and index target guard tests now execute unconditionally. Unsafe localhost, wrong-port, wrong-database, wrong-ES-path, and wrong-index cases are rejected. |
| Valid-looking stale Elasticsearch checksum | Fixed. Checksum parsing is filename-aware and exact. Archive/checksum recovery is coordinated: a digest mismatch invalidates both cached files and performs bounded clean retries. The semantic test begins with a syntactically valid wrong digest and proves the checksum is refreshed once and the archive twice before success. |
| Stale localhost documentation | Fixed. `docs/mysql-setup.md` and `application-local.example.yml` now use the exact `127.0.0.1:3306/legal_contract_assistant` target. |
| Stale README CORS methods | Fixed. The example now includes backend-supported `PATCH` and `HEAD` methods. |

## Other completed fixes

- Enforced exact 2048-dimensional, finite embedding vectors at every producer and consumer boundary through `EmbeddingVectorValidator`.
- Kept backend, Vite, MySQL, and Elasticsearch defaults loopback-only and narrowed CORS to the two exact local frontend origins.
- Made Flyway V1–V7 the sole canonical schema authority; archived `backend/db/init.sql` is explicitly noncanonical and no longer seeds a default administrator.
- Added bounded, resumable, integrity-checked dependency recovery with recursive staging cleanup.
- Added an output-safe local retrieval diagnostic that reports only status, dimension/count, score, and filter-count metadata.
- Sent QA ask requests with an explicit 240-second per-call timeout while preserving the 8-second global API default.
- Added a visible frontend local-contract review demo and loopback binding tests.
- Made real verification send explicit UTF-8 request bytes and verify the persisted generation model is exactly `glm-4.7`.

## RED/GREEN evidence

- Embedding validation: RED produced 11 focused failures before the shared validator was applied; GREEN finished with 101/101 focused tests.
- Native process handle: RED — `Verified process identity must eagerly acquire the native process handle.`; GREEN — handle acquisition plus fake kill/wait/dispose contract passed.
- Backend override isolation: RED — `Backend launch must have an exact environment allowlist wrapper.`; GREEN — all inherited Spring/server/JVM override channels were absent inside the launch scope and exactly restored afterward.
- Elasticsearch coordinated recovery: RED — `Elasticsearch checksum parsing must be centralized and filename-aware.`; GREEN — wrong-but-valid digest recovery semantic passed.
- Final PowerShell contract: `Local stack contract checks passed.`

## Final automated verification

- Backend: Maven full suite, 387 tests, 0 failures, 0 errors, 0 skipped; `BUILD SUCCESS`.
- Backend package: `mvn package -DskipTests`; `BUILD SUCCESS`.
- Frontend: Vitest 10/10 files and 65/65 tests passed.
- Frontend production build: Vite transformed 1,655 modules and completed successfully. Two nonblocking Rollup warnings concerned removable `/* #__PURE__ */` annotations in `@vueuse/core`.
- PowerShell parsing: 10 scripts parsed, 0 errors.
- Whitespace: `git diff --check` passed.

The first package attempt correctly failed because the previous verified backend process still held the JAR open on Windows. After the tracked stack was stopped through the new retained-handle path, the same package command succeeded.

## Real-stack verification

The final validation used the newly packaged JAR and the new backend environment wrapper:

1. Dependency setup reused and revalidated the project-local MySQL and Elasticsearch archives.
2. MySQL, Elasticsearch, backend, and frontend started with tracked PID records.
3. `127.0.0.1:9200`, `127.0.0.1:8080`, and `127.0.0.1:5173` returned HTTP 200.
4. The eight-source local knowledge import completed idempotently.
5. Real verification passed with Flyway versions 1–7, eight stable sources, eight public documents, a terminal `COMPLETED` QA answer, history/token isolation checks, and persisted chat model `glm-4.7`.
6. Final tracked shutdown stopped frontend, backend, Elasticsearch, and MySQL.
7. Ports 3306, 9200, 8080, and 5173 were all closed afterward, with zero PID records remaining.

## Final review follow-up

- `Start-TrackedProcess` now acquires the launched process's native safe handle before PID recording. If recording fails, cleanup terminates only that retained process identity; it never resolves the numeric PID again. Recording and cleanup failures are surfaced together.
- `diagnose-local-retrieval.ps1` now sends both embedding and Elasticsearch JSON bodies as explicit UTF-8 byte arrays. A semantic contract round-trips non-ASCII JSON.
- The QA-only frontend timeout is 240 seconds; the global client timeout remains 8 seconds.
- Fresh verification passed: the complete local-stack contract, all 10 PowerShell parsers, 14 focused frontend QA tests, and a real no-model start/HTTP-health/stop cycle. The three loopback HTTP endpoints returned 200 while running, then ports 3306, 9200, 8080, and 5173 closed with zero PID records.
- This follow-up intentionally made no external embedding or `glm-4.7` request.
## Secret and ownership checks

- Scanned 42 changed files without reading `.local`.
- No known token prefix, private key, or unclassified literal credential was found. Broad heuristic matches were reviewed as documented placeholder assignments or Java type/member identifiers; no value was printed during review.
- Staged files never included `.local` or either protected user-owned document.
- Protected hashes remained unchanged:
  - `docs/next-conversation-prompt.md`: `29e6070560ae347ba5dceaafa7631a110a1393e2`
  - `docs/superpowers/specs/2026-07-18-labor-law-database-design.md`: `2ef418961703a20b8f8d2a7fe9b511d8977680fd`
