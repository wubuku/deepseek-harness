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
│   ├── stage-runtime.mjs               # 构建期自动推导运行时闭包（32 包 + 2 第三方依赖，替代手工 COPY 清单）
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

# 3. Docker Compose 一键联调、硬断言验收与并发限流压测
cd ..
docker compose up --build -d
bash scripts/verify-e2e.sh
bash scripts/verify-concurrency.sh 4 5
docker compose down -v
```

## 实测基线（2026-12-01，本机 macOS / Docker 29.4，Node 24.21 宿主 + 容器内 Node 22.23）

| 验证项 | 基线结果 |
| --- | --- |
| Worker 镜像大小 | 179 MB（多阶段构建，只复制 `stage-runtime.mjs` 自动推导的 32 个 workspace 包 + 2 个第三方依赖） |
| Worker 容器约束 | `read_only: true`、`mem_limit: 512m`、`cpus: 1.0`、tmpfs `/tmp` 64 MB |
| Worker RSS（`docker stats`） | 空闲 23–26 MiB；活跃 Turn 峰值 73–78 MiB；`IDLE_EVICT_MS` 到期后回落至 25.6 MiB 且 `activeHandles: 0` |
| 冷重启与硬杀恢复 | `docker restart` / `docker kill -9` 后从 PG 重放历史并补写 `turn/end { interrupted }`，前端收到类型化 `turn_error { code: WORKER_UNAVAILABLE }` |

## 第二轮代码审查加固记录（2026-11-30，2026-12-01 宿主机复跑验证）

1. **租约心跳续租**：新增 `AgentPersistenceService.renewLease()`、`POST /internal/v1/persistence/sessions/{id}/renew`，以及 `HttpSessionHandle` 后台 `.unref()` 续租心跳（默认 10s），防止超过 30s 的长 Turn 被误抢占。
2. **墙钟超时（`maxWallClockMs`）**：`http-worker.mjs` 为每个 Turn 装配 `maxWallClockMs` 定时器，超时触发 `agent.cancel()` + `session/flush` 并返回 `reason: "wall_clock_timeout"`。
3. **移除孤儿 `cordis.patch.yml` 与冗余全局 `budget-guard`**：统一以 `index.mjs` 为唯一装配源，仅保留按 Agent 挂载且按 Turn 动态更新的 `installAgentBudgetGuard`。
4. **严格 fail-closed 租户隔离**：移除 `session-http.mjs` 的 `default-tenant` 静默回退与无作用域 `list()`；`http-worker.mjs` 拒绝跨租户复用缓存句柄（403 `TENANT_MISMATCH`）；`AgentSessionController` 校验既有会话 `projectId` 归属。
5. **并发 Turn 互斥与热句柄令牌刷新**：同一 Session 并发 Turn 返回 409 `SESSION_BUSY`；`tool-bridge.mjs` 改为每 Turn 动态读取 `turnAuthRef.current` 并在 `finally` 清空，避免热句柄复用 Turn 1 的过期令牌。
6. **补齐内网 LLM 代理与多副本取消状态**：新增 `InternalLlmProxyController`（`/internal/agent/llm/v1/chat/completions`，含 401/200 SSE/502）；`cancelTurn` 查询 `findActiveLease` 区分 `ALREADY_IDLE` 与多副本 `409 OWNED_BY_OTHER_WORKER`。
7. **补齐回归测试与 E2E 硬断言**：`worker-smoke.test.mjs` 扩展至 6 个测试套；Java 新增 `InternalLlmProxyControllerTest` 与续租断言；`verify-e2e.sh` 校验工具调用、唯一提案帧、`lastDurableSeq` 递增与 LLM 代理连通性。

### 第二轮复跑验证（2026-12-01）

宿主机完整复跑后修正了两处，均已在隔离目录内修复并回归：

- **E2E 的 Turn 3 断言写错**：provider 会把助手文本切成多个 `text_delta` 帧，整句跨帧，`grep` 匹配不到完整句子。改为先拼接所有 `text_delta` 再断言完整文本，并补断言 `turn_ended` 存在。
- **租约丢失时关停挂死**：`drainAndClose()` 逐个 `await #evictSession()`，只要一个句柄释放失败（租约已被接管 / 网关拒绝），异常就会中断循环，HTTP 服务器永不关闭，进程在缩容后继续存活。现改为逐个隔离失败、记录告警，并始终关闭服务器；新增用例 `drainAndClose completes when a handle already lost its lease`。

该缺陷由"回退变红"抽检暴露：注释掉续租心跳后，测试确实变红，但进程额外挂起 40–60 秒才被杀掉，说明错误路径没有被真正覆盖。

| 复跑项 | 结果 |
| --- | --- |
| Worker 离线回归 | 6/6 通过（新增关停用例） |
| `mvn test` | 6/6 通过（Fencing 1 + DelegatedToken 2 + LLM 代理 3） |
| `verify-e2e.sh` | 退出码 0，`E2E smoke passed!`；Turn 1 `lastDurableSeq=15`、Turn 2 = 28（唯一提案帧）、Turn 3 代理文本断言通过、Tenant B 404 |
| Worker RSS | 空闲 27.8–33.8 MiB / 512 MiB（5.4–6.6%） |
| 优雅关停 | `docker restart` 全程 2.4 s，日志出现 `received SIGTERM, draining active sessions...` 后立即重新监听，无挂起 |
| 冷恢复 | 重启后同一 Session 从 seq 43 续跑至 56，历史由 PG 重放 |
| Worker 镜像 | 399 MB |

