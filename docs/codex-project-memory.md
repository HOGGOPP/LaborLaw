# Codex Project Memory

## Current development baseline

- Repository: `HOGGOPP/LaborLaw`
- Development branch: `codex/import-wy-core`
- Imported source: local read-only checkout of `wonin51/LaborLawAI`, branch
  `wy`, commit `f8a51115e01265037efa3d1f9b5471228f175e31`
- Import method: selected application snapshot; upstream history and generated
  workspace artifacts were not merged.

## Included functionality

- Spring Boot backend for health checks, database and AI connectivity,
  knowledge-document administration, legal-document indexing, QA records, and
  citation queries.
- Vue frontend for knowledge documents, knowledge sources, QA history,
  indexing workflows, and supporting navigation pages.
- MySQL schema/demo data, legal reference JSON, local database startup script,
  API documentation, and automated frontend/backend tests.

## Repository hygiene

- Real `.env` files and `application-local.yml` are ignored.
- Only sanitized example configuration is versioned.
- Dependencies, Maven/Vite build output, npm caches, Lark authentication,
  local CLI installs, IDE metadata, logs, PIDs, and worktrees are ignored.
- The shared `wonin51/LaborLawAI` repository is a read-only source and must not
  receive future development pushes.

## Verification on 2026-07-23

- `npm ci`: passed, 200 packages installed from the lock file.
- `npm test`: passed, 22 tests across 5 files.
- `npm run build`: passed, 1,652 modules transformed.
- Maven `test`: passed, 51 tests with 0 failures and 0 errors.

## Next step

Continue feature development from `codex/import-wy-core` in
`HOGGOPP/LaborLaw`, then merge into that repository's main branch after review.
