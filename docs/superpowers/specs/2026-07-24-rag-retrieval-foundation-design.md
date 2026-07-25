# RAG 检索基础与模型网关设计

## 1. 目标

在现有 Flyway V1–V3 最小数据库基线之上，完成真实问答闭环所需的内部
后端能力：

- 让六张问答主线表的 Entity 和 Mapper 与迁移结构一致。
- 建立与 Elasticsearch 客户端解耦的检索领域模型。
- 实现可独立测试的法律知识检索服务。
- 建立与模型供应商解耦的生成网关。

本阶段不新增 `POST /api/qa/ask`，不修改前端，不解析最终结构化法律回答。

## 2. 当前基线

项目当前已有：

- Flyway V1–V3 运行期迁移。
- `qa_message`、`qa_answer`、`qa_answer_citation` 的部分 Entity 和 Mapper。
- 知识文档、法律文档、片段查询与索引生成能力。
- Embedding、Elasticsearch 和 Chat 模型的配置与连通性检查框架。
- 56 项后端测试和 22 项前端测试的历史通过记录。

当前缺少：

- `qa_session`、`qa_answer_claim`、`ai_generation_run` 的完整 Java 映射。
- 稳定的检索领域契约。
- 同时处理过滤、排序、去重和降级语义的检索服务。
- 供应商无关的模型生成契约和适配器。

历史测试结果不能作为本阶段完成证明。实施后必须重新运行定向测试、后端
全量测试和后端打包。

## 3. 范围

### 3.1 包含

1. 审计并补齐以下表的 Entity 和 Mapper：
   - `qa_session`
   - `qa_message`
   - `qa_answer`
   - `qa_answer_claim`
   - `qa_answer_citation`
   - `ai_generation_run`
2. 集中定义会话、回答和生成运行状态。
3. 定义检索请求、命中和结果领域对象。
4. 实现法律知识检索服务及其外部依赖边界。
5. 定义模型生成网关并实现 OpenAI 兼容适配器。
6. 为以上行为增加单元测试或客户端替身测试。

### 3.2 不包含

- 新增或修改公开问答接口。
- 前端页面或前端 API 接入。
- 最终法律回答 JSON 的结构化解析。
- 问答事务编排、幂等写入和终态管理。
- 文件上传、解析、向量化和发布工作流。
- 要求真实 MySQL、Elasticsearch、Embedding 或 Chat 服务在本阶段连通。

## 4. 架构与边界

### 4.1 持久化层

Entity 字段、Java 类型、空值规则和表名必须逐项对应 Flyway V2/V3。
JSON 字段在本阶段可以使用 `String` 保存，但序列化责任属于未来的 Service
边界，Controller 不得拼接 JSON。

Mapper 只负责数据库访问，不包含检索、模型调用或问答编排。状态值使用集中
定义的枚举或常量，至少覆盖：

- 会话：`ACTIVE`、`CLOSED`、`EXPIRED`
- 回答：`GENERATING`、`COMPLETED`、`REFUSED`、`INSUFFICIENT`、`FAILED`
- 生成运行：`RUNNING`、`SUCCEEDED`、`FAILED`、`CANCELED`

### 4.2 检索领域层

在 `com.laborlaw.ragkbdemo.rag.retrieval` 下建立不可变领域对象：

- `RagRetrievalRequest`
- `RagRetrievalHit`
- `RagRetrievalResult`

这些类型不得依赖 Elasticsearch 客户端类型，不得包含向量、供应商原始
JSON、用户名、密钥或异常堆栈。

`RagRetrievalRequest` 包含：

- `question: String`
- `topK: int`
- `minScore: double`
- `jurisdictionCode: String`
- `asOfDate: LocalDate`

构造时要求：

- `question` 去除首尾空白后非空。
- `topK` 为 1 到 10。
- `minScore` 为 0 到 1。
- `jurisdictionCode` 非空。
- `asOfDate` 非空。

`RagRetrievalHit` 包含片段引用 ID、文档版本 ID、相关度、来源快照、权威
等级和有效期。`RagRetrievalResult` 的 `hits` 必须是不可修改列表，并通过
`degraded` 和安全的 `diagnosticCode` 表达外部服务降级。

### 4.3 法律检索服务

公开内部接口为：

```java
RagRetrievalResult retrieve(RagRetrievalRequest request);
```

服务依赖独立的 Embedding 和候选片段搜索边界，不把供应商协议放入业务
排序代码。运行期超时或暂时不可用统一返回降级结果；配置和协议不兼容统一
抛出受控领域异常。处理顺序固定为：

1. 生成问题向量。
2. 校验查询向量维度与索引配置一致。
3. 请求 Elasticsearch 候选片段。
4. 过滤低于 `minScore` 的候选。
5. 过滤未发布、查询日期无效或辖区不匹配的候选。
6. 对相同文档版本和高度重复正文去重。
7. 按权威等级、相关度和稳定 ID 形成确定顺序。
8. 截取最多 `topK` 条并转换为领域结果。

相同权威等级下相关度更高者优先；仍相同时使用片段引用 ID 升序，保证测试和
分页行为稳定。

### 4.4 模型生成网关

在独立的生成包下定义：

