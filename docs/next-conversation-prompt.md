# 下一对话窗口项目交接提示词

请接手并继续开发“劳动合同法律助手”项目。开始工作前，请完整阅读本提示词，并以本地实际代码、Git 状态和测试结果为准，不要仅凭历史对话作判断。

## 一、仓库与开发边界

- 当前唯一开发仓库：`D:\AI_project\LaborLaw-import-wy-core`
- GitHub 目标仓库：`HOGGOPP/LaborLaw`
- 当前开发分支：`codex/import-wy-core`
- 当前 HEAD：以接手时 `git log -1 --oneline` 的结果为准；正式 legacy 摄取实现、里程碑与复审提交为 `421be2c`、`3d0880d`、`fa24b6f`、`a42b245`、`fb81a06`、`744b449`、`a63effb`、`ddf34cf`
- 同学的原始项目只读目录：`D:\AI_project\LaborLawAI-team`
- 原始来源：`wonin51/LaborLawAI` 的 `wy` 分支，来源提交为 `f8a51115e01265037efa3d1f9b5471228f175e31`

必须遵守：

1. 只能在 `D:\AI_project\LaborLaw-import-wy-core` 中继续开发。
2. 只能向 `HOGGOPP/LaborLaw` 推送。
3. 不得向 `wonin51/LaborLawAI` 或其他公共、同学共享仓库推送。
4. `D:\AI_project\LaborLawAI-team` 只能用于查阅和对照，不能在里面继续开发。
5. 不要修改 `D:\AI_project\LaborLaw` 中用户已有的未提交文件。
6. 不得提交真实密码、Token、API Key、`.env`、`application-local.yml`、IDE 配置、依赖目录、缓存、日志或构建产物。

## 二、开始工作前必须检查

进入项目目录后先执行：

```powershell
cd D:\AI_project\LaborLaw-import-wy-core
git status --short --branch
git remote -v
git log -5 --oneline --decorate
```

预期状态：

- 当前分支为 `codex/import-wy-core`
- `origin` 指向 `https://github.com/HOGGOPP/LaborLaw.git`
- 工作区中的修改必须逐项辨认来源，不能假定可以清理
- 本地分支可能领先远端；未经用户确认不要推送

如果实际状态与上述信息不一致，先查明原因并向用户说明，不要直接覆盖、重置或删除用户文件。

## 三、必须优先阅读的文档

当前开发仓库中的文档：

1. `README.md`：启动方式、环境变量、数据库初始化、前后端运行和常见问题。
2. `docs/codex-project-memory.md`：迁移后的开发基线、包含功能、仓库卫生规则和测试结果。
3. `docs/superpowers/specs/2026-07-18-labor-law-database-design.md`：完整数据库、RAG、权限、反馈、审计、隐私和验收目标，是后续实现的重要设计依据。
4. `docs/legal-indexing-api.md`：Elasticsearch 初始化、法律文档切块和索引接口说明。
5. `docs/mysql-setup.md`：本地 MySQL 启动和初始化说明。
6. `docs/superpowers/specs/2026-07-23-import-wy-core-design.md`：本次核心代码迁移的范围和安全边界。
7. `docs/superpowers/plans/2026-07-23-import-wy-core.md`：迁移执行计划。计划中的复选框没有回填，但迁移、测试和推送实际上已经完成。

原始只读项目中仍有、但尚未迁入当前仓库的重要文档：

1. `D:\AI_project\LaborLawAI-team\docs\stitch-ui-prompt.md`：完整的 Stitch UI 设计提示词。
2. `D:\AI_project\LaborLawAI-team\docs\劳动合同法律助手项目设计文档.md`：完整产品、架构、功能、RAG、接口和版本规划。
3. `D:\AI_project\LaborLawAI-team\docs\project-plan.md`：第一阶段工程骨架计划和验收标准。
4. `D:\AI_project\LaborLawAI-team\docs\internship-collab-playbook.md`：前端、Git 和协作工作流说明。
5. `D:\AI_project\LaborLawAI-team\docs\ai-project-resume-worklog.md`：项目工作记录和简历素材。
6. `D:\AI_project\LaborLawAI-team\docs\codex-project-memory.md`：迁移前的详细历史记录；其中路径、工具状态和运行环境可能已经过期，只能作为历史参考。

