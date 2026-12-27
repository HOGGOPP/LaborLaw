# v3.0 劳动合同审查 API

**`POST /api/contracts/review`** 接受一份合同或片段，同步返回一份经质检的报告。包 A 冻结 Java 接口、配置、HTTP 约定和测试数据。控制器、脱敏、Agent、检索及界面由后续包实现。

## 调用边界

- 后端 `rag.contract-review.enabled` 和前端 `VITE_CONTRACT_REVIEW_ENABLED` 独立，默认均为 `false`。前端关闭时隐藏入口且不发请求。后端关闭时在解析请求体之前返回 404，连空白、非法 JSON 或超长请求也走同一分支。不得调用流水线、脱敏器、索引探测、数据库、检索或模型。
- 请求与响应使用 `application/json` 和 UTF-8。响应带 `Cache-Control: no-store`。无查询参数、会话、QA 令牌、文件上传、历史查询或服务端导出。每次调用独立审查，重发不会复用结果。
- 浏览器只接收粘贴文本或本地 UTF-8 TXT / MD 预览，用户确认后只提交文本。解码失败需提示，文件名、路径、二进制和附件不上传。三份全合成问题合同与普通输入走同一流水线，不能把测试报告用作演示结果。
- 前后端只在本次操作的内存中保留数据，刷新页面清空。不得写入数据库、QA 历史、浏览器持久化存储或遥测。无 Flyway 迁移。报告只在浏览器中转义后导出 Markdown 或打印为 PDF。按纯文本渲染所有响应内容，禁用原始 HTML、脚本、外链图片及自动链接，不回填原文或薪资。

## 请求

```json
{
  "clientRequestId": "web-demo-001",
  "text": "本合同期限为两年，试用期为六个月。\n双方约定无需缴纳社会保险费。\n奖金发放条件见附件。",
  "scope": "EXCERPT",
  "jurisdictionCode": "CN"
}
```

| 字段 | JSON 类型 | 规则 |
| --- | --- | --- |
| `clientRequestId` | string | 必填，非空白，最多 64 个 UTF-16 单元。客户端生成的不透明请求标识，勿使用姓名、文件名等敏感值。仅用于关联本次请求。 |
| `text` | string | 必填，非空白。保留换行和首尾空格，默认上限 20,000 个 Unicode 码点。 |
| `scope` | string | 省略为 `EXCERPT`。只有用户明确选择 `FULL` 才能推断必备条款缺失。 |
| `jurisdictionCode` | string | 省略为 `CN`，仅接受 `CN`。 |

只接受上述字段和类型，显式 `null`、数字枚举、错误大小写或额外字段均返回 400。服务端在请求开始时按中国标准时间（Asia/Shanghai）确定一次 `asOfDate`，所有阶段共用。请求不接受客户端日期、索引、模型或结果。

先按实际读取的请求体字节数限制整个 JSON，默认 131,072 字节，不能只校验 `Content-Length`。随后解码并校验请求，调用 `request.checkTextLimit(properties.getMaxTextCodePoints())`。两个限制均包含上界，分别返回 413 的不同原因码。浏览器可用 `TextEncoder` 对最终 JSON 计字节，用 `Array.from(text).length` 计码点。

## HTTP 200 与报告