- `ChatGenerationRequest`
- `ChatGenerationResponse`
- `ChatGenerationGateway`

网关方法为：

```java
ChatGenerationResponse generate(ChatGenerationRequest request);
```

请求包含 system prompt、问题、上下文块、响应 Schema 和安全请求 ID。
响应只包含原始回答文本、模型名称、结束原因、输入 Token 数和输出 Token 数。

OpenAI 兼容适配器集中处理 base URL、认证、超时、HTTP 状态和响应解析。
未来 `QaAskService` 只依赖 `ChatGenerationGateway`，不直接依赖具体客户端。
现有 `/api/ai/ping` 的公开行为保持不变。

依赖方向为：

```text
未来 QaAskService
  -> LegalRetrievalService / ChatGenerationGateway
  -> Embedding、Elasticsearch、OpenAI 兼容适配器
```

Mapper、Elasticsearch 客户端和模型客户端之间不得互相调用。

## 5. 数据流

### 5.1 检索流

1. 调用方构造并校验 `RagRetrievalRequest`。
2. 检索服务通过 Embedding 边界获取向量。
3. 检索服务校验向量维度。
4. 候选搜索边界返回内部候选对象。
5. 检索服务执行过滤、去重、排序和 TopK 截断。
6. 服务返回不依赖外部客户端类型的 `RagRetrievalResult`。

### 5.2 生成流

1. 调用方构造 `ChatGenerationRequest`。
2. 网关适配器应用认证、超时和协议转换。
3. 适配器调用兼容模型服务。
4. 适配器将成功响应转换为 `ChatGenerationResponse`。
5. 协议或网络失败转换为稳定的领域错误代码。

本阶段的生成流不写数据库，也不负责法律答案结构化校验。

## 6. 错误与降级语义

- 无检索命中：返回空 `hits` 且 `degraded=false`，不是系统异常。
- Embedding 超时或暂时不可用：返回空 `hits`、`degraded=true` 和
  `EMBEDDING_UNAVAILABLE`。
- Elasticsearch 超时或暂时不可用：返回空 `hits`、`degraded=true` 和
  `SEARCH_UNAVAILABLE`。
- 向量维度不匹配：使用明确的配置错误代码，不继续搜索。
- Elasticsearch 响应不兼容：使用协议错误代码，不暴露原始响应。
- 模型非成功状态、超时、空回答、缺少候选或非法 JSON：映射为稳定的生成
  领域错误代码。

日志只允许记录安全请求 ID、TopK、耗时、命中数量和错误代码。不得记录完整
问题、向量、密钥、Authorization、完整 prompt、长正文或供应商原始响应。

## 7. 测试策略

### 7.1 持久化映射

- 六张问答主线表均存在 Entity 和 Mapper。
- 表名、主键、关键字段和 JSON 字段映射与 Flyway 一致。
- 状态类型覆盖迁移中定义的所有主线状态。

### 7.2 检索领域对象

- 合法请求构造成功。
- 空问题、非法 TopK、非法分数、空辖区和空日期被拒绝。
- 结果的 `hits` 不可由调用方修改。

### 7.3 法律检索服务

- 正常命中与确定排序。
- 无命中。
- 低于阈值。
- 未发布、失效和辖区不匹配。
- 相同文档版本或重复正文。
- 向量维度不匹配。
- Embedding 超时。
- Elasticsearch 故障。

### 7.4 模型生成网关

使用客户端替身或 Mock HTTP 覆盖：

- 正常回答。
- 超时。
- 非成功状态。
- 空候选或空回答。
- 非法响应 JSON。

Mock 测试只证明内部契约和错误映射，不代表真实外部服务已连通。

## 8. 实施顺序与提交边界

1. 补齐持久化映射及测试，形成独立提交。
2. 增加检索领域对象及测试，形成独立提交。
3. 实现法律检索服务及测试，形成独立提交。
4. 实现模型生成网关及测试，形成独立提交。
5. 运行定向测试、后端全量测试和后端打包，更新交接记录。

各阶段使用测试驱动开发：先写失败测试并确认失败原因，再做最小实现，最后
运行相关回归测试。

## 9. 验收标准

- 六张问答主线表均有准确的 Entity 和 Mapper。
- 检索领域类型不依赖 Elasticsearch 客户端。
- 检索服务正确处理阈值、状态、有效期、辖区、权威性、去重和 TopK。
- 无命中与外部服务失败具有不同语义。
- 模型生成网关隔离具体供应商并提供安全错误映射。
- 不新增 `/api/qa/ask`，不修改前端。
- 现有 `/api/ai/ping`、知识管理和索引接口行为不变。
- 定向测试、后端全量测试和 `mvn package -DskipTests` 均有新鲜成功结果。
- 真实外部服务未验证时，最终报告明确标记该限制。

## 10. 工作区约束

- 只在 `D:\AI_project\LaborLaw-import-wy-core` 开发。
- 当前分支为 `codex/import-wy-core`。
- 不向来源仓库推送。
- 不提交真实密码、Token、API Key、本地配置或构建产物。
- 保留当前未提交的
  `docs/superpowers/specs/2026-07-18-labor-law-database-design.md` 修改，
  不覆盖且不纳入本阶段提交。
