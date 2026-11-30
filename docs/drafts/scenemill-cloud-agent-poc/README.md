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
