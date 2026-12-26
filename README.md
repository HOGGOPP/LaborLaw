# 劳动合同法律助手

[![CI](https://github.com/HOGGOPP/LaborLaw/actions/workflows/ci.yml/badge.svg?branch=codex%2Fqa-ask-mvp)](https://github.com/HOGGOPP/LaborLaw/actions/workflows/ci.yml)
[![MIT License](https://img.shields.io/badge/license-MIT-28735e)](LICENSE)

## 01　项目定位与核心指标

面向劳动合同咨询的检索增强问答系统（RAG）。以“工伤认定申请时限及所需材料”为例，系统需要同时找齐两条依据，把回答中的主张逐条关联到原文，并在证据不足时停止作答。

| 法规与司法解释 | 已索引片段 | 自动化测试 | 引用溯源通过率 |
| :---: | :---: | :---: | :---: |
| **8 份** | **534 个** | **495+ 项** | **100%**（34/34） |

第三阶段 12 道真实问答中，9 道生成了回答，全部 34 条引用均能回查到当次检索上下文。其中两道依据不足题仍被误答。第四阶段修复后，**5 道定向回归全部通过**。

[混合检索验收](docs/reports/2026-12-26-第二阶段-混合检索与模型容错验收.md) · [消融实验](docs/reports/2026-12-26-第三阶段-RAG量化评测与消融实验报告.md) · [定向回归](docs/reports/2026-12-26-第四阶段收官验收报告.md) · [问答 API](docs/qa-ask-api.md)

## 02　系统架构

```mermaid
flowchart TD
    UI["Vue 3 · 智能咨询与问答历史"] --> API["Spring Boot · POST /api/qa/ask"]
    API --> P{"问题策略允许？"}
    P -->|否| R["REFUSED · 安全拒答"]
    P -->|是| ES["Elasticsearch · 双路召回"]
    DB["MySQL · Flyway V1–V7<br/>法规版本、片段、会话与引用"] -->|发布与向量索引| ES
    ES --> BM["BM25 关键词"]
    ES --> KN["kNN 向量"]
    KN --> G{"至少一个向量分数 ≥ 0.55？"}
    G -->|否| I["INSUFFICIENT · 依据不足"]
    G -->|是| F["RRF 融合 · 过滤与去重 · Top 5"]
    BM --> F
    F --> L["LLM 结构化输出 · 主张与引用序号"]
    L -->|证据不支持结论，主动弃答| I
    L -->|提供依据| V["引用三元组强校验<br/>序号 + 文档版本 ID + 片段 ID"]
    V -->|匹配当次上下文| C["COMPLETED · 可回查原文"]
    V -->|引用无效| X["拦截无效回答 · 脱敏诊断"]
    C --> DB
```

## 03　核心技术亮点

- **多条款覆盖**　[检索服务](backend/src/main/java/com/laborlaw/ragkbdemo/rag/retrieval/LegalRetrievalService.java)将同一法规版本的片段上限从 1 放宽到 3。按片段 ID 和规范化正文去重，让时限和材料两条证据可以同时进入前五。
- **混合排序**　通过一次 `_msearch` 取回 BM25 与 kNN 排名。[RRF](backend/src/main/java/com/laborlaw/ragkbdemo/rag/retrieval/ReciprocalRankFusion.java) 对同一片段累加各路 `1 / (60 + rank)`，避免直接相加不同尺度的分数。
- **两道证据检查**　没有向量候选达到 0.55 时跳过生成。通过门控后，模型仍可因缺少地区、年份或具体情形的依据而弃答。[解析器](backend/src/main/java/com/laborlaw/ragkbdemo/service/StructuredLegalAnswerParser.java)只允许引用当次上下文中的序号，后端据此恢复可信版本和片段，评测逐条核对三元组。
- **模型容错**　[聊天网关](backend/src/main/java/com/laborlaw/ragkbdemo/rag/generation/OpenAiCompatibleChatGenerationGateway.java)对超时、网络故障、HTTP 408、429 和 5xx 最多重试两次，退避 0.5 秒、1.5 秒。诊断仅保留尝试次数、状态和错误类别，避免写入问题原文、凭据或上游响应正文。

## 04　量化消融与回归

[40 题评测集](eval/labor_law_eval_v1.json)中的 15 道单条款题、15 道多条款题参与第三阶段消融。每组单轮运行，Recall@5 按题宏平均，MRR@5 衡量第一条正确证据的排名。平均耗时包含向量化与 ES 查询，不含生成。

| 组别 | 检索方式 | 同版本上限 | Recall@5 | MRR@5 | 多条款完整命中率 | 平均耗时 |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| [A](eval/results/v1/A.json) | kNN | 1 | 70.00% | 0.8667 | 0/15（0.00%） | 233.74 ms |
| [B](eval/results/v1/B.json) | kNN | 3 | **95.00%** | 0.8750 | **13/15（86.67%）** | **223.98 ms** |
| [C](eval/results/v1/C.json) | kNN + BM25 + RRF | 3 | 93.33% | **0.8861** | 12/15（80.00%） | 236.52 ms |

**B 与 C 的取舍。** 复合题都需要同一版本的两条证据，A 在上限为 1 时无法集齐。A 到 B 的主要收益来自放宽上限。保持上限相同后，C 的首条证据排名更好，B 的整体召回和完整覆盖更好。单次测试不足以证明稳定的速度差异。

**M10 的分词噪声假设。** B 在第 4、5 位找齐 #253、#254。C 的前三位被司法解释片段占据，仅保留 #254。这一题解释了两组完整命中数的全部差距。分词噪声可能影响关键词排序，但归档只保留最终排名，尚需分词结果与两路原始排名验证。

**[第四阶段定向回归 5/5](eval/results/phase4/regression.json)**　U01、U02 均从误答转为依据不足，R01、R02 均正确拒答，M01 同时引用 #314 和 #315。U02 涉及婚前房产分割，仍通过向量门控，最终由生成与解析阶段弃答。这里只复测了五题，表中三组数据仍来自第三阶段。

## 05　目录结构

```text
.
├── backend/          Spring Boot、Flyway 迁移与后端测试
├── frontend/         Vue 3、Vite 与 Vitest
├── request/data/     8 份法律资料
├── eval/             评测集、运行器与脱敏结果
├── config/           本地环境模板
├── scripts/          启停、导入与验证脚本
├── docs/             API、数据库说明、reports/ 验收报告、archive/ 设计记录
└── .github/workflows/  持续集成
```

[数据库说明](docs/mysql-setup.md) · [核心架构设计](docs/archive/README.md) · [持续集成配置](.github/workflows/ci.yml)

## 06　两条复现路径

### Path A · 无 API Key 离线复核

从仓库根目录执行，只需 Python 3.11+ 标准库。第一条命令重算三组检索指标和 12 题问答指标，第二条命令包含第四阶段五题明细校验。两者都不启动服务或调用模型。

```shell
python -B eval/evaluate.py summary eval/results/v1
python -B -m unittest discover -s eval
```

核对输出中 B 的 `recall5 = 0.95`、C 的 `mrr5 ≈ 0.8861` 和 `e2e.citationPass = 1.0`。这些结果来自已保存的实验记录。

### Path B · 本地全栈启动与验证

Windows PowerShell 5.1、JDK 17、Maven 3.9、Node.js 22.13+。从仓库根目录执行，确保 3306、9200、8080、5173 端口可用。**导入和验证会请求真实模型，可能产生费用。**

```powershell
mvn -f .\backend\pom.xml package
npm.cmd --prefix frontend ci
.\scripts\setup-local-deps.ps1
notepad .local/dev.env.ps1
```

在打开的本地文件中填写 `DB_PASSWORD`（非空 ASCII）、`ADMIN_API_TOKEN` 和 `ZAI_API_KEY`。保存后继续运行以下命令。

```powershell
.\scripts\start-local-stack.ps1
.\scripts\import-local-knowledge.ps1
.\scripts\verify-local-stack.ps1
```

验证后打开 [咨询页面](http://127.0.0.1:5173) 或 [健康检查](http://127.0.0.1:8080/api/health)。演示结束后执行 `.\scripts\stop-local-stack.ps1`。

<details>
<summary>运行环境、数据库与跨域约束</summary>

- 脚本使用 MySQL 8.4.10 与 Elasticsearch 8.19.0。ES 磁盘剩余空间水位依次为 2gb、1gb、512mb，请预留超过 2 GB 可用空间。
- 只运行 [Flyway 迁移](backend/src/main/resources/db/migration/)。[旧建表脚本](backend/db/init.sql) 仅供历史查阅，含删表语句，请勿执行。
  > Flyway V1-V7 is the sole runtime schema authority.
  > `backend/db/init.sql` — Archived, incomplete, non-canonical historical design snapshot.
- 本机模板使用 `embedding-3`（2048 维）、`glm-4.7` 与 `JSON_OBJECT`。导入端点仅供本地使用（local-only）。验证覆盖健康、索引、导入、问答与会话隔离，范围限于本机（not production validation）。
- CORS 允许 `http://127.0.0.1:5173` 和 `http://localhost:5173`。
  > Only the two exact origins above are accepted.
  >
  > `Access-Control-Allow-Methods: GET,POST,PUT,DELETE,PATCH,OPTIONS,HEAD`

</details>

## 07　合规声明

本项目仅提供法律信息参考，不替代执业律师意见。引用校验用于确认来源，无法保证结论正确或资料仍然有效。请核对适用地区、日期及官方现行文本，演示时请勿输入真实个人敏感信息。项目代码采用 [MIT 许可证](LICENSE)。
