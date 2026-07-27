# 劳动合同法律助手

本项目是一个基于大模型与 RAG 的劳动合同法律信息检索与咨询辅助系统。系统定位为学生实训项目和法律咨询原型，不替代律师、仲裁机构或法院意见。

当前已完成后端知识库文档 CRUD、配置型 RBAC、管理员审计日志、本地法规导入、RAG 检索与结构化问答，以及前端当前会话问答和历史页面。项目提供可复现的本地真实服务工作流；真实凭据仍只保存在 Git 忽略的 `.local/dev.env.ps1` 中。

## 项目结构

```text
proj1/
├─ backend/    # Java 17 + Spring Boot 后端
├─ frontend/   # Vue 3 + Vite + Element Plus 前端
├─ docs/       # 项目计划、UI 提示词、项目记忆和简历素材
└─ README.md
```

## 后端技术栈

- Java 17 目标版本
- Spring Boot 3.5.3
- Spring Web
- Validation
- MyBatis-Plus
- MySQL Driver
- Flyway
- Spring AI OpenAI Starter
- Elasticsearch Java Client
- Lombok

## 前端技术栈

- Vue 3
- Vite
- Element Plus
- Axios
- `@element-plus/icons-vue`

## 后端启动

以下命令均从仓库根目录（包含 `backend`、`frontend` 和 `scripts` 的目录）在 PowerShell 中执行。

### 1. 准备 Java 和 Maven

后端需要：

- JDK 17
- Maven 3.8+
- MySQL 8.x（如只验证健康检查和部分 Mock 测试，可先不连接真实数据库）

检查版本：

```powershell
java -version
mvn -version
```

### 2. 准备空数据库（首次运行需要）

先在 MySQL 8 中创建空数据库：

```sql
CREATE DATABASE legal_contract_assistant
  CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;
```

后端启动时，Flyway 会按顺序自动执行 `backend/src/main/resources/db/migration` 下的 V1–V7 迁移。
`backend/db/init.sql` is an **Archived, incomplete, non-canonical historical design snapshot**.
**Flyway V1-V7 is the sole runtime schema authority.** 该快照包含破坏性的 `DROP TABLE`，不得执行，也不能作为应用运行期初始化脚本。

### 3. 配置后端环境变量

数据库密码、模型密钥和管理员令牌没有可用的内置默认值。连接相应服务前请显式设置：

```powershell
$env:DB_URL="jdbc:mysql://127.0.0.1:3306/legal_contract_assistant?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true"
$env:DB_USERNAME="root"
$env:DB_PASSWORD="your_password"
$env:ZAI_API_KEY="your_zhipu_api_key"
$env:RAG_AI_ELASTICSEARCH_URL="http://127.0.0.1:9200"
$env:RAG_AI_EMBEDDING_BASE_URL="https://open.bigmodel.cn/api/paas/v4"
$env:RAG_AI_EMBEDDING_API_KEY=$env:ZAI_API_KEY
$env:RAG_AI_EMBEDDING_MODEL="embedding-3"
$env:RAG_AI_EMBEDDING_DIMENSION="2048"
$env:RAG_AI_CHAT_BASE_URL="https://open.bigmodel.cn/api/paas/v4"
$env:RAG_AI_CHAT_API_KEY=$env:ZAI_API_KEY
$env:RAG_AI_CHAT_MODEL="glm-4.7"
$env:RAG_AI_CHAT_STRUCTURED_OUTPUT_MODE="JSON_OBJECT"
$env:ADMIN_ACCOUNTS="editor|local-dev-admin-token|KNOWLEDGE_READ,KNOWLEDGE_WRITE;reader|replace-with-reader-token|KNOWLEDGE_READ"
```

不要把真实密码、Token 或 API Key 写入 Git。

### 4. 启动后端开发服务

```powershell
mvn -f .\backend\pom.xml spring-boot:run
```

启动成功后，后端默认监听：

```text
http://127.0.0.1:8080
```

### 5. 验证后端是否启动成功

新开一个 PowerShell 窗口执行：

