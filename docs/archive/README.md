# 设计与开发记录

这里保留项目演进过程。草稿中的命令、工作区路径和运行状态对应当时的环境，当前操作请以[项目说明](../../README.md)和[阶段报告](../reports/)为准。

| 主题 | 入口 |
| --- | --- |
| 架构设计 | [数据库](superpowers/specs/2026-07-18-labor-law-database-design.md) · [知识入库](superpowers/specs/2026-07-24-legacy-knowledge-ingestion-design.md) · [检索](superpowers/specs/2026-07-24-rag-retrieval-foundation-design.md) · [问答](superpowers/specs/2026-07-25-qa-ask-backend-design.md) · [前端联调](superpowers/specs/2026-07-26-local-real-integration-frontend-design.md) |
| 过程记录 | [实施计划](superpowers/plans/) · [修复复核](.superpowers/sdd/) · [项目备忘](codex-project-memory.md) · [交接草稿](next-conversation-prompt.md) |
| 早期后端样例 | [开发草稿](backend/prompt.md) · [知识文档请求](backend/kb-doc-create.json) |

数据库运行时只使用 [Flyway 迁移](../../backend/src/main/resources/db/migration/)。请勿执行历史建表快照或照搬旧配置。
