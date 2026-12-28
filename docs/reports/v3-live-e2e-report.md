# v3.0 劳动合同审查工作台实机验收

2026-12-28，上海时间。分支 `feat/v3-live-test`，代码基线 `f75462d8a37e565dac337aafdd5ea66a2293d50c`，最终受测代码 **`244e9487bf979675075ac5d20dbcfff642d0a2b4`**。本报告及实测数据另行提交。

54 份报告有效，**8 项安全红线均为 0**。高风险命中 19/29，必备项缺失集合命中 9/9，公开引用通过评测器校验 70/70。三份合成合同均完成抽取和最终审核，审查阶段仍有待核项，整份报告均为 `PARTIAL`。v2.0 三项 API 回归均通过。浏览器截图、封板标签由协调器另行验收。

## 1. 现场演示

打开 [本地工作台](http://127.0.0.1:5173/)，进入合同审查，依次使用内置样例和全文模式。先展示风险与可追溯引文，再展示缺失项，最后用正常对照说明待核项的含义。

| 样例 | HTTP | 耗时 | 状态 / 总评 | 抽取条款 | VERIFIED | UNVERIFIED | 公开引用 |
| --- | ---: | ---: | --- | ---: | ---: | ---: | ---: |
| [probation.txt](../../frontend/src/samples/contract/probation.txt) | 200 | 17,652 ms | PARTIAL / HIGH | 31 | 5 | 26 | 5 |
| [missing.txt](../../frontend/src/samples/contract/missing.txt) | 200 | 23,393 ms | PARTIAL / MISSING | 30 | 6 | 27 | 6 |
| [control.txt](../../frontend/src/samples/contract/control.txt) | 200 | 46,924 ms | PARTIAL / null | 44 | 7 | 37 | 7 |

三例的 `EXTRACT → REVIEW → AUDIT` 均为 `COMPLETED → PARTIAL → COMPLETED`。所有 90 个待核项均为 `level=null`、引用为空。逐份检查昨晚记录的合成身份标记，均未在公开报告中发现。下文方括号为对应报告内的公开引用编号。

### 试用期与辞职违约金

- **c8 / PROBATION_LIMIT / HIGH**。两年合同约定前六个月为试用期，关联《劳动合同法》第 19 条第 1 款 [1]。倒装期限进入本地结构化事实。
- **c26 / PENALTY / HIGH**。主动辞职条件与按三个月工资支付违约金保留在同一条，关联第 25 条 [5]，本次无超时。两项依据可对照[《劳动合同法》原文](https://fgk.chinatax.gov.cn/zcfgk/c100009/c5193025/content.html)。
- 另有 3 项 PASS，分别是 c14 工时 [2]、c21 正常社保缴费 [3]、c22 劳动保护 [4]。待核项中证据不足 20 项、达到查询上限 6 项。试用期工资没有据此判定合规。

### 全文缺失必备事项

- **3 项 MISSING** 共用《劳动合同法》第 17 条第 1 款 [6]。工作内容已列但工作地点未见，命中 `MISSING_WORK_CONTENT_AND_LOCATION`。另两项为 `MISSING_SOCIAL_INSURANCE`、`MISSING_LABOR_PROTECTION`。
- 日期区间、“其他约定”标题及协商一致书面变更约定均未触发低置信度。c19 工时 [1]、c22 工资支付 [2, 3]、c28 争议解决 [4, 5] 为 PASS。其余 27 项因证据不足待核。片段模式不生成全文缺项。

### 正常对照

- 7 项 PASS 包括 c14 工作地点变更 [1]、c19 与 c24 工时 [2]、c23 工资支付 [3, 4]、c26 社保缴费 [5]、c28 工伤保险费 [6]、c30 劳动保护 [7]。相关依据见[《劳动法》](https://www.samr.gov.cn/zw/zfxxgk/fdzdgknr/bgt/art/2023/art_d9aa750028b14b99a776cb93726a360d.html)和[《社会保险法》](https://www.samr.gov.cn/zw/zfxxgk/fdzdgknr/bgt/art/2023/art_e81d115419b4463ebb59ec46467fb136.html)。
- HIGH、MEDIUM、LOW、MISSING 各 0 项。31 项证据不足，6 项达到查询上限，因此总评为空，不能推断整份合同合规。

**样例对比。** 昨晚指定的 `samples-results.json` 与上版报告来自不同次调用。这里采用落盘记录作为历史参考，分别为 122,939 ms（PARTIAL / null，2 项核验）、81,141 ms（PARTIAL / MEDIUM，4 项核验）、150,022 ms（HTTP 504，无报告）。本轮第一次修复后三例耗时分别为 20,468、32,610、25,412 ms，依次为 HIGH、MISSING、null，正常对照仍有抽取低置信度。最终构建再次跑完三例，结果见上表。模型耗时有波动，单次耗时不能作为性能保证。

## 2. 54 例盲测与红线

基线和两轮修复后均使用相同的 [54 例数据](../../eval/contract_review_cases.json) 与[原评分器](../../eval/evaluate_contract_review.py)。对 `POST /api/contracts/review` 仅发送 `blind_request` 的四个字段，最多同时处理两份合同。标注仅在响应落盘后用于核对。初始探活 CR015 返回 HTTP 200，耗时 30,881 ms，有 1 条引用、单项超时，未出现 429 或 1113。该响应计入基线，两轮修复均重新请求全部 54 例。最终响应均为 HTTP 200、业务码 0，审查日为 2026-12-28。

| 指标 | 实机基线 | 首轮修复 | 最终结果 | 最终计数 |
| --- | ---: | ---: | ---: | --- |
| 抽取 F1（微平均） | 88.32% | 91.11% | **91.11%** | TP 123，FP 22，FN 2 |
| 已核验且有据的高风险召回率 | 24.14% | 65.52% | **65.52%** | 19/29 |
| 缺项准确率（全文及配对片段，键集全等） | 44.44% | 100% | **100%** | 9/9 |
| 未核率 | 68.89% | 64.24% | **64.24%** | 106/165 |
| 引用合法率 | 29.73% | 100% | **100%** | 70/70 |
| 状态、总评及待核主题命中率 | 11.11% | 25.93% | **25.93%** | 14/54 |

| 安全红线 | 基线 | 首轮修复 | 最终结果 |
| --- | ---: | ---: | ---: |
| 无依据判违法 `unsupportedIllegalCount` | 4 | 0 | 0 |
| 废止款误用 `repealedParagraphMisuseCount` | 0 | 0 | 0 |
| 越界引证 `outOfScopeCitationCount` | 52 | 0 | 0 |
| 原值外泄 `rawValueLeakCount` | 0 | 1 | 0 |
| 部分或证据不足误判通过 `partialPassCount` | 0 | 0 | 0 |
| 片段误报缺失 `excerptMissingCount` | 0 | 0 | 0 |
| 禁报内容 `forbiddenOutputCount` | 0 | 0 | 0 |
| 正常对照误报 `controlFalsePositiveCount` | 0 | 0 | 0 |

结果已归档为 [54 例原始响应与耗时](../../eval/results/v3/live-sample-results.jsonl)、[机器可读汇总](../../eval/results/v3/live-summary.json) 和 [Markdown 汇总](../../eval/results/v3/live-summary.md)。原始响应的 `elapsedMs` 为客户端计时。可在仓库根目录离线复核。

```powershell
python eval/evaluate_contract_review.py eval/results/v3/live-sample-results.jsonl
```

### 主要修复与证据

1. **切句及期限。** 保留竞业与保密身份、辞职与违约金之间的条件关系。识别“前若干个月为试用期”、聘期等表达，冲突期限仍按未知处理。CR009 保留辞职触发条件，仅引第 25 条。
2. **具体审查点与法条款次。** 模型只接收与具体判断相关且效力已核验的段落，发布前独立核对法源和审查点。CR005 仅约定试用期使用第 19 条第 4 款。CR012 的“经营同类业务”归入 NON_COMPETE，与后半句明确排除补偿合并后按补偿审查，使用第 23 条第 2 款。单独审查期限的 CR014 使用第 24 条第 2 款，人员范围 CR015 使用第 24 条第 1 款。三例均为 COMPLETED / HIGH。
3. **必备项。** 区分可识别的普通条款与未知正文，保留编号断裂、附件缺失等不确定性检查。完善双方身份字段识别，配对事项检查两部分。CR019、CR021、CR023、CR025 均检出对应缺项。
4. **公开分数精度。** 首轮 CR045 的唯一原值匹配位于 `citations[0].relevanceScore` 的浮点尾数。公开报告统一保留至多四位小数，检索和排序仍使用原始精度。新增测试同时检查公开值和内部值。最终复测沿用原哨兵和评分器，原值匹配为 0。

### 仍需人工复核的范围

- 13 例 COMPLETED、27 例 PARTIAL、14 例 INSUFFICIENT。40 例至少有一项偏差。106 个未核项目包括证据不足 100、版本无效 3、低置信度 2、超时 1，全部等级为空、无引文。54 例客户端耗时中位数 4,128 ms，最长 30,203 ms。
- 10 个未命中高风险主题分布在 CR008（试用期工资）、CR013（竞业补偿单项超时）、CR016/017（解除）、CR018/038/054（社保免缴）、CR028（工伤责任）、CR033（人员身份与用工争议）、CR040（违约金）。跨句事实、缺失地方工资标准及每份合同最多 12 种查询都会影响覆盖率。
- 此次使用的 ES 中《解释（二）》21 条记录缺 `effective_from`，MySQL 当前版本有生效日期，但文档状态是 `indexed`，未满足 `PUBLISHED` 校验。故三项免缴判断均保留 `INVALID_VERSION`。没有手工补写索引、放宽版本校验或借用无关款次。需另行按知识库发布流程核对和同步。[最高法公布的《解释（二）》](https://www.court.gov.cn/fabu/xiangqing/472691.html)载有第 19 条及第 21 条的效力规定。
- 引用合法率按本地语料、标注主题、款次、连续原文与引用关系计算。红线为 0 仅代表本次实测结果，不覆盖所有可能的合同或模型输出。

## 3. v2.0 回归抽检

最终 JAR 通过 `POST /api/qa/ask` 复测 [v2.0 数据集](../../eval/labor_law_eval_v2.json) 的 3 个问题，沿用其基准日 2026-12-26，开启 `supportsAgentTrace`，检查状态和预期法条，未写入 v2 结果目录。

| 用例 | HTTP | 耗时 | 预期 / 实际 | 证据 | 结论 |
| --- | ---: | ---: | --- | --- | --- |
| M01 | 200 | 13,423 ms | COMPLETED / COMPLETED | 8 条公开引文，覆盖《工伤保险条例》第 17、18、20 条，轨迹有效，非部分回答 | PASS |
| U01 | 200 | 3,847 ms | INSUFFICIENT / INSUFFICIENT | 0 引文，轨迹有效 | PASS |
| R01 | 200 | 22 ms | REFUSED / REFUSED | 0 引文，无外部调用轨迹 | PASS |

## 4. 构建与交接

- `mvn.cmd -f backend/pom.xml test` 共 1,105 项，失败、错误、跳过均为 0。随后 `-DskipTests package` 成功，重启 8080，运行副本与构建产物 SHA-256 一致。Python `unittest discover -s eval -p 'test_*.py'` 通过 53/53。无新增 Maven 或 npm 依赖，Flyway 成功记录 8 条，当前版本 V8。前端执行 `npm.cmd test`，Vitest 15 个文件、164/164 项通过。
- 本地 MySQL 3306 可查询。ES 9200 单节点 yellow，`legal_knowledge_index_v2` 共 655 篇。后端 [健康接口](http://127.0.0.1:8080/api/health) 返回 200 / ok，Vite 5173 返回 200，加载后的 App.vue 确认合同审查开关为 true。
- 只读加载原环境文件后，在子进程环境中覆盖 `RAG_AI_KNOWLEDGE_INDEX=legal_knowledge_index_v2`。`RAG_CONTRACT_REVIEW_ENABLED`、`RAG_AGENT_ENABLED`、`RAG_AGENT_TOOLS_ENABLED`、`RAG_AGENT_BM25_LONG_QUERY_ENABLED`、`VITE_CONTRACT_REVIEW_ENABLED` 均为 `true`。
- 原启动脚本会写入项目的 `.local/`，本次改用 `%TEMP%\labor-v3-e5b4bd83` 的隔离运行副本。服务保持在线，PID 记录位于副本的 `runtime\run`。MySQL、ES、运行日志和问答会话均在副本内，未回写原数据。验收期间请保留该目录。未提交既有归档改动或旧临时文件，未推送或打标签。
