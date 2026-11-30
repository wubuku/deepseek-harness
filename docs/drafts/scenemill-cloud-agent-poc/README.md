# SceneMill Lightweight Cloud DSH Agent PoC

> **定位**：完全隔离于 DSH 上游主干（位于 `docs/drafts/scenemill-cloud-agent-poc/`，不修改根目录 `packages/`、`apps/` 或 `pnpm-workspace.yaml`）的端到端工程 PoC，验证 **[研究报告](../dsh-scenemill-lightweight-cloud-agent-research.md)** 提出的核心架构：
> **「Java Spring Boot 全家桶控制面（BFF + RLS + Stateless MCP + 持久网关） ↔ 去 `dsh-base` 极简无头 DSH Worker（内网 HTTP/NDJSON + 状态外置 + 空闲缩零）」**。

## 目录结构

```text
scenemill-cloud-agent-poc/
├── README.md                           # 本说明、架构与实测记录
├── docker-compose.yml                  # 一键拉起 PostgreSQL 16 + Java 后端 + 只读根文件系统 DSH Worker
├── dsh-worker/                         # 裁剪版无头 DSH Worker（零 dsh-base、零本地 FS/Shell/PTY）
│   ├── package.json                    # 独立依赖清单（直接引用 DSH 已构建产物）
│   ├── Dockerfile                      # node:22-alpine 极简镜像（支持 read_only: true）
│   ├── link-workspace-packages.mjs     # 构建/本机软链脚本（仅链接 ~14 个最小运行时包）
│   └── src/
│       ├── index.mjs                   # 极简无头 DSH Worker 启动入口（ESM 直接装配 Cordis 核心插件，无 YAML loader）
│       ├── plugins/
│       │   ├── http-worker.mjs         # 内网 HTTP/NDJSON 服务（/turns, /cancel, /health）+ 墙钟超时 + 并发 409 + 60s 空闲回收
│       │   ├── session-http.mjs        # 外置 SessionPersistence（对接 Java PG+RLS 网关，含心跳续租、fail-closed 租户隔离、generation CAS）
│       │   ├── budget-guard.mjs        # 按 Agent 作用域挂载的 agent/pre-step 步数与工具调用预算守卫
│       │   ├── tool-bridge.mjs         # 按 Turn 作用域动态读取委托令牌的 SceneMill MCP 工具桥 + Tier 2 高成本提案工具
│       │   └── llm-adapters.mjs        # Scripted 离线演示适配器（含 [delay:ms] 钩子）+ OpenAI-Compatible 内网代理适配器
│       └── test/
│           └── worker-smoke.test.mjs   # 离线自动化回归（覆盖多步工具、热句柄令牌刷新、续租心跳、墙钟超时、取消、fail-closed、并发 409、LLM 代理）
├── java-backend/                       # Java 21 / Spring Boot 3.4.5 "全家桶" Maven 项目（对齐 SceneMill）
│   ├── pom.xml                         # Spring Boot 3.4.5 + Web + WebFlux(WebClient) + Security + JPA + Flyway + PG + JJWT + OpenAPI + Testcontainers
│   ├── Dockerfile                      # Temurin Java 21 运行镜像
│   └── src/
│       ├── main/
│       │   ├── java/org/dddml/scenemill/agentpoc/
│       │   │   ├── AgentPocApplication.java
│       │   │   ├── config/             # SecurityConfig, AgentPocProperties
│       │   │   ├── tenant/             # ScenemillPrincipal, TenantGucHelper (事务局部 set_config)
│       │   │   ├── auth/               # DelegatedTokenService (短时窄域 JWT)
│       │   │   ├── persistence/        # AgentPersistenceService (PG+RLS+CAS Fencing+续租), AgentPersistenceController (/renew 等)
│       │   │   ├── mcp/                # StatelessMcpController (/mcp JSON-RPC Streamable HTTP, 域隔离+项目 ACL)
│       │   │   ├── llm/                # InternalLlmProxyController (/internal/agent/llm 鉴权+SSE 代理+计费占位)
│       │   │   └── orchestrator/       # DshWorkerClient (非阻塞流式), AgentSessionController (前端 REST + SSE 中继 + 多副本取消状态)
│       │   └── resources/
│       │       ├── application.yml
│       │       └── db/migration/
│       │           └── V1__init_agent_session_rls.sql  # 三张 RLS 表 + FORCE RLS + 事务局部 GUC 策略
│       └── test/java/org/dddml/scenemill/agentpoc/
│           ├── AgentPersistenceFencingTest.java        # 真实 PG16 + FORCE RLS + 续租 + generation CAS fencing 测试
│           ├── DelegatedTokenServiceTest.java          # 短时窄域令牌与 EXTERNAL 越权拒绝测试
│           └── InternalLlmProxyControllerTest.java     # 内网 LLM 代理 401/200 SSE/502 回归测试
└── scripts/
    └── verify-e2e.sh                   # 端到端硬断言脚本（工具调用、唯一提案帧、lastDurableSeq、LLM 代理、跨租户 404）
```

## 架构验证点