不要直接把原始目录中的所有生成材料复制进当前仓库。需要迁入某份文档时，应先判断其是否仍然准确、是否包含过期路径、机器信息或无关材料，再做精简和更新。

## 四、当前已经完成的功能

后端已经具备：

- Spring Boot 项目骨架和健康检查。
- MySQL、Elasticsearch、Embedding、Chat 模型连通性配置框架。
- 知识库文档后台 CRUD、状态更新和管理员审计。
- 法律文档、知识片段、QA 记录和回答引用的查询接口。
- Elasticsearch 索引初始化。
- 法律文档切块和单文档索引生成流程。
- 配置型管理员 Token 和权限检查。
- Lesson 2 的 QA 持久化映射：`qa_session`、`qa_answer_claim`、`ai_generation_run` 实体、Mapper 和持久化状态枚举均已有契约测试保护。
- Lesson 2 的检索领域契约：不可变请求/结果/命中模型、Embedding 与候选检索网关边界、法律检索过滤、去重、排序、截断策略，以及 Elasticsearch `_search` 适配器。
- Lesson 2 的生成领域契约：提供方中立的聊天请求、响应和网关边界，以及 OpenAI 兼容聊天 HTTP 适配器和安全诊断码。
- Flyway V4 的 `kb_legacy_import_link` 桥接表，只把 legacy `legal_document` 映射到正式 `kb_document`；没有修改 legacy 表结构。
- 正式摄取持久化映射：`kb_document_version`、`kb_ingestion_job`、`kb_legacy_import_link` 的实体和 Mapper，以及正式 `kb_chunk_ref`、版本和任务写入。
- 正式知识索引网关：使用独立的 `RAG_AI_KNOWLEDGE_INDEX`（默认 `legal_knowledge_index_v1`），写入可信 `chunk_ref_id`、`document_version_id`、`ingestion_job_id` 和 `document_status`，供现有检索适配器建立引用链。
- 同步 legacy 摄取编排：校验并切分 legacy 文档、生成 Embedding、初始化正式索引、先以 `INGESTING` staging，再激活新文档并 supersede 旧版本；数据库最终发布版本和文档，失败时删除新索引文档并恢复旧版本激活状态。
- 受配置型管理员权限保护的摄取接口：`POST /api/admin/knowledge/imports/legacy/{legacyDocumentId}` 启动同步摄取，`GET /api/admin/knowledge/imports/{jobKey}` 查询任务状态；写接口要求 `KNOWLEDGE_WRITE`，读接口要求 `KNOWLEDGE_READ`。
- 基于 `legacy document id + content SHA-256` 的幂等键：`RUNNING`/`SUCCEEDED` 返回既有任务，`FAILED` 任务可递增 attempt 后重试，并处理并发唯一键竞争。

前端已经具备：

- Vue 3、Vite、Element Plus 应用骨架。
- 知识库文档管理页面。
- 法律依据库、知识来源和索引操作页面。
- QA 历史与引用展示页面。
- 智能咨询、合同审查、反馈等导航和部分演示界面。

数据和工程方面已经具备：

- 完整数据库设计脚本 `backend/db/init.sql`，包含 27 张设计表，仅作为设计参考。
- Flyway V1–V3 是运行期数据库基线；旧的轻量初始化脚本已删除。
- 法律参考 JSON、MySQL 本地启动脚本和前后端自动化测试。
- `.gitignore` 已排除真实配置、依赖、缓存、构建产物和本地工具文件。

## 五、最近一次验证结果

2026-07-24（正式 legacy 摄取里程碑及两轮复审修复）的最终新鲜验证结果：