## 生产硬化（Checkpoint A–D，2026-12-01 宿主机验证）

按 [PRODUCTION-READINESS-PLAN.md](PRODUCTION-READINESS-PLAN.md) 实现并通过宿主机全量实测（V2 迁移 + HS256 真认证 + EPP + 强类型 DTO、持久化与多副本取消硬化、真实 LLM 代理 + 计费账本 + 限流 + Tier 2 CAS + SSE 续传、可观测性 + 精简镜像 + 9 步 E2E）。完整验证数据与修复记录见该文档 §10。

关键实测：Worker 离线回归 7/7；Java 测试 19/19（真实 PG16 + V2 迁移）；`verify-e2e.sh` 9/9 硬断言全绿；两段式并发压测（单租户 429 限流 + 4×5 多租户 20 并发）峰值 RSS 51.41 MiB、回收后 `activeHandles: 0`；SIGTERM 优雅关停 2.2s；硬杀后冷恢复事件链连续；Worker 镜像 179 MB（多阶段构建自动推导闭包，替代手工 COPY 清单——原清单漏掉 19 个传递依赖导致容器启动 `ERR_MODULE_NOT_FOUND`，已修复）。

### 并发限流审查修复轮（2026-12-01）

审查发现单租户并发限流存在 TOCTOU 绕过：限流原本只查 PG 租约，而租约由 Worker 事后写入，突发请求全部绕过 5 并发上限。已改为在派发 Worker 之前用进程内 `ConcurrentHashMap` CAS 原子占坑（`acquireSlotOrThrow`），DB 租约数作 `Math.max` 双重护栏，超限即 429 `RATE_LIMIT_EXCEEDED`；`TurnSlot` 幂等释放覆盖 Worker 流完成/异常、SSE 生命周期与同步异常全部路径。

`verify-concurrency.sh` 重写为两段硬断言：单租户 10 并发必须恰好 ≤5 放行且 ≥1 个 429，空闲回收后同租户 follow-up 必须重新 200（证明槽位零泄漏）；4 租户 × 5 并发 20 Turn 全部完成、峰值 RSS 按单位自适应换算、65s 后 `activeHandles: 0`。

后续微优化（提交 `4dd7105fc6`）：DB 租约快照移出 CAS 循环，每次 claim 只查一次库；槽位释放从 `emitter.onCompletion` 改挂 Worker 流的 `doFinally`，浏览器秒断 SSE 不再提前释放租户容量——实测 5 个 50ms 即断的 Turn 仍持有 5 个槽位（第 6 个请求 429，日志 `localInFlight=5`），Worker 流真实结束后 `localInFlight=0`，60s 空闲回收释放 PG 租约后同租户恢复 200。

**设计决策：不做 cancel-on-disconnect。** 「槽位绑定 Worker 真实流 + 断连不取消」是最终语义，不是待优化项，后续不要再改回"断连即取消"或"断连即释放槽位"：

1. **保护移动端与弱网体验**：`circle-web-app` 与 Safari 场景下，用户发完指令切后台、锁屏或网络抖动导致 SSE 断开是常态。断连即取消会让已完成的推理与工具调用作废，白烧 Token。
2. **防止"秒断重发"绕过限流刷爆账单**：若断连就提前释放 Java 槽位而 Worker 仍在后台跑，异常客户端循环"发请求 → 立刻断开"即可绕过每租户 5 并发上限，打爆 LLM 账单与 Worker 内存。按真实在跑的 Worker Turn 计数才是可靠的防刷底线。
3. **重连与取消各有正交通道，无需耦合**：
   - 断线重连：前端携带 `Last-Event-ID` 调 `GET /api/agent/sessions/{sessionId}/stream?afterSeq=N` 续接在途流，不占新 Turn 槽位；不应自动重放 `POST /turns`（同会话重复 POST 也会被 Worker `409 SESSION_BUSY` 挡住）。
   - 用户主动中止：界面"停止生成"显式调 `POST /api/agent/sessions/{sessionId}/cancel`，多副本通过 PG `cancel_requested_at` + 3 秒心跳协作中止并释放槽位。

实测：Worker 回归 7/7；Java **19/19**（新增 `TurnRateLimitAndBudgetGuardTest`：并发 10 恰好 5 成功/5 拒绝）；E2E 9/9；单租户突发 admitted=5 / rejected=5（拒绝日志 `localInFlight=5 dbActiveLeases=0`）；4×5 并发 20/20 完成、峰值 RSS 58.4 MiB；同租户 follow-up 200。`stage-runtime.mjs` 同步加固：双引号与动态 `import()` 识别、外部包传递依赖递归展开（缺失即 fail-fast）、镜像排除 `src/test`。详细数据见 [PRODUCTION-READINESS-PLAN.md](PRODUCTION-READINESS-PLAN.md) §10。
