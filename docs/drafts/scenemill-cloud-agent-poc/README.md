# SceneMill Lightweight Cloud DSH Agent PoC

> **定位**：完全隔离于 DSH 上游主干（位于 `docs/drafts/scenemill-cloud-agent-poc/`，不修改根目录 `packages/`、`apps/` 或 `pnpm-workspace.yaml`）的端到端工程 PoC，验证 **[研究报告](../dsh-scenemill-lightweight-cloud-agent-research.md)** 提出的核心架构：
> **「Java Spring Boot 全家桶控制面（BFF + RLS + Stateless MCP + 持久网关） ↔ 去 `dsh-base` 极简无头 DSH Worker（内网 HTTP/NDJSON + 状态外置 + 空闲缩零）」**。

## 目录结构

```text
scenemill-cloud-agent-poc/
├── README.md                           # 本说明与快速启动指南
├── docker-compose.yml                  # 一键拉起 PostgreSQL 16 + Java 后端 + 只读根文件系统 DSH Worker
├── dsh-worker/                         # 裁剪版无头 DSH Worker（零 dsh-base、零本地 FS/Shell/PTY）
│   ├── package.json                    # 独立依赖清单（直接引用 DSH 已构建产物）
│   ├── Dockerfile                      # node:22-alpine 极简镜像（支持 read_only: true）
│   ├── cordis.patch.yml                # 独立极简 Cordis 插件树配置（参照 sdk-minimal，不叠 dsh-base）
│   └── src/
│       ├── index.mjs                   # 极简无头 DSH Worker 启动入口（Cordis Context 装配 + 优雅停机）
│       ├── plugins/
│       │   ├── http-worker.mjs         # 内网 HTTP/NDJSON 服务（/turns, /cancel, /health）+ 60s 空闲 Session 回收
│       │   ├── session-http.mjs        # 外置 SessionPersistence（对接 Java PG+RLS 网关，含 generation CAS fencing）
│       │   ├── budget-guard.mjs        # agent/pre-step 整轮步数与工具调用预算熔断
│       │   ├── tool-bridge.mjs         # 按 Turn 作用域挂载的 SceneMill MCP 工具桥 + Tier 2 高成本确认提案工具
│       │   └── llm-adapters.mjs        # Scripted 离线演示适配器 + OpenAI-Compatible 内网代理适配器
│       └── test/
│           └── worker-smoke.test.mjs   # 离线自动化验证（Node 内置 test runner，覆盖多步工具、流式、取消、Fencing）
├── java-backend/                       # 典型 Java 21 / Spring Boot 3.4.5 "全家桶" Maven 项目（对齐 SceneMill）
│   ├── pom.xml                         # Spring Boot 3.4.5 + Web + WebFlux(WebClient) + Security + JPA + Flyway + PG + JJWT + OpenAPI + Testcontainers
│   ├── Dockerfile                      # Temurin Java 21 运行镜像
│   └── src/
│       ├── main/
│       │   ├── java/org/dddml/scenemill/agentpoc/
│       │   │   ├── AgentPocApplication.java
│       │   │   ├── config/             # SecurityConfig, WebClientConfig, AgentPocProperties
│       │   │   ├── tenant/             # TenantContext, TenantGucAspect / Filter, ScenemillPrincipal
│       │   │   ├── auth/               # DelegatedTokenService (短时窄域 JWT), InternalSecretFilter
│       │   │   ├── persistence/        # AgentSessionEntity, AgentSessionEventEntity, AgentSessionLeaseEntity,
│       │   │   │                       # Repositories, AgentPersistenceService (CAS Fencing), AgentPersistenceController
│       │   │   ├── mcp/                # StatelessMcpController (/mcp JSON-RPC Streamable HTTP, 域隔离+预算),
│       │   │   │                       # ScenemillDomainToolService (剧本/角色/分镜只读与草稿工具 + 项目 ACL)
│       │   │   ├── llm/                # InternalLlmProxyController (/internal/agent/llm 统一路由与计费占位)
│       │   │   └── orchestrator/       # DshWorkerClient (非阻塞流式), AgentTurnOrchestrator (非事务编排),
│       │   │                           # AgentSessionController (前端 REST + SSE 中继)
│       │   └── resources/
│       │       ├── application.yml
│       │       └── db/migration/
│       │           └── V1__init_agent_session_rls.sql  # 三张 RLS 表 + FORCE RLS + 事务局部 GUC 策略
│       └── test/java/org/dddml/scenemill/agentpoc/
│           ├── AgentPersistenceFencingTest.java        # Fencing generation CAS + 租约抢占单测/集成测试
│           └── DelegatedTokenServiceTest.java          # 短时窄域令牌与越权拒绝测试
└── scripts/
    └── verify-e2e.sh                   # 端到端冒烟脚本（启动 PG + Java + DSH Worker，验证全链路与崩溃恢复）
```