```powershell
curl.exe "http://127.0.0.1:8080/api/health"
```

预期返回统一响应结构，`code=0` 表示成功。

### 6. 后端测试和打包

运行测试：

```powershell
mvn -f .\backend\pom.xml test
```

打包：

```powershell
mvn -f .\backend\pom.xml package -DskipTests
```

打包后运行 JAR：

```powershell
java -jar .\backend\target\legal-contract-assistant-0.0.1-SNAPSHOT.jar
```

## 前端启动

以下命令均从仓库根目录（包含 `backend`、`frontend` 和 `scripts` 的目录）在 PowerShell 中执行。

### 1. 准备 Node.js 和 npm

建议使用 Node.js 20+。检查版本：

```powershell
node -v
npm -v
```

### 2. 配置前端环境变量

可以复制示例环境文件：

```powershell
Copy-Item .\frontend\.env.example .\frontend\.env -Force
```

常用配置项：

```text
VITE_API_BASE_URL=http://127.0.0.1:8080
VITE_ADMIN_API_TOKEN=local-dev-admin-token
```

说明：

- 普通知识库只读接口，如 `/api/knowledge/documents`，当前不需要登录权限控制。
- 管理员接口 `/api/admin/**`（包括 `/api/admin/qa/records` 和 `/api/admin/qa/citations`）需要发送 `X-Admin-Token`，并与后端 `ADMIN_ACCOUNTS` 中具有 `KNOWLEDGE_READ` 权限的账号 token 保持一致。

### 3. 安装前端依赖

```powershell
npm.cmd --prefix .\frontend install
```

如果依赖已经安装过，也可以跳过本步骤。

### 4. 启动前端开发服务

```powershell
npm.cmd --prefix .\frontend run dev
```

启动成功后，浏览器访问：

```text
http://127.0.0.1:5173
```

前端开发服务会通过 Vite 代理把 `/api` 请求转发到后端 `http://127.0.0.1:8080`。

### 5. 前端测试和生产构建

运行测试：

```powershell
npm.cmd --prefix .\frontend test
```

生产构建：

```powershell
npm.cmd --prefix .\frontend run build
```

预览生产构建结果：

```powershell
npm.cmd --prefix .\frontend run preview
```

预览地址通常为：

```text
http://127.0.0.1:4173
```

## 健康检查

后端接口：

```text
GET http://127.0.0.1:8080/api/health
```

预期返回：

```json
{"status":"ok"}
```

前端开发环境通过 Vite 代理访问：

```text
GET http://127.0.0.1:5173/api/health
```

## 前后端跨域处理

本项目同时做了两层处理，降低老师或队友本地运行时遇到 CORS 问题的概率。

### 1. 前端开发代理

`frontend/vite.config.js` 中配置：

```js
server: {
  proxy: {
    '/api': {
      target: 'http://127.0.0.1:8080',
      changeOrigin: true
    }
  }
}
```

前端代码统一请求 `/api/health`。开发环境下浏览器访问的是 `127.0.0.1:5173`，Vite 会把 `/api` 请求转发给 `127.0.0.1:8080`，从而避开浏览器跨域限制。

### 2. 后端 CORS

`backend/src/main/java/com/laborlaw/ragkbdemo/config/WebMvcConfig.java` 中允许本地前端端口访问 `/api/**`：

```java
registry.addMapping("/api/**")
        .allowedOrigins(
                "http://127.0.0.1:5173",
                "http://localhost:5173")
        .allowedMethods("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS", "HEAD")
        .allowedHeaders("*")
        .exposedHeaders("Allow")
        .allowCredentials(false)
        .maxAge(3600);
```

后端只接受上述两个精确 origin，不使用通配符，也不为预览端口自动放行。如果前端端口变化，需要先把完整 origin 加入后端白名单并重启后端。
Only the two exact origins above are accepted.

## 环境变量

后端不内置真实凭据。接入数据库或 RAG 能力时，请按需显式配置：

