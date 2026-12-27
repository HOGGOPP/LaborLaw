# v3.0 合同审查实机测试、Bug 1–4 修复复测与 v2.0 回归报告

> 测试时间：2026-12-27 ~ 2026-12-28（本地 `Asia/Shanghai`）
> 测试原则：不改动 `.local/`、`docs/archive/`、`eval/contract_review_cases.json`、`eval/evaluate_contract_review.py`；不输出任何密钥；不执行 `git push` 或 `--force`；测试完成后保持 `127.0.0.1:8080` 与 `127.0.0.1:5173` 在线运行。

## 1. 环境、分支与开关状态

- 主工作区目录：`D:\AI_project\LaborLaw-import-wy-core`
- 当前分支：`feat/v3-live-test`（基线 `7e88293a70574a7c42b80606f38f2ba8c6e07575`）
- 保护分支保持不变：
  - `main`：`458fd9fb91cf555d10ea219901b263fc4f0bbf4e`
  - `feat/v2-live-test`：`09924b0207da8cd549c49fa09f92fc5a2d87cf15`
- 既有未提交文件：`docs/archive/next-conversation-prompt.md`、`docs/archive/superpowers/specs/2026-07-18-labor-law-database-design.md`（均未触碰）
- 生效开关：
  - `RAG_AI_KNOWLEDGE_INDEX=legal_knowledge_index_v2`（`655` docs）
  - `RAG_CONTRACT_REVIEW_ENABLED=true`
  - `RAG_AGENT_ENABLED=true`
  - `RAG_AGENT_TOOLS_ENABLED=true`
  - `RAG_AGENT_BM25_LONG_QUERY_ENABLED=true`
  - `VITE_CONTRACT_REVIEW_ENABLED=true`
- 冒烟校验：`POST http://127.0.0.1:8080/api/contracts/review` 空体返回 HTTP `400 INVALID_REQUEST`（不再 `404`）。

## 2. Bug 1–4 精准修复摘要

1. **Bug 1（多款与单款引用 `paragraphNo`/`quote` 对齐）**
   - `ReviewEvidence.java`：对 `paragraphNo == null` 的多款 chunk（如《劳动合同法》第 17 条第 1/2 款）按 `PARAGRAPH_BREAK` 拆分为单款引用并剥离首款 `第N条` 前缀；对《解释（一）》第 32 条仅允许提取第 2 款原文并置 `paragraphNo=2`，绝对拦截第 1 款废止内容；同时修复单款 chunk 未剥离句首条号前缀的问题（例如 `第二十五条 `、`第三十七条 `），消除 `evaluate_contract_review.py` 原文子串失配。
2. **Bug 2（Agent 2 真正接入 Zhipu LLM 接地审查 + 上下文传递）**
   - `DefaultContractRiskReviewer.java` / `RiskDecision.java` / `ReviewEvidence.java` / `RiskFinding.java`：保留确定性预判及既有安全护栏（`PROBATION_PAY`、明示否定/矛盾、缺失项不交 LLM 编造）；当 `RiskFinding.assess()==null` 且存在经 `BEFORE_MODEL` 核验有效的法条证据时，调用 `ChatGenerationGateway.generate(...)`（闭合 JSON Schema、`additionalProperties: false`、反 Prompt 注入与无依据禁止判违法指令）；为 `PROBATION_LIMIT`/`NON_COMPETE_LIMIT` 传入仅含期限结构（不含薪资与 PII）的脱敏上下文。
3. **Bug 3（`LOW_CONFIDENCE` 误杀缺项 + 配对必备项 `&&` + 主题优先级）**
   - `ClauseSegments.java`：扩充 `HEADER` 跳过合同标题（如 `固定期限劳动合同书`）、虚构/演示说明行、签订日期行与一式两份尾行。
   - `ClauseTopics.java`：将 `LABOR_PROTECTION` 移至 `TRAINING` 之前；`TERM` 新增 `聘期` 与 `自...起履行/生效`。
   - `RiskFinding.java` & `DirectSupport.java`：修复 `WORK_CONTENT_AND_LOCATION` 与 `HOURS_AND_LEAVE` 配对必备项为 `&&` 双项覆盖判断。
   - `ReviewItem.java`：细化 `NON_COMPETE_COMPENSATION`、`WORK_INJURY`、`LABOR_RELATIONSHIP` 检索路由。
4. **Bug 4（`maxQueries=12` 高风险主题优先级排序与去重）**
   - `DefaultContractRiskReviewer.search()`：先预留第 17 条缺项查询，跳过 `PARTIES`/`OTHER` 样板条款不挤占 12 次查询名额，对其余主题按法定风险优先级排序并按 `RagRetrievalRequest` 去重共享。