## 架构验证点

1. **零上游冲突**：全部代码位于 `docs/drafts/scenemill-cloud-agent-poc/`，未改动 DSH 根仓任何源码或 workspace 配置。
2. **去 `dsh-base` 极简化**：`dsh-worker` 仅装配 `cordis-plugin-timer`、`dsh-llm`、`dsh-llm-retry`、`dsh-session`、`dsh-session-projection`、`dsh-system-prompt`、`dsh-tools`、`dsh-agent`、`dsh-agent-loop`、`dsh-token-meter`、`dsh-compaction-basic`、`dsh-session-checkpoint-policy` 及 4 个轻量自研插件；容器配置 `read_only: true` + `mem_limit: 512m`。
3. **Java 全家桶控制面**：完整覆盖 Spring Boot 3.4.5 + Spring Security + WebClient 流式消费 + JPA/Flyway PostgreSQL `FORCE RLS` + 事务局部 GUC + generation CAS 租约 + Stateless `/mcp` + 前端 SSE 中继。
4. **SceneMill 红线对齐**：
   - 外部调用（Java → DSH Worker）严格在数据库事务外执行；
   - 租约与事件追加全部使用 CAS + 主键唯一约束，零 `SELECT ... FOR UPDATE`；
   - 高成本视频生成走 Tier 2 `propose_video_generation`（调用 DSH `exec.concludeTurn()` 立即结束 Turn 并返回确认卡片，零常驻审批 Promise，不阻断缩零）。

## 快速运行（在具备 Node 22+、Java 21+、Maven、Docker 的宿主机上）

```bash
# 1. 运行 DSH Worker 离线冒烟测试（使用内置 mock 持久化与 scripted LLM，无需网络与 API Key）
node --test docs/drafts/scenemill-cloud-agent-poc/dsh-worker/src/test/worker-smoke.test.mjs

# 2. 编译并测试 Java Spring Boot 后端
cd docs/drafts/scenemill-cloud-agent-poc/java-backend
mvn test

# 3. Docker Compose 一键联调（PostgreSQL 16 + Java 后端 + 只读只占 512m 的 DSH Worker）
cd docs/drafts/scenemill-cloud-agent-poc
docker compose up --build -d
bash scripts/verify-e2e.sh
```

Java 后端测试的 Testcontainers 镜像与 Compose 基础镜像都可替换，供无法直连 Docker Hub 的宿主机使用镜像站：

```bash
mvn test -Dscenemill.test.postgres-image=docker.1ms.run/library/postgres:16.13
SCENEMILL_POC_PG_IMAGE=docker.1ms.run/library/postgres:16.13 \
SCENEMILL_POC_NODE_IMAGE=docker.1ms.run/library/node:22-alpine \
SCENEMILL_POC_MAVEN_IMAGE=docker.1ms.run/library/maven:3.9-eclipse-temurin-21-alpine \
SCENEMILL_POC_JRE_IMAGE=docker.1ms.run/library/eclipse-temurin:21-jre-alpine \
  docker compose up --build -d
```

## 实测结果（2026-12-01，本机 macOS / Docker 29.4，Node 24.21 宿主 + 容器内 Node 22.23）