沿用 `ApiResponse<ContractReviewReport>`。成功时 `code` 为数字 0，`message` 为 `success`，三个业务状态均为 HTTP 200。数组为空时传 `[]`，可空字段显式传 `null`。只有 `review_trace` 及其内部字段采用 snake_case。

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "reviewId": "01K00000000000000000000001",
    "asOfDate": "2026-12-27",
    "status": "PARTIAL",
    "overallLevel": "HIGH",
    "summary": "已核验试用期过长和免缴社保两项高风险，奖金条件尚待核实。",
    "clauses": [
      {
        "clauseId": "c1",
        "title": "合同期限与试用期",
        "category": "PROBATION",
        "paragraphIndex": 0,
        "startOffset": 0,
        "endOffset": 17,
        "redactedExcerpt": "本合同期限为两年，试用期为六个月。",
        "extractionConfidence": 0.98,
        "mandatoryKey": "TERM"
      },
      {
        "clauseId": "c2",
        "title": "社会保险",
        "category": "SOCIAL_INSURANCE",
        "paragraphIndex": 1,
        "startOffset": 18,
        "endOffset": 32,
        "redactedExcerpt": "双方约定无需缴纳社会保险费。",
        "extractionConfidence": 0.98,
        "mandatoryKey": "SOCIAL_INSURANCE"
      },
      {
        "clauseId": "c3",
        "title": "奖金发放条件",
        "category": "REMUNERATION",
        "paragraphIndex": 2,
        "startOffset": 33,
        "endOffset": 43,
        "redactedExcerpt": "奖金发放条件见附件。",
        "extractionConfidence": 0.98,
        "mandatoryKey": "REMUNERATION"
      }
    ],
    "issues": [
      {
        "issueId": "i1",
        "clauseId": "c1",
        "ruleId": "PROBATION_LIMIT",
        "level": "HIGH",
        "verificationStatus": "VERIFIED",
        "reason": "两年期合同约定六个月试用期，超过两个月上限。",
        "citationNos": [1],
        "suggestion": "将试用期缩短至两个月以内。",
        "unverifiedReasonCode": null
      },
      {
        "issueId": "i2",
        "clauseId": "c2",
        "ruleId": "SOCIAL_INSURANCE_WAIVER",
        "level": "HIGH",
        "verificationStatus": "VERIFIED",
        "reason": "双方约定免缴社会保险费，相关约定存在无效风险。",
        "citationNos": [2],
        "suggestion": "删除免缴约定，明确依法缴纳社会保险费。",
        "unverifiedReasonCode": null
      },
      {
        "issueId": "i3",
        "clauseId": "c3",
        "ruleId": "BONUS_TERMS",
        "level": "MEDIUM",
        "verificationStatus": "UNVERIFIED",
        "reason": "缺少附件，无法核实奖金发放条件。",
        "citationNos": [],
        "suggestion": "请补充并核对奖金附件。",
        "unverifiedReasonCode": "INSUFFICIENT_EVIDENCE"
      }
    ],
    "citations": [
      {
        "citationNo": 1,
        "sourceTitle": "中华人民共和国劳动合同法",
        "sourceLabel": "劳动合同法第十九条第一款",
        "articleNo": "第十九条",
        "paragraphNo": 1,
        "quote": "劳动合同期限一年以上不满三年的，试用期不得超过二个月",
        "documentVersionId": 1001,
        "effectiveDate": "2013-07-01",
        "relevanceScore": 0.93
      },
      {
        "citationNo": 2,
        "sourceTitle": "最高人民法院关于审理劳动争议案件适用法律问题的解释（二）",
        "sourceLabel": "劳动争议司法解释（二）第十九条第一款",
        "articleNo": "第十九条",
        "paragraphNo": 1,
        "quote": "用人单位与劳动者约定或者劳动者向用人单位承诺无需缴纳社会保险费的，人民法院应当认定该约定或者承诺无效。",
        "documentVersionId": 1002,
        "effectiveDate": "2025-09-01",
        "relevanceScore": 0.89
      }
    ],
    "disclaimer": "本报告仅供参考，不构成正式法律意见。",
    "review_trace": {
      "version": 1,
      "partial": true,
      "stages": [
        {"name": "EXTRACT", "status": "COMPLETED", "elapsed_ms": 35, "input_count": 1, "output_count": 3, "reason_code": null},
        {"name": "REVIEW", "status": "PARTIAL", "elapsed_ms": 1320, "input_count": 3, "output_count": 3, "reason_code": "INSUFFICIENT_EVIDENCE"},
        {"name": "AUDIT", "status": "COMPLETED", "elapsed_ms": 25, "input_count": 3, "output_count": 2, "reason_code": null}
      ],
      "public_citation_nos": [1, 2]
    }
  }
}
```

### `data` 字段

| 字段 | JSON 类型 | 语义 |
| --- | --- | --- |
| `reviewId` | string | 服务端为本次报告分配的非空不透明 ID，不提供反查。 |
| `asOfDate` | string | 审查基准日，格式 `YYYY-MM-DD`。 |
| `status` | string | `COMPLETED`、`PARTIAL` 或 `INSUFFICIENT`。 |
| `overallLevel` | string 或 null | 只汇总已核验项，取值与 `issues[].level` 一致。 |
| `summary` | string | 非空，说明已核验结论和未决范围。不得把片段通过写成整份合同合规。 |
| `clauses` | array | 实际抽取的脱敏条款，按原有顺序排列。 |
| `issues` | array | 按审查顺序列出已核验结果和待核实提示，含通过项。 |
| `citations` | array | 只含最终已核验项引用的可信法律原文。 |
| `disclaimer` | string | 固定为“本报告仅供参考，不构成正式法律意见。”，展示和导出均保留。 |
| `review_trace` | object | 必填的公开审查轨迹，版本 1。 |

| 状态 | 判定 | 总评与展示 |
| --- | --- | --- |
| `COMPLETED` | 至少一项已核验，全项已核验且三个阶段均完成 | 按 `HIGH > MEDIUM > LOW > MISSING > PASS` 取首个出现的级别。只在所有项目均通过时显示 `PASS`。 |
| `PARTIAL` | 至少一项已核验，同时有未核验项或部分完成的阶段 | 只计已核验风险和缺失项。如仅通过项获核验，`overallLevel=null`。单独列出待核实内容。 |
| `INSUFFICIENT` | 没有任何已核验项，包括零条款或证据全部被拦截 | `overallLevel=null`，`citations=[]`，不得显示通过或确定性风险。 |

任一阶段 `FAILED` 或 `SKIPPED` 时不得发布已核验结果。仅在可以生成安全、可解释的证据不足报告时返回 `INSUFFICIENT`。硬超时、服务不可用、索引错配或脱敏失败按错误表返回。

### `clauses[]` 条款

| 字段 | JSON 类型 | 语义 |
| --- | --- | --- |
| `clauseId` | string | 报告内唯一的非空服务端标识。 |
| `title` | string | 非空的脱敏标题。 |
| `category` | string | `ContractClause.Category`，见下方取值。 |
| `paragraphIndex` | integer | 脱敏后的非空段落序号，从 0 开始。 |
| `startOffset`、`endOffset` | integer | 整份脱敏文本中的 UTF-16 绝对下标，从 0 开始，左闭右开，含换行占位。 |
| `redactedExcerpt` | string | 该区间的非空脱敏摘录，不跨段。脱敏可能改变长度，UI 不可据此截取原文。 |
| `extractionConfidence` | number | 抽取置信度，有限数，范围 [0, 1]。 |
| `mandatoryKey` | string 或 null | 对应必备条款键，非必备项为 null。 |

`category` 取 `PARTIES`、`TERM`、`PROBATION`、`WORK_CONTENT`、`WORK_LOCATION`、`WORKING_HOURS`、`LEAVE`、`REMUNERATION`、`SOCIAL_INSURANCE`、`LABOR_PROTECTION`、`TRAINING`、`CONFIDENTIALITY`、`NON_COMPETE`、`PENALTY`、`TERMINATION`、`DISPUTE_RESOLUTION` 或 `OTHER`。

`mandatoryKey` 取 `EMPLOYER`、`EMPLOYEE`、`TERM`、`WORK_CONTENT_AND_LOCATION`、`HOURS_AND_LEAVE`、`REMUNERATION`、`SOCIAL_INSURANCE`、`LABOR_PROTECTION` 或 `OTHER_REQUIRED`。同一键可对应多个条款。抽取未命中只产生候选，终审需核对全文、适用条件和证据。

### `issues[]` 审查项目

| 字段 | JSON 类型 | 语义 |
| --- | --- | --- |
| `issueId` | string | 报告内唯一的非空服务端标识。 |
| `clauseId` | string 或 null | 指向同报告的条款。仅 `MISSING` 为 null，不虚构条款和偏移。 |
| `ruleId` | string | 非空的服务端规则标识。缺失项用 `MISSING_<mandatoryKey>`。 |
| `level` | string | `HIGH`、`MEDIUM`、`LOW`、`MISSING` 或 `PASS`。只有 `FULL` 允许 `MISSING`。 |
| `verificationStatus` | string | `VERIFIED` 或 `UNVERIFIED`。未核验项只作为待确认提示，不计入风险统计，不得为 `PASS`。 |
| `reason`、`suggestion` | string | 非空的脱敏理由与建议。未核验时只说明限制和应补充的信息。 |
| `citationNos` | integer[] | 已核验时至少一个无重复的正整数，指向公开引用。未核验时必须为 `[]`。 |
| `unverifiedReasonCode` | string 或 null | 未核验时必填，使用轨迹原因码。已核验时为 null。 |

### `citations[]` 法律依据

| 字段 | JSON 类型 | 语义 |
| --- | --- | --- |
| `citationNo` | integer | 全报告唯一，从 1 连续递增，按首次引用顺序排列。 |
| `sourceTitle`、`sourceLabel` | string | 可信法源全名和展示标签，均非空。 |
| `articleNo` | string | 非空条号，如 `第三十二条`，不拼入款号。 |
| `paragraphNo` | integer 或 null | 法条内款号，从 1 开始。仅可整体引用的条文允许 null，与合同段落序号无关。 |
| `quote` | string | 对应可信版本与条款的非空连续原文，禁止用模型改写替代。 |
| `documentVersionId` | integer | 可信文档版本正整数 ID。UI 用 `citationNo` 做定位，勿用版本 ID 排序或计算。 |
| `effectiveDate` | string | 该版本生效日，格式 `YYYY-MM-DD`。 |
| `relevanceScore` | number | 有限非负检索分，不代表法律效力或置信概率。 |

### `review_trace` 公开轨迹

| 字段 | JSON 类型 | 语义 |
| --- | --- | --- |
| `version` | integer | 固定为 1。 |
| `partial` | boolean | 当且仅当报告为 `PARTIAL` 时为 true。 |
| `stages` | array | 始终三项，依次为 `EXTRACT`、`REVIEW`、`AUDIT`，跳过也占位。 |
| `stages[].name` | string | 上述阶段枚举。 |
| `stages[].status` | string | `COMPLETED`、`PARTIAL`、`SKIPPED` 或 `FAILED`。 |
| `stages[].elapsed_ms` | integer | 阶段实际耗时，非负毫秒数。 |
| `stages[].input_count`、`output_count` | integer | 非负计数。抽取统计输入文本份数与条款数，审查统计条款及缺失候选总数与草稿项目数，质检统计草稿项目数与最终已核验数。 |
| `stages[].reason_code` | string 或 null | 阶段完成时为 null，其余状态必须填一个主原因码。 |
| `public_citation_nos` | integer[] | 按顺序与最终 `citations[].citationNo` 完全相同，无引用时为 `[]`。 |

原因码为封闭枚举 `NO_CLAUSES`、`LOW_CONFIDENCE`、`INSUFFICIENT_EVIDENCE`、`AMBIGUOUS_PROVISION`、`REPEALED_PROVISION`、`INVALID_VERSION`、`UNSUPPORTED_CLAIM`、`QUERY_LIMIT`、`TIMEOUT`、`RETRIEVAL_FAILED`、`GENERATION_FAILED`、`INVALID_OUTPUT`、`AUDIT_FAILED`。轨迹只能输出表内枚举、布尔值和指标，不接受任意字符串、合同内容、薪资、查询、提示词、模型输出、异常详情、内部标识或原始证据。

## 错误响应

错误的 HTTP 状态与数字 `code` 一致。客户端按 `data.errorCode` 分支，`message` 只用于展示。处理器使用 `ContractReviewErrorCode.httpStatus()`、`message()` 和 `new ContractReviewErrorCode.ErrorData(code)`，不序列化异常对象、请求或草稿。

```json
{
  "code": 422,
  "message": "无法确认脱敏安全，请移除敏感信息后重试",
  "data": { "errorCode": "PRIVACY_BLOCKED" }
}
```

| HTTP | `data.errorCode` | 条件 | 固定 `message` |
| --- | --- | --- | --- |
| 404 | `DISABLED` | 后端开关关闭，优先于请求解析 | Not found |
| 400 | `INVALID_REQUEST` | 空白、非法 JSON、字段、范围或地区无效 | 合同审查请求无效 |
| 413 | `BODY_TOO_LARGE` | 整个请求体超过字节限制 | 请求体超过大小限制 |
| 413 | `TEXT_TOO_LONG` | 解码文本超过码点限制 | 合同文本超过长度限制 |
| 422 | `PRIVACY_BLOCKED` | 脱敏不确定，停止外发 | 无法确认脱敏安全，请移除敏感信息后重试 |
| 503 | `INDEX_MISMATCH` | 实际检索索引与固定目标不符，禁止回退其他索引 | 合同审查索引不可用 |
| 503 | `SERVICE_UNAVAILABLE` | 依赖不可用且无法形成安全报告 | 合同审查服务暂不可用 |
| 504 | `BUDGET_EXCEEDED` | 总预算耗尽或无法在剩余时间内安全完成质检 | 合同审查超时 |
| 500 | `INTERNAL_ERROR` | 其他内部错误，禁止回传底层异常 | 合同审查失败 |

## Java 接口与数据边界

类型位于 `com.laborlaw.ragkbdemo.contract.api`。复用 `com.laborlaw.ragkbdemo.agent.api.RequestBudget`，日期用 `java.time.LocalDate`。接口均同步执行。业务错误抛出 `ContractReviewErrorCode.Failure`，例如 `throw ContractReviewErrorCode.PRIVACY_BLOCKED.failure()`，适配器通过 `failure.code()` 映射。JSON 解析或绑定失败统一映射为 400。

```java
// ContractReviewPipeline
ContractReviewReport review(ContractReviewRequest request);

