# Import WY Core Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Import the working application snapshot from `wonin51/LaborLawAI:wy` into a clean branch of `HOGGOPP/LaborLaw`.

**Architecture:** Use the upstream checkout only as a read-only source and copy a strict whitelist into an isolated HOGGOPP worktree. Preserve HOGGOPP history and design documents, sanitize configuration, verify the application, and push only the import branch.

**Tech Stack:** Java 17, Spring Boot, Maven, MySQL, Elasticsearch, Vue 3, Vite, Vitest

## Global Constraints

- Never push to `wonin51/LaborLawAI`.
- Preserve uncommitted files in `D:/AI_project/LaborLaw`.
- Do not track credentials, local authentication files, dependencies, caches, build outputs, IDE metadata, logs, or PID files.
- Preserve HOGGOPP-only design documents under `docs/superpowers/`.
- Push only `codex/import-wy-core` to `HOGGOPP/LaborLaw`.

---

### Task 1: Import the application snapshot

**Files:** `backend/**`, `frontend/src/**`, frontend manifests and Vite config, `request/data/**`, `scripts/start-local-mysql.ps1`, selected run documentation, and `README.md`.

**Interfaces:**
- Consumes: read-only upstream snapshot `D:/AI_project/LaborLawAI-team` at `f8a5111`
- Produces: a self-contained Spring Boot and Vue application

- [ ] Verify source commit and destination branch.
- [ ] Copy only the application whitelist while excluding generated and local files.
- [ ] Review Git status for unrelated imports.

### Task 2: Harden repository hygiene

**Files:** `.gitignore`, backend and frontend example configuration.

**Interfaces:**
- Consumes: imported application files
- Produces: repository-safe ignore rules and sanitized templates

- [ ] Ignore build output, dependencies, environments, local Spring profiles, caches, authentication, IDE metadata, logs, PIDs, and worktrees.
- [ ] Scan tracked paths and configuration keys without printing credential values.
- [ ] Confirm only example configuration is tracked.

### Task 3: Verify and publish

**Files:** `docs/codex-project-memory.md` and all imported tests.

**Interfaces:**
- Consumes: clean imported application
- Produces: tested `codex/import-wy-core` branch on `HOGGOPP/LaborLaw`

- [ ] Install frontend dependencies with `npm ci`.
- [ ] Run the complete frontend test suite and production build.
- [ ] Run backend tests when Maven or a wrapper is available; otherwise record the limitation.
- [ ] Remove generated output and confirm repository hygiene.
- [ ] Update durable project memory.
- [ ] Commit and push only `codex/import-wy-core` to `origin`.