| 验证项 | 结果 |
| --- | --- |
| `node --test dsh-worker/src/test/worker-smoke.test.mjs` | 1/1 通过，覆盖 MCP 工具调用与流式 `text_delta`、`idleEvictMs` 到期后 `activeHandles === 0`、冷恢复后 `generation = 2`、Tier 2 提案帧、**复用活 AgentHandle 的第二个 Turn 仍把 `approval_required` 写入当前响应** |
| `mvn test` | 3/3 通过：`DelegatedTokenServiceTest` 2 项（含 EXTERNAL 越权拒绝）、`AgentPersistenceFencingTest` 1 项（真实 PG 16 + Flyway + `FORCE RLS` + generation CAS fencing） |
| `scripts/verify-e2e.sh` | 通过：健康检查、EXTERNAL 越权 404、Turn 1 MCP 工具调用 + SSE 流式、Turn 2 唯一 `approval_required` 帧、Tenant B 重放 404 |
| 干净 `docker compose up --build -d` 到 E2E 通过 | 约 12 s（依赖镜像已在本机） |
| Worker 镜像大小 | 399 MB（仅复制 `vendor/`、`packages/` 与 `zod` + `@standard-schema/spec` 两个运行时依赖，不再打包 2 GB 的宿主依赖库） |
| Worker 容器约束 | `read_only: true`、`mem_limit: 512m`、`cpus: 1.0`、tmpfs `/tmp` 64 MB |
| Worker RSS（`docker stats`） | 空闲 23–26 MiB；活跃 Turn 峰值 73–78 MiB（上限 512 MiB，约 14–15%）；`IDLE_EVICT_MS` 到期后回落至 25.6 MiB，`/internal/v1/health` 报 `activeHandles: 0` |
| 冷重启恢复 | `docker restart` 后同一 Session 的下一 Turn 从 PG 重放历史（`session/end-seed` 标记重放边界）并在新 seq 上继续，`lastDurableSeq` 正常递增 |
| 流中硬杀（`docker kill -9`） | 已落库事件保留；恢复时 DSH 自动补写 `turn/end { reason: interrupted }`，随后同一 Session 正常续跑；对前端输出类型化 `turn_error { code: WORKER_UNAVAILABLE }` 而非 500 |

### 本轮修复的缺陷

这些是首次实跑才暴露的问题，均已在隔离目录内修复并回归：

1. **Worker 无法在仓库外启动**：`@deepseek-ai/*` 未链接到 `dsh-worker/node_modules`；插件以模块命名空间传给 `ctx.plugin()`，而 Cordis 只接受函数或 `{ apply }` 对象。
2. **持久化句柄不可用**：`HttpSessionPersistence` / `HttpSessionHandle` 使用 `#private` 字段，Cordis 通过代理调用服务方法时私有字段品牌校验失败（`Receiver must be an instance of class ...`）。改为软私有字段，与上游后端一致。
3. **Tier 2 输出 schema 非法**：`required` 列出了未在 `properties` 中声明的字段，工具注册直接抛 `UNSUPPORTED_SCHEMA`。
4. **SSE 流被截断**：`SseEmitter` 完成时以 ASYNC dispatch 重新进入安全链，PoC 认证过滤器被跳过导致 `Access Denied` 且响应已提交，curl 报 18（partial transfer）。按 dispatcher type 放行 ASYNC/ERROR。
5. **`lastDurableSeq` 恒为 null**：读取了不存在的 `agent.session.length`，改用 `agent.session.seq - 1`。
6. **活句柄丢失审批帧**：工具只在创建 AgentHandle 时注册一次，`onProposal` 因此绑定到首个 Turn 的响应；第二个 Turn 复用活句柄时提案帧写进了已关闭的响应。改为每 Turn 绑定 sink。
7. **崩溃时前端收到 500**：Worker 流中途关闭时把 transport 异常抛进 `SseEmitter`，响应已提交后无法再写状态码。改为发送类型化 `turn_error`。
8. **镜像体积与启动竞态**：Worker 镜像曾复制整个 2 GB 依赖库；E2E 脚本在 Worker 监听端口前就发 Turn。分别收敛运行时依赖与加入 Java/Worker 就绪等待。