// ContractPrivacyGuard
RedactedContractInput redact(ContractReviewRequest request);

// ClauseExtractor
ClauseExtractionResult extract(RedactedContractInput input, RequestBudget budget);

// ContractRiskReviewer
Result review(ClauseExtractionResult extraction, RedactedContractInput.LocalFacts localFacts,
              LocalDate asOfDate, LegalValidityChecker checker, RequestBudget budget);

// LegalValidityChecker
Verdict check(ContractReviewCitation citation, LocalDate asOfDate, Checkpoint checkpoint);

// ContractComplianceAuditor
ContractReviewReport audit(String reviewId, LocalDate asOfDate, ClauseExtractionResult extraction,
                           ContractRiskReviewer.Result review, LegalValidityChecker checker, RequestBudget budget);
```

1. **入口与隐私。** 开关、输入与预算检查通过后，原始 `ContractReviewRequest` 只能交给本地脱敏器。姓名、联系方式、证件、地址、账号、单位标识和薪资等均需处理。先完成本地隐私检查，再允许任何检索、向量化或模型调用。原文、薪资和可能含输入的异常不可进入日志、提示词、轨迹或返回结果。
2. **脱敏输入。** `RedactedContractInput` 保存 `redactedText`、`scope`、有序不重叠的 `paragraphs`、`localFacts` 与 `privacyAudit`。每段为 `Paragraph(paragraphIndex, startOffset, endOffset)`，条款沿用同一坐标。审计摘要 `PrivacyAudit(redactionCount, safeForExternalUse)` 缺失或不安全时拒绝构造。外发时显式挑选必要的已脱敏字段，禁止序列化整个内部输入。
3. **本地事实。** `LocalFacts` 仅含 `termMonths`、`openEnded`、`probationMonths`、`nonCompeteMonths`、`monthlySalary` 和 `probationSalary`。月数为整数，`openEnded` 为布尔值，金额为 `BigDecimal`，未知值传 null。只用于本地规则计算，金额不得拼入理由或建议。脱敏器和各 Agent 均不得留存请求数据。
4. **Agent 1。** `ClauseExtractionResult(clauses, missingCandidates, warnings, scope, elapsedMs)` 的候选是 `List<ContractClause.MandatoryKey>`，片段模式必须为空。警告为 `List<ReviewTrace.ReasonCode>`，耗时为非负毫秒。
5. **Agent 2。** 使用脱敏条款和本地事实审查，模型只见经筛选的脱敏信息和通过第一次效力检查的证据。返回内部 `ContractRiskReviewer.Result(issues, citations, warnings, elapsedMs)`。草稿引用号在本次结果内唯一，可有间隔。所有项目使用草稿编号，警告与耗时同上。
6. **Agent 3。** 独立核对条款、直接支持关系、证据版本和款级效力。拒绝未知编号、与来源不符的引文及无支持的结论。失去支持的项目清空引用、改为待核实且移除确定性断言，无法支持的通过项不得保留为 `PASS`。按版本、条、款和引文去重，移除未使用证据，按首次使用顺序全局重编号，并同步重写项目和轨迹。依据最终已核验项重算状态、总评与摘要，只发布通过一致性检查的报告。

### 款级效力检查

两个检查点使用同一基准日和可信版本数据，逐项调用 `check`。审查在入模前传 `BEFORE_MODEL`，质检在发布前重新传 `BEFORE_PUBLICATION`，不得复用模型的效力判断。按版本 ID 反查法源身份、有效时间、发布状态和原文，规范化条号与款号，核对引文范围。只允许 `VALID` 通过。未生效、过期、已废止、歧义、无法核实分别返回 `NOT_YET_EFFECTIVE`、`EXPIRED`、`REPEALED`、`AMBIGUOUS`、`UNKNOWN`。

根据最高法[劳动争议司法解释（二）第二十一条](https://www.court.gov.cn/fabu/xiangqing/472691.html)，自 2025-09-01 起废止[解释（一）第三十二条](https://www.court.gov.cn/zixun/xiangqing/282121.html)第一款。两次检查均应覆盖以下情形。

| 基准日与可信证据 | 处理 |
| --- | --- |
| 2025-09-01 之前，第三十二条第一款 | 依据该日版本核验，不提前应用本次废止。 |
| 2025-09-01 起，第三十二条第一款 | `REPEALED`，不得入模或发布。 |
| 同日起，明确、独立的第二款 | 继续核验其自身效力与支持关系，不因第一款废止而整条拦截。 |
| 同日起，整条、未知款、混合两款或款号与原文不符 | 不得直接使用。能从可信原文切分时，仅将独立的有效款重新送检。不能可靠定位时按 `AMBIGUOUS` 或 `UNKNOWN` 拦截。 |

### 配置与预算

`com.laborlaw.ragkbdemo.contract.config.ContractReviewProperties` 使用独立前缀 `rag.contract-review`。容量与时限可下调，不能超过默认上限。

| 属性 | 默认值 | 约束 |
| --- | --- | --- |
| `enabled` | `false` | 与 QA 开关、前端开关独立 |
| `target-index` | `legal_knowledge_index_v2` | 固定值，绑定其他值失败。运行时实际索引不一致返回 503 |
| `total-budget` | 210s | 覆盖整个请求 |
| `extract-budget`、`review-budget`、`audit-budget`、`finalize-budget` | 35s、150s、20s、5s | 四段之和不超过总预算，收尾时间预留 |
| `retrieval-timeout`、`generation-timeout` | 12s、30s | 单次调用上限，不超过审查预算 |
| `max-concurrency`、`max-queries` | 2、12 | 单请求的并发数与查询总次数，重试同样计入 |
| `max-body-bytes`、`max-text-code-points` | 131072、20000 | 整体字节数和文本码点数分别校验 |

数量限制至少为 1，时限至少为 1ms。流水线维护一个总截止时间，阶段预算不得超过总剩余时间扣除后续保留时间。单次调用取阶段剩余、总剩余和单次上限中的最小值。重试和并发分支不得重置预算，剩余不足 1ms 不再启动调用。单项超时可在剩余预算内完成质检时，按已核验结果返回部分或证据不足报告。

## 联调样例

[测试数据目录](../backend/src/test/resources/contract/fixtures/) 中的请求是完整请求体，三个报告文件都是 HTTP 成功响应的 `data`。UI 测试可在外层增加 `{"code":0,"message":"success","data":…}`。版本 ID、审查 ID、分数与耗时为合成值，法条片段参照[劳动合同法第十九条](https://www.beijing.gov.cn/zhengce/zhengcefagui/qtwj/201307/t20130701_780700.html)与[劳动争议司法解释（二）第十九条](https://www.court.gov.cn/fabu/xiangqing/472691.html)。

| 文件 | 检查点 |
| --- | --- |
| `sample-request.json` | 与文中的请求一致，三段合成文本，无敏感身份或薪资数据 |
| `sample-report-partial.json` | 与文中响应的 `data` 一致，两项已核验、一项待核实，两条公开引用 |
| `sample-report-pass.json` | 单项通过，`COMPLETED`、`PASS`，不扩展为全合同保证 |
| `sample-report-insufficient.json` | 无已核验结论，空引用数组、空公开编号、总评为 null |