1. **零上游冲突**：全部代码位于 `docs/drafts/scenemill-cloud-agent-poc/`，未改动 DSH 根仓任何源码或 workspace 配置。
2. **去 `dsh-base` 极简化**：`dsh-worker/src/index.mjs` 直接以 ESM 装配 ~13 个 DSH 核心插件与 4 个轻量自研插件，零本地 FS/Shell/PTY/SQLite；容器配置 `read_only: true` + `mem_limit: 512m`。
3. **Java 全家桶控制面**：覆盖 Spring Boot 3.4.5 + Spring Security + WebClient 流式消费 + Flyway PostgreSQL `FORCE RLS` + 事务局部 GUC + generation CAS 租约与心跳续租 + Stateless `/mcp` + 内网 `/internal/agent/llm` 代理 + 前端 SSE 中继。
4. **SceneMill 红线对齐**：
   - 外部调用（Java → DSH Worker）严格在数据库事务外执行；
   - 租约抢占、心跳续租与事件追加全部使用 generation CAS + 主键唯一约束，零 `SELECT ... FOR UPDATE`；
   - 高成本视频生成走 Tier 2 `propose_video_generation`（调用 DSH `exec.concludeTurn()` 立即结束 Turn 并返回确认卡片，零常驻审批 Promise，不阻断缩零）。

## 快速运行（在具备 Node 22+、Java 21+、Maven、Docker 的宿主机上）

```bash
# 1. 运行 DSH Worker 离线回归测试（无网络、无 API Key）
node --test docs/drafts/scenemill-cloud-agent-poc/dsh-worker/src/test/worker-smoke.test.mjs

# 2. 编译并测试 Java Spring Boot 后端（需 JDK 21）
cd docs/drafts/scenemill-cloud-agent-poc/java-backend
mvn clean test -Dscenemill.test.postgres-image=postgres:16

# 3. Docker Compose 一键联调与硬断言验收
cd ..
docker compose up --build -d
bash scripts/verify-e2e.sh
docker compose down -v
```

## 实测基线（2026-12-01，本机 macOS / Docker 29.4，Node 24.21 宿主 + 容器内 Node 22.23）

| 验证项 | 基线结果 |
| --- | --- |
| Worker 镜像大小 | 399 MB（仅复制最小运行时包与 `zod` / `@standard-schema/spec`） |
| Worker 容器约束 | `read_only: true`、`mem_limit: 512m`、`cpus: 1.0`、tmpfs `/tmp` 64 MB |
| Worker RSS（`docker stats`） | 空闲 23–26 MiB；活跃 Turn 峰值 73–78 MiB；`IDLE_EVICT_MS` 到期后回落至 25.6 MiB 且 `activeHandles: 0` |
| 冷重启与硬杀恢复 | `docker restart` / `docker kill -9` 后从 PG 重放历史并补写 `turn/end { interrupted }`，前端收到类型化 `turn_error { code: WORKER_UNAVAILABLE }` |

## 第二轮代码审查加固记录（2026-11-30，待宿主机复跑验证）

1. **租约心跳续租**：新增 `AgentPersistenceService.renewLease()`、`POST /internal/v1/persistence/sessions/{id}/renew`，以及 `HttpSessionHandle` 后台 `.unref()` 续租心跳（默认 10s），防止超过 30s 的长 Turn 被误抢占。
2. **墙钟超时（`maxWallClockMs`）**：`http-worker.mjs` 为每个 Turn 装配 `maxWallClockMs` 定时器，超时触发 `agent.cancel()` + `session/flush` 并返回 `reason: "wall_clock_timeout"`。
3. **移除孤儿 `cordis.patch.yml` 与冗余全局 `budget-guard`**：统一以 `index.mjs` 为唯一装配源，仅保留按 Agent 挂载且按 Turn 动态更新的 `installAgentBudgetGuard`。
4. **严格 fail-closed 租户隔离**：移除 `session-http.mjs` 的 `default-tenant` 静默回退与无作用域 `list()`；`http-worker.mjs` 拒绝跨租户复用缓存句柄（403 `TENANT_MISMATCH`）；`AgentSessionController` 校验既有会话 `projectId` 归属。
5. **并发 Turn 互斥与热句柄令牌刷新**：同一 Session 并发 Turn 返回 409 `SESSION_BUSY`；`tool-bridge.mjs` 改为每 Turn 动态读取 `turnAuthRef.current` 并在 `finally` 清空，避免热句柄复用 Turn 1 的过期令牌。
6. **补齐内网 LLM 代理与多副本取消状态**：新增 `InternalLlmProxyController`（`/internal/agent/llm/v1/chat/completions`，含 401/200 SSE/502）；`cancelTurn` 查询 `findActiveLease` 区分 `ALREADY_IDLE` 与多副本 `409 OWNED_BY_OTHER_WORKER`。
7. **补齐回归测试与 E2E 硬断言**：`worker-smoke.test.mjs` 扩展至 5 个测试套；Java 新增 `InternalLlmProxyControllerTest` 与续租断言；`verify-e2e.sh` 校验工具调用、唯一提案帧、`lastDurableSeq` 递增与 LLM 代理连通性。