```powershell
$env:DB_URL="jdbc:mysql://127.0.0.1:3306/legal_contract_assistant?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true"
$env:DB_USERNAME="root"
$env:DB_PASSWORD="your_password"
$env:ZAI_API_KEY="your_zhipu_api_key"
$env:RAG_AI_ELASTICSEARCH_URL="http://127.0.0.1:9200"
$env:RAG_AI_EMBEDDING_BASE_URL="https://open.bigmodel.cn/api/paas/v4"
$env:RAG_AI_EMBEDDING_API_KEY=$env:ZAI_API_KEY
$env:RAG_AI_EMBEDDING_MODEL="embedding-3"
$env:RAG_AI_EMBEDDING_DIMENSION="2048"
$env:RAG_AI_CHAT_BASE_URL="https://open.bigmodel.cn/api/paas/v4"
$env:RAG_AI_CHAT_API_KEY=$env:ZAI_API_KEY
$env:RAG_AI_CHAT_MODEL="glm-4.7"
$env:RAG_AI_CHAT_STRUCTURED_OUTPUT_MODE="JSON_OBJECT"
```

不要把真实密码、Token 或 API Key 写入 Git。
管理员接口需要显式配置访问令牌。后端新配置使用 `ADMIN_ACCOUNTS`，前端使用其中一个账户的 token 配置 `VITE_ADMIN_API_TOKEN`。旧环境仍兼容 `ADMIN_API_TOKEN`：

```powershell
$env:ADMIN_ACCOUNTS="editor|local-dev-admin-token|KNOWLEDGE_READ,KNOWLEDGE_WRITE;reader|replace-with-reader-token|KNOWLEDGE_READ"
```

前端可以复制 `frontend/.env.example` 为本地环境文件，并填写 `editor` 或其他具有所需角色的账户 token。后端不提供默认管理员账户；令牌缺失或不匹配时返回 `401`。

## MySQL 初始化

后端默认连接：

```text
jdbc:mysql://127.0.0.1:3306/legal_contract_assistant
```

运行期迁移目录：

```text
backend/src/main/resources/db/migration
```

创建空数据库、配置连接信息后启动后端：

```powershell
cd backend
mvn spring-boot:run
```

Flyway 会自动创建 `flyway_schema_history` 并执行 V1–V7。已有非空数据库不会自动建立基线；请先备份并逐项比对现有结构，确认后再制定专用迁移方案，不要直接设置 `FLYWAY_BASELINE_ON_MIGRATE=true`。

更多说明见：

```text
docs/mysql-setup.md
```

## 已验证命令

后端：

```powershell
cd backend
mvn test
mvn package -DskipTests
```

前端：

```powershell
cd frontend
npm.cmd install
npm.cmd run build
```

接口：

```text
GET /api/health -> {"status":"ok"}
```

CORS 预检也已验证，后端会返回：

```text
Access-Control-Allow-Origin: http://localhost:5173
Access-Control-Allow-Methods: GET,POST,PUT,DELETE,PATCH,OPTIONS,HEAD
```

## 常见问题

### 8080 端口被占用

表现：后端启动失败，提示 `Port 8080 was already in use`。

处理方式一：关闭占用 8080 的旧后端进程。

处理方式二：临时换端口启动：

```powershell
cd backend
mvn spring-boot:run -Dspring-boot.run.arguments="--server.port=8081"
```

如果后端改为 8081，前端代理也要同步改为：

```js
target: 'http://127.0.0.1:8081'
```

### 前端无法访问后端接口

优先检查：

- 后端是否已启动。
- `http://127.0.0.1:8080/api/health` 是否返回 `{"status":"ok"}`。
- 前端是否通过 `http://127.0.0.1:5173` 访问，而不是直接打开 `index.html`。
- `frontend/vite.config.js` 中代理目标端口是否和后端端口一致。
- 后端 CORS 白名单是否包含当前前端 origin。

### Node 版本不符合要求

当前已验证 Node `v22.21.0` 可用。如果安装依赖失败，先检查：

```powershell
node --version
npm.cmd --version
```

### Maven 依赖下载失败