- 聚焦后端测试：`FlywayMigrationContractTest`、`FormalIngestionMappingContractTest`、`PublicIdGeneratorTest`、`ElasticsearchKnowledgeIndexGatewayTest`、`ElasticsearchRetrievalCandidateGatewayTest`、`LegacyIngestionPersistenceServiceTest`、`LegacyKnowledgeIngestionServiceTest`、`LegacyKnowledgeIngestionControllerTest` 共 150 项通过，0 失败、0 错误、0 跳过。
- 完整后端测试：231 项通过，0 失败、0 错误、0 跳过。
- 后端 `mvn package -DskipTests` 退出 0，并生成可执行 Spring Boot jar。
- 第二轮 TDD RED：`LegacyKnowledgeIngestionServiceTest` 47 项中 4 项按预期失败，直接复现原始持久化异常进入全局 throwable 日志，以及 finalization 补偿成功后未尝试 `markFailed`；修复后该类 47/47，通过真实 Logback appender 与 `ApiResponse` 字段扫描验证 marker 不进入日志或响应。
- finalization 失败现在始终先补偿再 best-effort 标记任务 `FAILED`；补偿成功时使用空错误码和固定安全消息返回无 cause 的 500，补偿不完整时保留 `INGESTION_COMPENSATION_INCOMPLETE`，任何 `markFailed` Runtime/DataAccess 失败都转换为固定、无 cause 的安全 500。
- 固定设计基线前端差异检查 `git diff --name-only f016150..HEAD -- frontend` 无输出；本轮没有 frontend feature change。
- 前端 Vitest：5 个测试文件、22 项测试通过；命令退出 0。
- 前端 `npm.cmd run build` 退出 0，Vite 转换 1,652 个模块；仅有第三方 `@vueuse/core` PURE 注释警告，未阻断构建。
- `/api/qa/ask` 和敏感摄取日志的 `rg` 扫描均无匹配（`rg` 对“无匹配”返回退出码 1）；`LegalDocumentIndexService` 与 Flyway V1–V3 的固定基线差异均为空。
- `git diff --check` 无空白错误，仅提示预先保留的数据库设计文档 LF/CRLF 工作区警告；验证时 `git status --short` 也只显示该受保护文档。
- 首次从仓库根目录调用 Maven 因没有 `pom.xml` 明确失败，随后从正确的 `backend` 目录重跑；首次 backend 聚焦测试又因沙箱禁止 Maven 依赖网络访问失败，获批访问后按原测试选择重跑成功。上述两次失败不计入通过结果。

这些测试覆盖本地实现边界、Mock 和本地 HTTP server 场景；没有验证真实 MySQL、Elasticsearch、Embedding 或 Chat 服务连通性，也没有证明已成功摄取任何真实文档。legacy 表和 legacy Elasticsearch 索引 `legal_chunk_index_g5` 保持不变。既有 legacy Elasticsearch 文档仍缺少可信的 `chunk_ref_id` 和 `document_version_id`，与正式检索引用契约不兼容；今后通过新摄取链路成功提升的文档会写入独立正式索引，并带有可追溯的正式引用字段。
## 六、当前真实完成度

- 第一阶段工程骨架：约 95%，基本完成。
- 知识库管理型 MVP：约 65%，可以演示和继续开发。
- 完整法律 RAG 产品：约 45%，核心问答链路尚未闭环。
- 生产部署准备度：约 30%，暂不适合正式上线。

当前项目可以继续开发，也可以演示知识库管理、查询和索引相关功能，但不能宣称完整法律智能问答产品已经完成。

## 七、关键缺口和风险