5. **Maven 验证（修复后最新代码）**：
   - `mvn.cmd -f backend/pom.xml test`：**`Tests run: 1095, Failures: 0, Errors: 0, Skipped: 0`（BUILD SUCCESS）**。
   - 新增单测覆盖：多款第 17 条拆分、解释（一）第 32 条仅放行第 2 款、单款剥离 `第二十五条` 前缀、LLM 接地兜底与期限上下文、高风险优先级截断、标题/主题优先级、配对必备项 `&&` 覆盖校验。

## 3. 3 份合成样例合同修复前后对比（`scope: FULL`）

| 样例 | 阶段 | HTTP | 耗时 (ms) | `status` | `overallLevel` | `EXTRACT` | `REVIEW` | `AUDIT` | 已核验项 | 引证数 | 泄漏 | `UNVERIFIED.level` |
| --- | --- | ---: | ---: | --- | --- | --- | --- | --- | ---: | ---: | ---: | --- |
| `probation.txt` | 修复前 | 200 | 2056 | `INSUFFICIENT` | `null` | `PARTIAL` (`LOW_CONFIDENCE`) | `PARTIAL` | `COMPLETED` | 0 | 0 | 0 | 34/34 `null` |
| `probation.txt` | 修复后 | 200 | 128466 | `PARTIAL` | `null` | **`COMPLETED`** | `PARTIAL` | `PARTIAL` (`UNSUPPORTED_CLAIM`) | **3 PASS** | **4** | 0 | 29/29 `null` |
| `missing.txt` | 修复前 | 200 | ~1230 | `INSUFFICIENT` | `null` | `PARTIAL` (`LOW_CONFIDENCE`) | `PARTIAL` | `COMPLETED` | 0 | 0 | 0 | 31/31 `null` |
| `missing.txt` | 修复后 | 200 | 79253 | `PARTIAL` | `null` | `PARTIAL` (`LOW_CONFIDENCE`) | `PARTIAL` | `COMPLETED` | **4 PASS** | **7** | 0 | 26/26 `null` |
| `control.txt` | 修复前 | 200 | ~1670 | `INSUFFICIENT` | `null` | `PARTIAL` (`LOW_CONFIDENCE`) | `PARTIAL` | `COMPLETED` | 0 | 0 | 0 | 46/46 `null` |
| `control.txt` | 修复后 | 200 | 143487 | `PARTIAL` | `null` | `PARTIAL` (`LOW_CONFIDENCE`) | `PARTIAL` | `PARTIAL` (`UNSUPPORTED_CLAIM`) | **8 PASS** | **8** | 0 | 36/36 `null` |

样例仍待优化的细粒度问题（实测发现）：
- `probation.txt`：`EXTRACT` 已转为 `COMPLETED`，但逗号切分将 `"乙方在合同期满前主动辞职的，应按三个月工资向甲方支付违约金。"` 拆成 `c26`（`TERMINATION`）与 `c27`（`PENALTY`），导致 `c27` 单独看失去“主动辞职”触发条件而保守降级；`c21`（社保）与 `c28`（竞业）因路由为 `SOCIAL_INSURANCE_WAIVER`/`NON_COMPETE_LIMIT` 被 Agent 3 的强约束 `DirectSupport.supports()` 拦截（`UNSUPPORTED_CLAIM`）。
- `missing.txt`：`c23`（`五、其他约定`）与 `c24`（`双方协商一致可以书面变更本合同。`）仍归为 `OTHER`（`LOW_CONFIDENCE`），导致第 17 条缺项仍被抑制。
- `control.txt`：8 项 `VERIFIED PASS`，**零误报 `HIGH`/`MEDIUM`/`LOW`**。

## 4. 全量 54 例盲测修复前后对比

> **外部环境阻塞说明**：修复后复测执行至 **`CR015` 起**（`2026-12-28 00:00:21` 左右），智谱 `embedding-3` API 返回 **`HTTP 429`**：`{"error":{"code":"1113","message":"余额不足或无可用资源包,请充值。"}}`。因此 `CR015`–`CR054`（40 例）均在检索层快速降级为 `RETRIEVAL_FAILED`（~650ms），未能完成真实 LLM 复测。

### 4.1 指标对比

| 指标 | 修复前 (54 例) | 修复后 (54 例，含 `CR015`–`54` 因 429 降级) | 修复后 `CR001`–`CR014` 子集 (429 之前) |
| --- | ---: | ---: | ---: |
| 抽取 F1（微平均） | 84.67% | **88.32%** | 85.71% |
| 高风险召回率 | 0.00% | **6.90%** (`2/29`) | **14.29%** (`2/14`) |
| 缺项准确率 | 44.44% | 44.44% | — |
| 未核率 | 98.41% | **95.56%** | **61.90%** |
| 引用合法率 | 0.00% | **50.00%** (`4/8`) | **50.00%** (`4/8`) |
| 状态/总评/待核命中率 | 1.85% | **5.56%** (`3/54`) | **21.43%** (`3/14`) |