检查网络连接或 Maven 镜像源。首次构建会下载 Spring Boot、Spring AI、MyBatis-Plus、Elasticsearch 等依赖，耗时可能较长。

### 未配置 Zhipu API Key

调用真实问答或导入前，必须在 `.local/dev.env.ps1` 中替换 `ZAI_API_KEY` 占位值。不要把真实 API Key 写入其他文件、命令行、日志或 Git。

### 未配置 MySQL 或 Elasticsearch

当前项目已经接入了 MySQL 和 Elasticsearch 相关能力，但运行哪些接口取决于你是否把环境变量和数据库初始化好：

- 未配置 MySQL：Flyway 启动迁移以及涉及数据库读写的接口会失败。
- 未配置 Elasticsearch：`/api/es/init-index`、`/api/legal-documents/{id}/index` 和 `/api/ai/ping` 的 ES 检查会失败。
- 只启动本地开发页面时，`http://127.0.0.1:8080/api/health` 仍可用于确认后端是否起来。

## QA ask backend routes and configuration

Stable QA routes:

- `POST /api/qa/ask` (for an existing session, send `X-QA-Session-Token`)
- `GET /api/admin/qa/records` and `GET /api/admin/qa/citations` (administrator-only; send `X-Admin-Token`)

QA tuning uses `RAG_QA_TOP_K`, `RAG_QA_MIN_SCORE`, `RAG_QA_MAX_QUOTE_CHARS`, `RAG_QA_MAX_CONTEXT_CHARS`, `RAG_QA_SESSION_DAYS`, `RAG_QA_SEQUENCE_RETRIES`, and `RAG_QA_STALE_AFTER`. See `docs/qa-ask-api.md` for the request contract, idempotent retry rules, and verification limits.

## Portable local real-service workflow

From the repository root, run these commands in order:

```powershell
.\scripts\setup-local-deps.ps1
notepad .local/dev.env.ps1
.\scripts\start-local-stack.ps1
.\scripts\import-local-knowledge.ps1
.\scripts\verify-local-stack.ps1
.\scripts\stop-local-stack.ps1
```

If `.local/` does not exist yet, `setup-local-deps.ps1` creates it and copies the environment template without overwriting an existing local file. Interrupted official downloads remain as one project-local `.partial` file and the next setup run resumes them before archive verification. Fill `DB_PASSWORD`, `ADMIN_API_TOKEN`, and `ZAI_API_KEY` only in `.local/dev.env.ps1`. The pinned portable services are MySQL 8.4.10 and Elasticsearch 8.19.0. Setup checks MySQL against the project-pinned reviewed SHA-256 (the download endpoint does not publish one) and Elasticsearch against its official SHA-512 before extraction.

The single-node local Elasticsearch config keeps disk protection with absolute allocation watermarks: `low: 2gb`, `high: 1gb`, and `flood_stage: 512mb`. Keep more than 2 GB free on the volume holding `.local/elasticsearch-data`; otherwise new shards may remain unassigned. Project shutdown verifies recorded executable, command line, project root, and start time before stopping anything. MySQL records the actual server PID from `.local/run/mysql-server.pid`, not its transient Windows launcher.

The Zhipu provider contract is `glm-4.7` for chat, `embedding-3` for embeddings, and `JSON_OBJECT` for structured output. The configured embedding request, Elasticsearch `content_vector` mapping, import path, and retrieval path must all remain at 2048 dimensions.

The import endpoint is local-only: it exists only when `LOCAL_KNOWLEDGE_IMPORT_ENABLED=true`, requires `X-Admin-Token`, reads the configured local dataset directory, and imports the eight manifest sources with stable `local-json:*` identities. Do not enable this gate as a general production upload interface.

`verify-local-stack.ps1` performs a credentialed loopback E2E check of health, AI dependencies, Flyway V1–V7, the formal vector mapping, idempotent import, public knowledge, one real question, current-session history, and token isolation. This local E2E is **not production validation**: it does not validate production credentials, deployment topology, network policy, monitoring, backup/restore, load, or legal-content governance.
