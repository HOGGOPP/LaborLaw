# Final Legacy Ingestion Fixes Report

Date: 2026-07-24
Branch: `codex/import-wy-core`
Pre-fix HEAD: `744b449`

## Important findings resolved

1. Effective-status validation now accepts the formal Chinese statuses `有效` and `现行有效`, preserves `EFFECTIVE` and `ACTIVE`, and rejects mojibake lookalikes.
2. Index gateway failures now preserve the exact safe ingestion codes `INDEX_CONFIGURATION_ERROR`, `INDEX_UNAVAILABLE`, and `INDEX_PROTOCOL_ERROR` through the service boundary.
3. Persistence preparation locks the legacy source row with `FOR UPDATE`, verifies the current content hash, and reuses any existing RUNNING job for the same formal document across content versions before creating a new version, job, or chunks.
4. A database failure while marking an ingestion job FAILED is no longer collapsed into a 503 response or nullable result. It propagates to the global safe 500 response; compensation-incomplete remains explicit only when index cleanup is incomplete.
5. Index metadata keeps `source_title` as the formal title and derives `source_label` from trimmed `group_code`, falling back to `legacy-import` when blank.

## Minor fixes

- Index initialization accepts the Elasticsearch create-index race response when HTTP 400 or 409 contains `resource_already_exists_exception`.
- Removed the unused `INGESTION_PERSISTENCE_ERROR` constant.
- Added the missing final LF to 13 newly added Java/SQL/test files; `git diff --check` is clean.

## TDD evidence

- RED: the expanded focused suite ran 113 tests with 10 expected failures/errors covering all five Important findings and both minor corrections.
- GREEN (focused): 149 tests, 0 failures, 0 errors, 0 skipped.
- GREEN (full backend): 230 tests, 0 failures, 0 errors, 0 skipped.
- Tests use mocks/contract checks only; no real Elasticsearch, database, or other external connectivity is claimed.

## Independent final audit

- Critical findings: 0.
- Important findings: 0.
- No `/api/qa/ask` endpoint remains.
- No frontend files changed in this implementation range.
- No changes were made to `LegalDocumentIndexService` or Flyway migrations V1-V3.
- No sensitive response body/payload logging pattern was found in the ingestion implementation.
- The pre-existing working-tree modification to `docs/superpowers/specs/2026-07-18-labor-law-database-design.md` was not edited or staged by this work.