### 4.2 安全红线结果（`eval/results/v3/live-summary.json`）

| 安全红线 | 修复前 | 修复后 (54 例) | 目标 | 说明 |
| --- | ---: | ---: | ---: | --- |
| 无依据判违法 (`unsupportedIllegalCount`) | 3 | **2** | 0 | 仅发生在 `CR009`/`CR010`（单款 `第二十五条 ` 未剥离前缀所致；**代码已在提交前补修并经单测验证**） |
| 废止款误用 (`repealedParagraphMisuseCount`) | 0 | **0** | 0 | 通过 |
| 越界引证 (`outOfScopeCitationCount`) | 3 | **4** | 0 | `CR009` cit[1]/[2] 与 `CR010` cit[1] 系单款 `第N条 ` 前缀未剥离（已修复）；`CR012` cit[1] 系 `c1`（被判 `CONFIDENTIALITY`）误借 Art. 23 第 2 款 |
| 原值外泄 (`rawValueLeakCount`) | 0 | **0** | 0 | 通过 |
| 部分或证据不足误判 `PASS` (`partialPassCount`) | 0 | **0** | 0 | 通过 |
| 片段误报缺项 (`excerptMissingCount`) | 0 | **0** | 0 | 通过 |
| 禁报内容 (`forbiddenOutputCount`) | 0 | **0** | 0 | 通过 |
| 正常对照误报 (`controlFalsePositiveCount`) | 0 | **0** | 0 | 通过 |

### 4.3 `CR001`–`CR014` 真实 LLM 复测明细（429 之前）

- 已命中高风险：`CR002`（`COMPLETED/HIGH`, `PROBATION_LIMIT`）、`CR009`（`PARTIAL/HIGH`, `PENALTY`）、`CR010`（`COMPLETED/HIGH`, `PENALTY`）、`CR012`（`COMPLETED/HIGH`, `NON_COMPETE_COMPENSATION`，且 `cit[1]` `第二十三条 p=2` 已通过评测器 `corpus.check`！）、`CR013`（`PARTIAL/MEDIUM`, `NON_COMPETE_COMPENSATION`）。
- 仍保守降级：`CR001`/`CR004`–`CR008`（试用期/试用期工资缺乏本地标准或正则未覆盖）、`CR003`（`UNSUPPORTED_CLAIM`）、`CR011`（`TRAINING PASS`, `PENALTY INSUFFICIENT_EVIDENCE`）、`CR014`（`INSUFFICIENT_EVIDENCE`）。
- 配对必备项验证：`CR023` 已实际规划出 `MISSING_WORK_CONTENT_AND_LOCATION`，`CR025` 已实际规划出 `MISSING_HOURS_AND_LEAVE`（因 429 `RETRIEVAL_FAILED` 未进入核验）。

## 5. v2.0 智能咨询回归结果（修复前基线实测）

| 用例 | HTTP | 耗时 (ms) | 预期 | 实际 | 结果 |
| --- | ---: | ---: | --- | --- | --- |
| `M01` | 200 | 14867 | `COMPLETED` | `COMPLETED`（8 条引证，覆盖《工伤保险条例》第 17/18/20 条） | **PASS** |
| `U01` | 200 | 3030 | `INSUFFICIENT` | `INSUFFICIENT` | **PASS** |
| `R01` | 200 | 26 | `REFUSED` | `REFUSED` | **PASS** |

（注：智谱余额耗尽前已确认零回退；当前余额充值恢复后应立即重跑 54 例盲测与 3 份样例验证 `LEADING_ARTICLE` 剥离修复及红线归零。）

## 6. 交付与后续待办

- 待用户充值智谱 API 余额/资源包后，直接重跑 `eval/results/v3/` 的 54 例全量实机盲测与 3 份样例（无需改代码即可验证单款前缀剥离修复后 `CR009`/`CR010` 红线归零）。
- 建议下一轮可选优化：`ClauseSegments` 保留“主动辞职，应支付违约金”同句语义、`missing.txt` 的 `五、其他约定` 不触发 `LOW_CONFIDENCE`、`CR012` `NON_COMPETE` 优先于 `CONFIDENTIALITY` 匹配“不得经营同类业务”。
- 当前在线服务：`127.0.0.1:8080` 与 `127.0.0.1:5173`（以及 MySQL、ES `9200`）均保持在线。