1. 缺少真正的 RAG 问答闭环：尚无完整的“提问、检索、生成、引用、保存”接口。
2. 智能咨询和合同审查前端目前主要是静态演示或占位内容。
3. legacy 法律文档的切块、Embedding、正式索引、任务、失败重试和版本发布已经同步串联；通用文件上传和解析入口仍未接入该链路。
4. Flyway V4 只增加 legacy-to-formal 桥接表；完整设计中的其余表仍需按功能逐步迁移。
5. V1–V3 尚缺少真实 MySQL 8/Testcontainers 执行验证，当前只有静态迁移契约测试。
6. Java 实体、Mapper 和业务服务只覆盖完整数据库设计的一部分。
7. `/api/qa/**` 和 `/api/knowledge/**` 目前缺少完整登录、权限和数据隔离。
8. 后台权限是配置型 Token，不是完整数据库 RBAC。
9. CORS 配置较宽松，上线前需要收紧。
10. 测试以 Mock 为主，缺少 MySQL、Elasticsearch 和模型服务的端到端集成测试。
11. 尚无 GitHub Actions、Dockerfile、Docker Compose、自动部署和安全扫描。
12. 现有 legacy Elasticsearch 文档没有可信的 `chunk_ref_id` 和 `document_version_id`，仍不能用于可引用的 RAG 回答；只有新摄取链路成功提升到正式索引的文档才满足引用契约。
13. 摄取目前在请求线程内同步执行；若进程在任务创建后、成功或失败状态落库前崩溃，任务可能长期停留在 `RUNNING`，尚无租约、超时回收或后台恢复机制。
14. 当前未用真实外部服务产出兼容正式索引 fixture 或真实提升文档，不能仅凭 Mock 测试启动 `/api/qa/ask` 实现。

## 八、建议的后续开发顺序

建议先处理以下主线，不要同时铺开大量占位模块：

1. 先用兼容正式索引 fixture，或在真实 MySQL、Elasticsearch 和 Embedding 环境中成功提升至少一份文档，确认可检索到可信 `chunk_ref_id` 和 `document_version_id`。
2. 仅在上述前提具备后，实施 Lesson 3 的真实 `/api/qa/ask` 最小后端闭环：问题入库、检索、引用筛选、模型生成、结构化回答和历史保存。
3. 把前端智能咨询页面接入真实接口，展示回答状态、法律依据和错误状态。
4. 完成知识文档上传、解析、切块、向量化、索引和任务状态闭环。
5. 增加身份认证、QA 数据隔离、管理员 RBAC、隐私和保留策略。
6. 优先增加 MySQL Testcontainers 迁移执行测试，再补 Elasticsearch 集成测试和 GitHub Actions。
7. 最后完善合同审查、反馈、收藏、导出等扩展模块。

## 九、与用户协作的要求

- 使用中文沟通，先给结论，再给证据和下一步。
- 用户要求检查时，只做读操作和验证，不擅自修改。
- 用户要求开发时，先检查当前工作区和现有设计，保护用户已有改动。
- 不要凭文档声称功能已经实现，必须检查实际代码和测试。
- 遇到文档与代码冲突时，以当前代码、数据库脚本和新鲜测试为事实依据，并指出文档需要更新。
- 每完成一个可独立验收的功能，都应报告修改文件、接口行为、测试结果和仍存在的限制。
- 未经用户明确要求，不要合并到 `main`，不要删除分支，也不要修改公共来源仓库。

## 十、接手后的第一项任务

代码和契约测试已经确认新摄取链路会发出包含可信 `chunk_ref_id` 和 `document_version_id` 的正式检索文档；但真实 MySQL、Elasticsearch 和 Embedding 连通性尚未验证，也未验证任何真实提升文档。先提供兼容正式索引 fixture，或在真实外部环境成功提升一份文档；仅在此前提具备后，推荐下一项为 Lesson 3 的真实 `/api/qa/ask` 最小后端闭环。并优先补 MySQL Testcontainers 迁移执行测试，消除当前重要的数据库验证缺口。

在开始编码前，给出范围明确的实现方案；完成后重新运行后端测试、前端测试和生产构建，并更新本交接文档中的完成度与最新验证结果。
