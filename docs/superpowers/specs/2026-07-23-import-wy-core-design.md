# Import WY Core Design

## Goal

Bring the useful application work from `wonin51/LaborLawAI` branch `wy`
into `HOGGOPP/LaborLaw` without continuing development in the shared
repository or importing machine-specific artifacts.

## Branch and history

- Use `HOGGOPP/LaborLaw` as the only push target.
- Implement on `codex/import-wy-core`, based on the current local
  `HOGGOPP/LaborLaw` `main`.
- Import the upstream result as a reviewed snapshot rather than merging its
  unrelated and noisy commit history.
- Leave the user's existing uncommitted files in the main checkout untouched.

## Included application assets

- Spring Boot backend source, Maven project configuration, database schema,
  demo data, and backend tests.
- Vue frontend source, package manifests, Vite configuration, example
  environment configuration, and frontend tests.
- Legal reference JSON used by the application.
- Local database startup script and documentation needed to run or understand
  the imported APIs.
- Existing HOGGOPP design documents and repository history.

## Excluded machine artifacts

- `node_modules`, `target`, `dist`, npm caches, locally installed CLI binaries,
  IDE metadata, runtime logs, and PID files.
- Lark authentication files and QR codes.
- Real `.env` files and `application-local.yml`; only sanitized example files
  may be committed.
- Duplicate course material, generated document extracts, screenshots, and
  unrelated local workspace exports.

## Integration rules

- Prefer the imported application's working backend and frontend files where
  they replace the initial scaffold.
- Preserve HOGGOPP-only design documentation.
- Extend `.gitignore` so excluded files cannot be reintroduced accidentally.
- Do not print or copy credential values while inspecting configuration.

## Verification

- Confirm the worktree contains no tracked sensitive or generated artifacts.
- Run the complete frontend test suite and production build.
- Run backend tests when Maven or a Maven wrapper is available; otherwise
  report the environment limitation explicitly.
- Confirm Git status is clean after verification.
- Push only `codex/import-wy-core` to `HOGGOPP/LaborLaw`.
