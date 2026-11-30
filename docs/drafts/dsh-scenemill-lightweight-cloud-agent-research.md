---
description: "面向 SceneMill（星幕 AI，Java 21 / Spring Boot 3.4.5 / PostgreSQL RLS）引入轻量化云端 DeepSeek Harness（DSH）智能助手的架构与集成研究报告：涵盖去 dsh-base 极简无头 Profile、Java 后端与 DSH Worker 集成协议、复用现有 Stateless MCP Server、PG+RLS 外置会话持久化与缩零方案。"
---

# SceneMill 引入轻量化云端 DSH Agent 方案：架构设计与 Java 后端集成研究报告

**研究状态：架构设计与工程集成方案草稿；撰写日期：2026-11-30**

## Summary

本报告针对 **SceneMill（星幕 AI，仓库 `seedance-research`）** 引入云端 AI Agent（智能助手）的工程落地问题，系统评估并设计了 **「去 `dsh-base` 的极简无头 DSH Worker + 状态外置（PostgreSQL + RLS）+ 空闲缩零」** 架构，重点解决 **Java 21 / Spring Boot 3.4.5 后端如何与 Node.js/TypeScript 编写的 DSH 运行时轻量、安全、低成本集成**。

核心结论如下：

1. **为什么该方案高度契合 SceneMill**：SceneMill 的智能助手本质上是**影视创作与制片领域的业务 Copilot**（剧本精修、角色/资产查询、分镜与画布编排、参数诊断、在人工确认后发起音视频生成），它**不需要** Shell、本地文件系统、ripgrep、PTY 或 Docker-in-Docker 沙箱。其 95% 以上的时间处于异步等待 LLM 流式响应或调用内部业务接口的 I/O 态。把高危沙箱剥离后，单个裁剪掉 `dsh-base` 的无头 Node DSH Worker 即可高密度复用数十至上百个并发 Session，并在空闲时缩容到零。
2. **Java 后端与 DSH 的最佳集成方式不是 `dsh-sdk-jsonrpc-server`（stdio），而是内网 Sidecar / 独立容器的 HTTP + NDJSON/SSE 协议**：仓库内现有的 `dsh-sdk-jsonrpc-server` 仅支持 stdio、没有逐会话关闭与提示词取消能力、且 agent 存活至进程退出，不适合多用户交互式 BFF。推荐在极简 DSH Profile 中挂载一个极薄的 Cordis HTTP Worker 插件（`@scenemill/dsh-http-worker`），部署在 SceneMill 现有 `scenemill-net` Docker 内网中，由 Spring Boot `api-server` 作为**唯一控制面与 BFF** 通过内网 HTTP + 流式响应驱动，并将事件中继为前端（`web-studio` / `circle-web-app`）的 SSE。
3. **零重复开发业务工具与权限防线**：SceneMill 已具备生产级 **Stateless Streamable HTTP MCP Server（`/mcp`，18 个能力域、单令牌 80 工具预算）** 以及四层授权（`ScenemillPrincipal` → `UserAuthorityFactory` → `@ProjectScoped` → `scenemill_app` `NOBYPASSRLS` + `FORCE RLS`）。DSH Worker 侧通过 `dsh-mcp-client`（或轻量 HTTP 工具桥）携带由 Java 控制面**按 Turn 动态签发的短时、窄域、用户级委托令牌**回连 `/mcp`，即可 100% 复用现有业务校验、项目 ACL、RLS 隔离与高成本任务红线，绝不在 Node 侧重复写业务逻辑或直连业务表。
4. **状态全外置与安全缩零**：为 DSH 实现基于 SceneMill 现有 PostgreSQL 16（`scenemill-db`）的 `SessionPersistence` 插件（`agent_session`、`agent_session_event`、`agent_session_lease` 三张 RLS 表，采用 generation + fencing token 的纯 CAS 机制，零 `SELECT ... FOR UPDATE`），配合 `dsh-session-checkpoint-policy` 的三道持久化屏障与 `TOOL_OUTCOME_UNKNOWN` 崩溃恢复语义，使 DSH Worker 内存彻底退化为**可丢弃执行缓存**，与 SceneMill“一次确认最多一次 Provider create、未知结果不自动重提”的铁律天然对齐。

## Table of Contents

- [1. 证据边界与双仓现状核对](#1-证据边界与双仓现状核对)
- [2. 整体架构与职责边界](#2-整体架构与职责边界)
- [3. Java Spring Boot 后端与轻量级 DSH 的集成方案](#3-java-spring-boot-后端与轻量级-dsh-的集成方案)
- [4. 去 dsh-base 的极简无头 DSH Profile 设计](#4-去-dsh-base-的极简无头-dsh-profile-设计)
- [5. 工具体系：零重复复用 SceneMill MCP Server 与高成本确认门禁](#5-工具体系零重复复用-scenemill-mcp-server-与高成本确认门禁)
- [6. 状态外置（PostgreSQL + RLS）、Session 所有权与缩零机制](#6-状态外置postgresql--rls-session-所有权与缩零机制)
- [7. LLM 路由、Token 预算与计费对齐](#7-llm-路由token-预算与计费对齐)
- [8. 部署拓扑与资源轻量化估算](#8-部署拓扑与资源轻量化估算)
- [9. 分阶段实施路线与验收门禁](#9-分阶段实施路线与验收门禁)
- [10. 已知风险、明确不做项与源码锚点](#10-已知风险明确不做项与源码锚点)

---

## 1. 证据边界与双仓现状核对

本报告严格区分**双仓已验证源码事实**与**面向 SceneMill 的目标设计建议**。所有判断均基于 2026-11-30 的双仓 checkout（`deepseek-harness` 与 `seedance-research`），未执行端到端压测或新建容器实测。

### 1.1 SceneMill（`seedance-research`）已具备的工程底座与硬约束

| 维度 | 现状事实（源码/权威文档锚点） | 对云端 Agent 方案的直接影响 |
|---|---|---|
| **后端与部署拓扑** | Java 21 / Spring Boot 3.4.5（`ScenemillApplication`），Docker 单机部署在 `scenemill-net`（`scenemill-platform:8080` + `scenemill-db:5432` PG16 + 可选 `spring-ai-rag:18084`），前置 nginx 已配 `proxy_buffering off` 与 SSE token 脱敏（[DEPLOYMENT.md](file:///Users/yangjiefeng/.hermes/workspace/seedance-research/docs/DEPLOYMENT.md)） | DSH Worker 可直接作为 `scenemill-net` 上的一个内网容器（仅监听容器内网端口，不暴露公网）接入，零基础设施改造即可走通 SSE 流式推送 |
| **身份与四层授权** | 不可变 `ScenemillPrincipal`（`@CurrentActor`）+ `UserAuthorityFactory` + `@ProjectScoped` 项目切面 + `scenemill_app`（`NOBYPASSRLS`）`FORCE RLS` + 事务局部 GUC `app.current_tenant_id`；支持 `embedded`（Bearer JWT + HttpOnly refresh）与 `external`（UniAuth BFF Cookie + CSRF）（[IDENTITY-AND-AUTH.md](file:///Users/yangjiefeng/.hermes/workspace/seedance-research/docs/IDENTITY-AND-AUTH.md)） | 浏览器前端绝不直连 DSH Worker；必须经 Spring Boot 认证与项目鉴权后再由 Java 驱动 DSH，确保 `embedded`/`external` 双模式与 `EXTERNAL` 外部协作者隔离完全一致 |
| **MCP Server 能力面** | 已实现 `STATELESS` Streamable HTTP MCP Server（`/mcp`），18 个能力域按需开关（`SCENEMILL_MCP_DOMAIN_*`），单令牌可见工具数上限 80（`SCENEMILL_MCP_TOOL_BUDGET_MAX`），支持 PAT 与 OAuth，自带 `scenemill_capabilities_list` 等自检工具（[MCP-ONBOARDING.md](file:///Users/yangjiefeng/.hermes/workspace/seedance-research/docs/MCP-ONBOARDING.md)） | **最大工程红利**：DSH 侧无需重写任何业务 CRUD 或鉴权逻辑，通过短时窄域令牌直接调用 `/mcp`，即可按场景组合工具集（且天然避开 80 工具上限和 Token 税） |
| **LLM 路由与计费** | `ChatModelRegistry` + `AiModelIdentityRegistry` + `MultiProviderLlmService` 统一管理 `doubao` / `deepseek` / `minimax` 与 DB 实时生效的 `llm_model.default_for_purpose`；计费走 `BillingOutboxService`（`100 credits = 1 CNY`），禁止业务路径直接改 `credit_accounts`（[ARCHITECTURE.md](file:///Users/yangjiefeng/.hermes/workspace/seedance-research/docs/ARCHITECTURE.md)） | DSH Worker 不应持有散落的明文上游 Key；中长期应通过 Java 内部 LLM 代理走统一 `public-model-id` 与计费账本 |
| **核心工程红线** | (1) 外部 I/O（含 LLM/HTTP）严禁位于数据库事务内；(2) 默认 CAS，禁止新增 `SELECT ... FOR UPDATE`；(3) 高成本媒体任务“一次用户确认最多一次 Provider create”，失败/未知（`SUBMIT_UNKNOWN`）严禁自动重提（[AGENTS.md](file:///Users/yangjiefeng/.hermes/workspace/seedance-research/AGENTS.md)） | Java 调用 DSH 必须在事务外异步/流式执行；Session 租约必须用 generation CAS 而非悲观锁；高成本生成工具必须经人类审批门禁且禁用自动重试 |

### 1.2 DSH（`deepseek-harness`）可复用的核心内核能力与限制

| 维度 | DSH 已有机制（源码锚点） | 在本方案中的用法 |
|---|---|---|
| **极简组合先例** | [`dsh-sdk-minimal`](../../packages/bundle/sdk-minimal/cordis.patch.yml) 不继承 `dsh-base`，用单份显式 `insert` 清单构建极小 Cordis 树 | 照此模式新建 `scenemill-cloud-agent` 独立 Profile，彻底剥离 Web/settings/HMR/本地 fs/Shell/ripgrep/PTY/subagent |
| **Agent Loop 与扩展点** | [`dsh-agent-loop`](../../packages/core/agent-loop/README.zh.md) 提供 `ctx.agents.create()`/`resume()`、`agent/pre-step`、`agent/request`、`agent/assistant-stream`、`agent/turn-stopping`、`maxParallelToolCalls` 与协作式 `agent.cancel()` | 用 `agent/pre-step` 实现整轮步数与预算熔断；用 `agent/assistant-stream` 推送实时 Token 增量；用 `resume()` 恢复外置会话 |
| **持久化与检查点 Seam** | [`dsh-session-persistence`](../../packages/session/session-persistence/src/index.ts)（5 个服务方法 + `SessionHandle`）与 [`dsh-session-checkpoint-policy`](../../packages/session/session-checkpoint-policy/README.zh.md)（3 道 fail-closed 屏障 + `TOOL_OUTCOME_UNKNOWN`） | 替换 JSONL 后端为 PG/HTTP 远程后端，直接继承“工具执行前落盘、崩溃后未知结果绝不自动重试”的恢复纪律 |
| **MCP 客户端桥接** | [`dsh-mcp-client`](../../packages/mcp/mcp-client/README.zh.md) 支持 `streamable-http`、每 Agent 独立作用域、`createMcpToolDefinition` 适配与图片块投影 | 复用 `createMcpToolDefinition` 构建每 Turn 携带动态委托令牌的 SceneMill 工具桥，避免全局静态配置跨租户串用 |
| **已知限制** | `dsh-sdk-jsonrpc-server` 仅支持 stdio 且无逐会话关闭/取消；`agent-loop` 无内置 `maxSteps`/`maxWallClockMs`；Cordis scope 不是恶意代码隔离边界 | 不采用 stdio JSON-RPC，改用内网 HTTP/SSE 插件；步数/超时由自定义插件 + Java 监督层兜底；禁止租户提交任意代码/动态 Cordis 插件 |

---

## 2. 整体架构与职责边界

### 2.1 三层解耦架构图

```text
┌────────────────────────────────────────────────────────────────────────────┐
│  前端（web-studio 桌面端 / circle-web-app 移动端 — 纯 UI-only，零 Worker）    │
│  · 复用现有 authStore (BEARER / COOKIE + CSRF) & SSE Ticket 通道             │
└───────────────────────────────────┬────────────────────────────────────────┘
                                    │ HTTPS (nginx proxy_buffering off)
                                    ▼
┌────────────────────────────────────────────────────────────────────────────┐
│  Control Plane & BFF：SceneMill api-server (Java 21 / Spring Boot 3.4.5)   │
│  ├── AgentSessionController    鉴权(@CurrentActor/@ProjectScoped) + SSE中继  │
│  ├── AgentTurnOrchestrator     租约调度、预算/超时监督、人工审批确认、事务外编排 │
│  ├── AgentDelegatedTokenIssuer 签发短时(如5min)、单用户、窄域 MCP 委托令牌     │
│  ├── AgentPersistenceGateway   (可选)供 DSH 回调的 PG+RLS 会话存储内部 API    │
│  ├── Scenemill MCP Server (/mcp, STATELESS Streamable HTTP, 18 能力域)      │
│  └── Internal LLM Proxy (/internal/agent/llm) 统一路由 + BillingOutbox 记账  │
└──────────────┬───────────────────────────────────────────▲─────────────────┘
               │ Docker 内网 (scenemill-net)               │ 携带短时委托令牌
               │ POST /internal/v1/turns (NDJSON/SSE)      │ 调 /mcp & /internal/llm
               │ POST /internal/v1/sessions/{id}/cancel    │ (全链路过 RLS + ACL)
               ▼                                           │
┌────────────────────────────────────────────────────────────────────────────┐
│  Execution Plane：scenemill-dsh-worker (Node 22/24 Alpine, 去 dsh-base)     │
│  ├── @scenemill/dsh-http-worker     内网 HTTP/NDJSON 入口 + 空闲 Drain 探针  │
│  ├── dsh-agent-loop + dsh-tools + dsh-system-prompt + dsh-compaction-basic │
│  ├── dsh-session-checkpoint-policy  模型前/工具前/步前 3 道 fail-closed 屏障  │
│  ├── @scenemill/dsh-budget-guard    agent/pre-step 步数与 Token 预算熔断     │
│  ├── @scenemill/dsh-tool-bridge     按 Turn 作用域挂载 SceneMill MCP 工具    │
│  └── @scenemill/dsh-session-pg      外置 SessionPersistence (PG/HTTP + CAS)│
│  [零本地 Shell · 零本地 FS · 零 ripgrep · 零 PTY · 零磁盘会话状态 · 空闲缩零] │
└───────────────────────────────────┬────────────────────────────────────────┘
                                    │ (可选直连或经 Java Gateway)
                                    ▼
┌────────────────────────────────────────────────────────────────────────────┐
│  权威存储：scenemill-db (PostgreSQL 16 + ENABLE/FORCE RLS)                  │
│  ├── 既有业务表 (~150 张租户表：project, storyboard_panel, character...)     │
│  └── 新增 Agent 表 (同享 scenemill_app + GUC app.current_tenant_id 隔离)：   │
│      · agent_session           会话元信息、归属项目、Preset、状态            │
│      · agent_session_event     不可变追加日志 (session_id, seq, payload)     │
│      · agent_session_lease     单写者租约 (worker_id, generation, expires)   │
└────────────────────────────────────────────────────────────────────────────┘
```

### 2.2 明确的职责切分（Java vs DSH）

| 职责领域 | 归属方 | 关键设计原因 |
|---|---|---|
| 用户登录、Cookie/JWT/CSRF 校验、`ScenemillPrincipal` 对账 | **Java (`api-server`)** | 复用现有 `SecurityConfig`、`SecurityIdentityAssembler`、`security_version` 即时撤权 |
| 租户隔离（RLS GUC）、`@ProjectScoped` 项目 ACL、外部协作者拦截 | **Java (`api-server`) + PG RLS** | DSH 无租户授权概念；任何业务读写经 `/mcp` 回流 Java 自动享受全套防线 |
| Agent Loop、Prompt 组装、多步 Tool Calling、上下文压缩 | **Node (`scenemill-dsh-worker`)** | DSH 核心强项；避免在 Java 中重写复杂的多步流式工具循环与 KV-Cache 友好裁剪 |
| 会话事件持久化、单写者 Fencing、崩溃后 `TOOL_OUTCOME_UNKNOWN` 修复 | **DSH 内核协议 + PG 存储** | DSH 负责语义（`interruptedTurnClosers`、checkpoint 屏障）；PG 负责物理持久与 generation CAS |
| 实时流式推送到浏览器、断线重连与取消转发 | **Java SSE 中继 + DSH 协作取消** | 复用 SceneMill 现有 `SseTokenService`、nginx `proxy_buffering off` 与 access log 脱敏 |
| 昂贵媒体生成（视频/图片/音乐）二次确认与计费 | **Java 控制面 + DSH 工具审批中断** | 守住“一次用户确认最多一次 Provider create”与 `BillingOutboxService` 红线 |

---

## 3. Java Spring Boot 后端与轻量级 DSH 的集成方案

这是本方案最核心的工程决策。Java 与 Node.js DSH 跨语言集成有三条候选路径，结合仓库源码事实对比如下：

### 3.1 三种集成模式对比与选型结论

| 维度 | 方案 A：Java `ProcessBuilder` 拉起 `dsh-sdk-jsonrpc-server` (stdio) | **方案 B：内网 Sidecar / 独立容器 + 薄 HTTP/NDJSON Cordis 插件（推荐）** | 方案 C：引入 Kafka/Redis Stream 异步消息队列解耦 |
|---|---|---|---|
| **逐会话释放与取消** | **硬伤**：[`dsh-sdk-jsonrpc-server`](../../packages/sdk/server/README.zh.md#known-limitations-and-deferred-work) 明确没有逐会话关闭或提示词取消方法，Agent 存活至进程退出 | **完整支持**：HTTP 插件直接调用 `AgentHandle.dispose()` 与 `agent.cancel()`，支持随时中止生成并立即释放内存 | 支持，但取消信号需额外走广播通道，延迟高 |
| **实时流式响应（首字延迟）** | 需 Java 自管子进程 stdin/stdout 分帧与粘包，且 stdout 极易被意外日志污染 | **原生契合**：Spring Boot `WebClient`（SceneMill 已内置 Apache HttpClient 5 HTTP/1.1）直连消费 NDJSON/SSE 流，零中间件延迟 | 需经 Broker 转发，运维链条变长 |
| **多租户与资源隔离** | 子进程绑定在 Java JVM 容器内，Node OOM 或僵尸进程会影响主 JVM 容器，且难以独立限额 | **独立容器限额**：在 `scenemill-net` 下单独分配 `--memory=512m --cpus=1`，崩溃重启完全不拖垮 `scenemill-platform` | 同 B，但引入额外中间件容器 |
| **缩零与水平扩展** | 无法跨容器池化 | 单机 Docker 下常驻 1 个极轻容器（空闲 ~60–100 MB），或按需拉起；上 K8s/Knative/Cloud Run 后可直接配置原生缩零 | 需维护常驻消费者与 Broker，反而不够轻 |
| **开发与运维复杂度** | 中（Java 子进程生命周期管理脆弱） | **最低**：仅需 1 个 ~250 行 TS 的 Cordis 插件 + Java 侧 1 个 `DshWorkerClient` | 高（破坏 SceneMill 单机 ECS 极简部署原则） |

**结论：采用方案 B（内网独立轻量容器 + 薄 HTTP/NDJSON Cordis 插件）。**

### 3.2 内网通信协议设计（Java `DshWorkerClient` ↔ `@scenemill/dsh-http-worker`）

DSH Worker 在 Docker 内网 `scenemill-net` 上监听 `http://scenemill-dsh-worker:3100`（不映射宿主机公网端口），使用预共享内网密钥（`X-Internal-Worker-Secret`，或 mTLS）与 Java 通信。只暴露 **4 个极简内网端点**：

| 端点 | 方法 | 职责与语义 |
|---|---|---|
| `/internal/v1/turns` | `POST` | 启动或恢复指定 `sessionId` 并执行一轮 Turn，响应 `application/x-ndjson`（或 `text/event-stream`）流式推送增量与终态 |
| `/internal/v1/sessions/{sessionId}/cancel` | `POST` | 触发协作式取消（调用活跃 `agent.cancel()`），并等待当前 Turn 安全收尾与 `flush()` |
| `/internal/v1/sessions/{sessionId}/approve` | `POST` | 提交人类对挂起高危工具（如视频生成）的批准/拒绝决策（见第 5.3 节） |
| `/internal/v1/health` | `GET` | 返回 `{ status, activeTurns, activeHandles, rssBytes, idleSinceMs }`，供 Java 控制面或编排层做健康检查与缩零判断 |

#### `POST /internal/v1/turns` 请求载荷示例

```json
{
  "requestId": "req_01J...",
  "tenantId": "tenant_abc",
  "userId": "user_123",
  "projectId": "proj_456",
  "sessionId": "sess_789",
  "preset": "script_copilot",
  "ownerGeneration": 4,
  "prompt": {
    "text": "帮我检查第 3 集里林小婉的对白风格，并找出缺参考图的角色",
    "attachments": []
  },
  "delegatedAuth": {
    "mcpEndpoint": "http://scenemill-platform:8080/mcp",
    "mcpToken": "eyJ...<5分钟短时窄域令牌>",
    "allowedDomains": ["script", "storyboard", "character"],
    "llmProxyUrl": "http://scenemill-platform:8080/internal/agent/llm",
    "llmToken": "eyJ...<同Turn短时内部凭据>"
  },
  "budget": {
    "maxSteps": 12,
    "maxToolCalls": 24,
    "maxWallClockMs": 120000
  }
}
```

#### NDJSON 流式返回帧（DSH Worker → Java → 前端 SSE）

DSH 插件订阅 `agent/assistant-stream`（实时增量）与 `session/event`（已提交事实），向外输出精简的 6 类事件帧：

1. `{"type":"turn_started","sessionId":"...","turnId":"...","seq":12}`
2. `{"type":"text_delta","delta":"已检查第 3 集..."}`（瞬态文本增量，来自 `agent/assistant-stream`）
3. `{"type":"tool_call","callId":"call_1","name":"mcp__scenemill__character_list","args":{...}}`
4. `{"type":"tool_result","callId":"call_1","status":"ok","summary":"..."}`
5. `{"type":"approval_required","approvalId":"apr_1","action":"video_submit","preview":{...}}`（高危工具暂停点，见第 5.3 节）
6. `{"type":"turn_ended","reason":"completed","lastDurableSeq":19,"usage":{"inputTokens":4200,"outputTokens":860}}`

### 3.3 Java Spring Boot 侧的非事务编排与 SSE 中继（严格遵守 SceneMill 红线）

严格遵守 SceneMill [`AGENTS.md` 红线 #2](file:///Users/yangjiefeng/.hermes/workspace/seedance-research/AGENTS.md)（外部调用严禁在数据库事务内）与多租户 GUC 铁律：

1. **短准备事务（`prepareTurn`）**：
   - 在 `AgentSessionController` 中经 `@CurrentActor` 和 `@ProjectScoped` 校验用户对目标 `projectId` / `sessionId` 的权限（此时 `TenantContextFilter` 已绑定 `tenantId`）。
   - 在独立短事务中：校验/创建 `agent_session` 记录、通过 CAS 推进 `agent_session_lease` 的 `owner_generation`、验证用户余额非负（参考报价不阻断原则），**立即提交并释放数据库连接**。
2. **无事务外部流式调用（`executeTurnStream`）**：
   - 事务外签发 5 分钟短时 `delegatedAuth` 令牌（仅绑定当前 `tenantId`、`userId`、`projectId`、`sessionId` 与允许的 MCP 能力域）。
   - 使用非阻塞 `WebClient`（复用 SceneMill 已验证的 Apache HttpClient 5 HTTP/1.1 连接池，关闭库级自动重试）调用 `http://scenemill-dsh-worker:3100/internal/v1/turns`，将收到的 NDJSON 帧实时推送到前端 `SseEmitter`（或 `Flux<ServerSentEvent<?>>`）。
   - **前端断线处理**：浏览器关闭或网络中断触发 `SseEmitter.onCompletion/onTimeout` 时，**区分“用户主动点停止”与“浏览器意外断线”**——主动停止才调 `/cancel`；意外断线允许 Turn 继续跑完并持久化到 PG，用户刷新后通过 `GET /api/agent/sessions/{id}/events?afterSeq=...` 续接。
3. **短收尾事务（`finalizeTurn`）**：
   - 收到 `turn_ended` 后，在事务外校验结果，再开独立短事务（显式恢复 `TenantContext` 后执行）：更新 `agent_session.last_seq` 与 `updated_at`，写入 `BillingOutboxService` 记账事件（如有独立 Agent 计费），释放或刷新租约。
   - **严禁在 `AFTER_COMMIT` 同步监听器中读 RLS 表**；任何异步后处理统一走 `@Async("asyncTaskExecutor")` + 显式 `TenantContext` 传递。

---

## 4. 去 `dsh-base` 的极简无头 DSH Profile 设计

### 4.1 为什么必须抛弃 `dsh-base`？

[`@deepseek-ai/dsh-base`](../../packages/bundle/base/README.zh.md) 是面向通用本地编码智能体（Web / CLI / Desktop）的大全套基础层，默认拉起文件读写、沙箱、ripgrep、Bash/PowerShell、PTY 终端、Web 搜索/抓取、subagent、jobs、settings、托管凭据、插件管理器、HMR 和 OTel 遥测。这些模块在 SceneMill 云端智能助手中不仅**完全无用**，还会带来三类额外负担：

- **内存与冷启动负担**：加载大量本地原生/子进程依赖和无关插件树。
- **Token 税与提示词污染**：默认注入“编码助手身份”、当前工作目录和十余个本地工具 schema，既浪费首轮输入 Token，又容易诱导模型去调用不存在的本地文件或 Shell。
- **攻击面扩大**：本地文件系统与子进程能力若留在云端进程中，一旦出现提示词注入即构成高危逃逸面。

### 4.2 极简独立 Profile 清单（`scenemill-cloud-agent`）

参照 [`packages/bundle/sdk-minimal/cordis.patch.yml`](../../packages/bundle/sdk-minimal/cordis.patch.yml) 的**独立组合树模式**（不叠 `dsh-base`，单一 `insert` 块拥有全部配置行），并遵守 DSH `verify-application-entrypoints` 规则（仍通过具名 `dsh --profile scenemill-cloud-agent` 启动，不绕过启动器）：

| 类别 | 保留 / 新增插件 | 刻意剔除（相比 `dsh-base` 与 `sdk-minimal`） |
|---|---|---|
| **应用入口** | `@scenemill/dsh-http-worker`（自研薄 HTTP/NDJSON 插件，~250 行） | `dsh-web-app`、`dsh-sdk-jsonrpc-server`、`dsh-acp-app`、`dsh-hmr`、`dsh-plugin-manager` |
| **Agent 核心** | `cordis-plugin-timer`、`dsh-llm`、`dsh-llm-retry`、`dsh-session`、`dsh-session-projection`、`dsh-system-prompt`、`dsh-tools`、`dsh-agent`、`dsh-agent-loop` | `dsh-jobs-local`、`dsh-subagent`、`dsh-todo`、`dsh-plan`、`dsh-goal`、`dsh-schedule`（按需二期再开） |
| **上下文与预算** | `dsh-token-meter`、`dsh-compaction-basic`、`@scenemill/dsh-budget-guard`（监听 `agent/pre-step` 限制步数/Token） | `dsh-working-directory`、`dsh-tool-working-directory`、`dsh-agent-instructions`、`dsh-skill-filesystem` |
| **持久化与检查点** | `@scenemill/dsh-session-pg`（自定义 `ctx.sessionPersistence`）+ `dsh-session-checkpoint-policy` | `dsh-session-persistence-jsonl`、`dsh-storage-sqlite`、`dsh-attachment-local`、`dsh-credentials`、`dsh-settings` |
| **模型与工具** | `@scenemill/dsh-llm-proxy`（指向 Java 内部 LLM 代理，或 `dsh-llm-deepseek-api-key`）+ `@scenemill/dsh-tool-bridge`（按 Turn 动态桥接 SceneMill `/mcp`） | `dsh-fs-local`、`dsh-sandbox-local`、`dsh-subprocess-local`、`dsh-terminal`、`dsh-tool-bash-persistent`、`dsh-tool-fs`、`dsh-tool-fs-search`（ripgrep）、`dsh-web` |

**效果对比**：整棵 Cordis 树从 `dsh-base` 的数十个重量级插件收敛到 **~14 个纯内存/纯异步核心插件**，进程内**零原生 addon（无 `flock` C++ 扩展、无 PTY、无 SQLite native binding）、零子进程 spawn、零磁盘状态目录**，系统提示词纯净面向影视创作，无任何“软件工程师/当前目录”残留。

---

## 5. 工具体系：零重复复用 SceneMill MCP Server 与高成本确认门禁

### 5.1 为什么不把静态 `dsh-mcp-client` 配在根 Context 上？

DSH 自带的 `dsh-mcp-client` 配置项适合单用户静态 Token 场景；但在 SceneMill 多租户场景中，每个用户、每个项目、每个角色（`ADMIN` / `PRODUCER` / `EXTERNAL`）的权限完全不同，绝不能让多个租户共享同一个静态 MCP 令牌。

正确做法是**复用 `dsh-mcp-client` 导出的 `createMcpToolDefinition(ctx, options)` 适配函数**（见 [`packages/mcp/mcp-client/README.zh.md`](../../packages/mcp/mcp-client/README.zh.md)），在每个 Agent 创建或恢复时的 `setup(agentCtx, agent)` 钩子内，将工具注册**限定在单 Agent 作用域（`agentCtx`）**：

- 每次 Turn 开始，Java 控制面将本次签发的短时 `delegatedAuth.mcpToken` 注入该 Agent 的执行上下文（只存在内存，**绝不写入 `SessionEvent` 日志**，防止 Token 落盘或进入模型上下文）。
- 业务工具调用走 SceneMill 现有的 `STATELESS` Streamable HTTP `/mcp` 端点（因为是 `STATELESS`，每次 HTTP 请求独立验权、独立建立 `ScenemillPrincipal` 和 `TenantContext` GUC，天然无跨用户连接污染风险）。
- 工具列表按 **Preset 领域切片** 挂载，严格控制单次会话的工具数量：

| SceneMill Agent Preset | 绑定的 MCP 能力域（参考 [MCP-ONBOARDING.md §7.3](file:///Users/yangjiefeng/.hermes/workspace/seedance-research/docs/MCP-ONBOARDING.md)） | 预计工具数 | 典型用途 |
|---|---|---|---|
| `script_copilot`（剧本与角色助手） | `script` + `character`（只读/草稿） | ~20–30 | 剧本精修、对白一致性检查、角色设定与缺失素材排查 |
| `storyboard_director`（分镜编排助手） | `storyboard` + `reference`（或窄组合） | ~40–55 | 分镜提示词优化、首尾帧互斥检查、镜头接力依赖梳理 |
| `canvas_assistant`（画布创作助手） | `canvas-core` + 精选只读查询 | ~30–45 | 画布节点编排、素材挑选、参考图复用 |

> **关键优化**：SceneMill MCP 自身已有 `SCENEMILL_MCP_TOOL_BUDGET_MAX=80` 的硬预算。按 Preset 拆分到 20–50 个精选工具，既绕开了 `{core, canvas-core}` 超 80 工具签不出的限制，也大幅降低了每步 LLM 请求的 schema Token 税。

### 5.2 短时委托令牌（Delegated MCP Token）的安全设计

Java 控制面签发给 DSH Worker 的 `mcpToken` 必须满足五条安全约束：

1. **短生命周期**：TTL 3–5 分钟，仅覆盖单次 Turn；跨步长耗时 Turn 可由 Worker 向 Java 续签或限定在单 Turn 窗口内。
2. **严格降权范围**：Claim 显式锁定 `tenantId`、`userId`、`securityVersion`、`projectId`、`allowedDomains` 和 `actingVia=dsh_agent`，**严禁赋予跨项目或平台管理员权限**。
3. **每次工具调用重验 DB 状态**：进入 `/mcp` 时经 SceneMill 现有 `SecurityIdentityAssembler` 对账 `ACTIVE` 状态与 `securityVersion`，用户被停用或改密后毫秒级失效。
4. **凭据不进日志与模型上下文**：DSH 侧在调用工具前剥离认证头，确保 `tool/call` 与 `tool/result` 日志中绝不出现 `Authorization` Header 或签名 URL。
5. **外部协作者（`EXTERNAL`）自动受控**：令牌携带原用户的 `userId`，进入 `/mcp` 后自动命中 `@ProjectScoped` 与 `project_access_grant` 校验，越权统一返回 404。

### 5.3 高成本媒体生成的人工确认门禁（守住 SceneMill 红线 #4）

SceneMill 有一条不可逾越的业务红线：**“高成本任务（视频/图片/音乐生成）：一次用户确认最多一次 Provider create；失败或 `SUBMIT_UNKNOWN` 严禁自动重提。”**

因此，在 DSH 工具层必须对**只读/草稿修改类工具**与**高成本外部计费提交类工具**做硬分层：

- **Tier 1（自动执行）**：只读查询（剧本、分镜、角色、模型目录、余额）、非计费草稿编辑（修改提示词文本、分镜备注）。
- **Tier 2（必须人类显式确认，绝不自动调用 Provider create）**：发起视频生成、图片生成、音乐生成、批量提交。
  - **推荐落地方式（无常驻 Promise 阻塞，对缩零最友好）**：不让 Worker 进程挂着内存 Promise 死等用户点按钮（否则会阻碍缩零且重启丢状态）。而是把 Tier 2 工具设计为 **“生成待确认动作草案（Action Proposal）”** 工具——工具返回结构化的 `approval_required` 提案（包含目标分镜 ID、参数、`public-model-id`、预估 credits 和幂等键 `proposalId`），当前 Agent Turn **立即优雅结束（`turn/end`）**，Worker 即可释放内存甚至缩零。
  - 前端在聊天卡片中渲染“确认生成”按钮；用户点击后，**直接调用 SceneMill 现有带二次确认的业务 API**（如 `acceptDirectSubmission` / `acceptBatch`），或回调 Java 后把“用户已确认执行，任务 ID 为 xxx”作为新一条 `user/message` 送入下一轮 Turn。
  - **优势**：既 100% 守住“一次用户确认最多一次 Provider create”，又彻底消除了 [dsh-cloud-saas-agent-research.md](dsh-cloud-saas-agent-research.md) 中提到的“阻塞式审批 Promise 无法跨进程迁移、阻碍 Worker 缩零”的难题。

---

## 6. 状态外置（PostgreSQL + RLS）、Session 所有权与缩零机制

### 6.1 PostgreSQL 表结构设计（对齐 SceneMill RLS 与无悲观锁规范）

复用现有 `scenemill-db`（PostgreSQL 16），新增三张租户表并登记进 [`RlsTenantTableCatalog.java`](file:///Users/yangjiefeng/.hermes/workspace/seedance-research/api-server/src/main/java/org/dddml/scenemill/config/RlsTenantTableCatalog.java)，启用 `ENABLE + FORCE ROW LEVEL SECURITY`（策略基于 `tenant_id = current_setting('app.current_tenant_id', true)`），确保 [`StartupRlsVerifier`](file:///Users/yangjiefeng/.hermes/workspace/seedance-research/api-server/src/main/java/org/dddml/scenemill/config/StartupRlsVerifier.java) 五重启动门禁全绿：

```sql
-- 1. 会话元信息与 Header（对应 DSH SessionHeader）
CREATE TABLE agent_session (
    id              VARCHAR(64)  PRIMARY KEY,          -- DSH SessionId
    tenant_id       VARCHAR(64)  NOT NULL,
    project_id      VARCHAR(64)  NOT NULL,
    owner_user_id   VARCHAR(64)  NOT NULL,
    preset          VARCHAR(64)  NOT NULL,
    format_version  INTEGER      NOT NULL,             -- DSH SESSION_FORMAT_VERSION
    header_json     JSONB        NOT NULL,             -- 不可变 SessionHeader
    inherited_count INTEGER      NOT NULL DEFAULT 0,   -- fork 继承前缀长度
    last_seq        INTEGER      NOT NULL DEFAULT -1,  -- 已提交最大连续 seq
    revision        BIGINT       NOT NULL DEFAULT 0,   -- 单调递增 revision token
    status          VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_agent_session_tenant_project ON agent_session (tenant_id, project_id, updated_at DESC);

-- 2. 不可变追加事件日志（对应 DSH SessionEvent，连续 seq 从 0 起）
CREATE TABLE agent_session_event (
    session_id      VARCHAR(64)  NOT NULL REFERENCES agent_session(id) ON DELETE CASCADE,
    tenant_id       VARCHAR(64)  NOT NULL,
    seq             INTEGER      NOT NULL,
    event_type      VARCHAR(64)  NOT NULL,             -- turn/start, user/message, tool/call...
    payload_json    JSONB        NOT NULL,             -- 完整无损 SessionEvent
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (session_id, seq)                      -- 唯一约束天然防重、保连续
);

-- 3. 单写者租约与 Fencing 代际表（纯 CAS，零 SELECT ... FOR UPDATE）
CREATE TABLE agent_session_lease (
    session_id      VARCHAR(64)  PRIMARY KEY REFERENCES agent_session(id) ON DELETE CASCADE,
    tenant_id       VARCHAR(64)  NOT NULL,
    owner_worker_id VARCHAR(128) NOT NULL,
    generation      BIGINT       NOT NULL DEFAULT 1,   -- Fencing token，每次接管单调 +1
    lease_expires_at TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
```

### 6.2 DSH `SessionPersistence` 契约到 PG/HTTP 后端的精确映射

DSH Worker 侧的 `@scenemill/dsh-session-pg` 实现 [`SessionPersistence`](../../packages/session/session-persistence/src/index.ts) 与 [`SessionHandle`](../../packages/session/session-persistence/src/handle.ts) 接口。

**关于存储访问路径的建议**：**优先让 DSH Worker 通过内网 HTTP 调用 Java 的 `AgentPersistenceGateway`（而非 Node 直连 PG）**。原因有三：
1. **统一 RLS 与连接池守卫**：所有 SQL 都经过 Java 现有的 `TenantAwareConnectionProvider`（`scenemill_app` `NOBYPASSRLS` + 事务局部 `set_config`）与 Hikari 4 不变量，避免 Node 侧另建 PG 连接池引发 GUC 泄露或超占 PG 连接数；
2. **零 Flyway/Schema 漂移**：表结构、RLS 策略、审计与清理完全归 Java/Flyway 统一管理；
3. **批处理开销极低**：DSH 写路径自带批处理窗口（见 [`session-persistence` README](../../packages/session/session-persistence/README.zh.md)），每步仅在 `session-checkpoint-policy` 的 3 个屏障（模型请求前、顶层工具执行前、下步派生前）触发一次 `flush()`，单轮对话仅约 3–6 次内网小批量 HTTP 写入（局域网延迟 < 2 ms）。

#### 接口方法与 Fencing 校验映射

| DSH 接口方法 | 底层 PG + CAS 语义 | 失败与错误映射 |
|---|---|---|
| `create(header)` | 插入 `agent_session` + 插入 `agent_session_lease (generation=1, lease_expires_at=now+30s)` | 主键冲突 → 抛 `SessionAlreadyExistsError` |
| `open(id, 'write')` | 原子 CAS 抢占租约：`UPDATE agent_session_lease SET owner_worker_id=:w, generation=generation+1, lease_expires_at=now+30s WHERE session_id=:id AND (lease_expires_at < now() OR owner_worker_id=:w) RETURNING generation` | 0 行更新 → 抛 `SessionAlreadyOwnedError`（禁止静默覆盖） |
| `open(id, 'read')` | 仅读取 `agent_session` 与 `agent_session_event`，不碰 `agent_session_lease` | 不存在 → 抛 `SessionPersistenceNotFoundError` |
| `handle.read(offset, len)` | `SELECT payload_json FROM agent_session_event WHERE session_id=:id AND seq >= :offset ORDER BY seq LIMIT :len`；执行 `validateStoredEvents()` 与 `assertVersion()` | 未知格式或版本 → 抛 `SessionFormatUnsupportedError` |
| `handle.append(events)` + `handle.flush()` | 在同一短事务内验证 **Fencing 条件**：`UPDATE agent_session_lease SET lease_expires_at=now+30s WHERE session_id=:id AND owner_worker_id=:w AND generation=:gen`（必须影响 1 行）；再校验 `events[0].seq == last_seq + 1` 后批量 `INSERT INTO agent_session_event` 并更新 `agent_session.last_seq`、`revision = revision + 1` | 租约校验 0 行 → 抛 `SessionOwnershipLostError`（旧 Worker 立即停止）；`seq` 不连续 → 拒写并报错 |
| `handle.close()` | 排空待写入缓冲并完成最终 `flush()`，随后执行 `UPDATE agent_session_lease SET lease_expires_at = NOW() WHERE session_id=:id AND owner_worker_id=:w AND generation=:gen` 主动释放租约 | 幂等成功，不删行 |

### 6.3 崩溃恢复与 `session-checkpoint-policy` 联动

挂载 [`@deepseek-ai/dsh-session-checkpoint-policy`](../../packages/session/session-checkpoint-policy/README.zh.md) 后，每次关键动作前都会触发 `handle.flush()` 落盘 PG：
- 如果 Worker 在工具调用落盘后、结果返回前崩溃或被 OOM Kill，30 秒租约过期后，新 Worker 通过 `open(id, 'write')` 推进 `generation + 1` 接管（彻底隔离可能假死恢复的旧 Worker）。
- `dsh-agent-loop` 的 `resume()` 自动计算并追加 `interruptedTurnClosers`：对已记录 `tool/call` 但无结果的调用写入 **`TOOL_OUTCOME_UNKNOWN`**，并补齐 `step/end` 与 `turn/end { interrupted }`。
- 模型看到 `TOOL_OUTCOME_UNKNOWN` 后，规则明确允许重试只读查询，但对可能有副作用的操作必须先核验状态或询问用户——与 SceneMill 的 `SUBMIT_UNKNOWN` 原则严丝合缝。

### 6.4 彻底缩零（Scale-to-Zero）状态机

因为所有状态都在 PG，Worker 内存里只保存活跃 Agent 的热对象。缩零分为两级：

1. **进程内 Session 级即时回收（单机 ECS 立即可用）**：
   - 一次 Turn 结束（`turn/end`）且 `handle.flush()` 成功后，若空闲超过 **60 秒**（可配置，默认保持短热缓存以加速连续多轮追问），Worker 主动调用 `AgentHandle.dispose()` + `handle.close()` 释放该 Session 占用的 V8 堆内存与租约。
   - 如此一来，即使单台 ECS 上常驻 1 个 `scenemill-dsh-worker` 容器，在无活跃对话时进程内存也能稳定回落到 **~60–90 MB RSS**，几乎零 CPU 占用。
2. **容器级彻底缩零（未来上 K8s / Knative / Cloud Run / 弹性容器）**：
   - 当 `/internal/v1/health` 连续报告 `activeTurns == 0 && activeHandles == 0` 超过阈值（如 5 分钟），编排层发送 `SIGTERM`；
   - `@scenemill/dsh-http-worker` 进入 `DRAINING`：拒绝新 Turn（返回 503 提示 Java 重试或拉起新实例），等待在途 Turn 到达安全点并 `flush()`，释放全部租约后以退出码 `0` 退出；
   - 新请求到来时，容器冷启动（无 `dsh-base` 极简镜像冷启通常 **< 1 秒**），从 PG `open(id, 'write')` + `read()` 毫秒级恢复上下文继续对话。

---

## 7. LLM 路由、Token 预算与计费对齐

### 7.1 两阶段 LLM 接入路径

SceneMill 已有成熟的 `AiModelIdentityRegistry` + `MultiProviderLlmService` + DB 实时切换默认模型（`llm_model.default_for_purpose`）体系（见 [ARCHITECTURE.md §Spring AI 多供应商 LLM](file:///Users/yangjiefeng/.hermes/workspace/seedance-research/docs/ARCHITECTURE.md#multi-provider-llm)）。为避免维护两套模型配置和密钥，建议分两步走：

- **MVP 阶段（快速验证）**：DSH Worker 使用自带的 `dsh-llm-deepseek-api-key`（或 `dsh-llm-pi-ai`）直连上游模型，模型路由参数由 Java 在 `POST /internal/v1/turns` 中透传；每轮结束由 `dsh-token-meter` 回传 `usage`，Java 侧记录审计与 `BillingOutboxService`。
- **生产阶段（统一真相源）**：Java 侧暴露一个极薄的内网流式代理 `/internal/agent/llm/v1/chat/completions`（或 Anthropic Messages 兼容端点），内部直接复用 `AiModelSelectionResolver` + `ChatModelRegistry` + `BillingOutboxService`；DSH Worker 只配置 `baseURL: http://scenemill-platform:8080/internal/agent/llm`，**彻底消除 Node 容器内的上游 LLM API Key**，并自动获得平台管理页 `/platform/llm-models` 的实时模型切换能力。

### 7.2 整轮预算与失控熔断（补齐 `agent-loop` 缺口）

如 [dsh-deployment-and-tenancy-deep-dive.md](dsh-deployment-and-tenancy-deep-dive.md) 所指出的，`dsh-agent-loop` 本身没有内置 `maxSteps` 或 `maxWallClockMs`。必须加两道保险：

1. **DSH 插件层协作守卫（`@scenemill/dsh-budget-guard`）**：监听 `agent/pre-step`，统计当前 Turn 的步数（默认上限 12 步）、工具调用次数（默认 24 次）与累计输入/输出 Token；超限时返回 `{ kind: 'reject' }`，由 loop 规范记录 `turn/end { kind: 'blocked' }` 并返回友好提示。
2. **Java 控制面硬超时监督**：Java `WebClient` 对单次 Turn 施加硬墙钟上限（如 120s–180s），超时先调 `/internal/v1/sessions/{id}/cancel`，若宽限期（5s）内未收尾则断开流并标记异常，防止慢工具或死循环拖垮 Worker。

---

## 8. 部署拓扑与资源轻量化估算

### 8.1 对接 SceneMill 现有单机 ECS（零额外机器成本）

基于 SceneMill 当前的生产拓扑（[DEPLOYMENT.md §1](file:///Users/yangjiefeng/.hermes/workspace/seedance-research/docs/DEPLOYMENT.md)），只需在 `scenemill-net` 中新增 1 个极轻容器，**不改 nginx 端口、不暴露新公网入口、不新建数据库**：

```yaml
# 追加至 SceneMill 现有 docker-compose / deploy-prod.sh 编排
scenemill-dsh-worker:
  image: wubuku/scenemill-dsh-worker:v0.1.0   # node:22-alpine + 极简 Profile 打包产物
  container_name: scenemill-dsh-worker
  restart: unless-stopped
  read_only: true                             # 根文件系统只读（零磁盘状态验证！）
  tmpfs:
    - /tmp:size=64m,noexec,nosuid             # 仅留极小临时空间
  mem_limit: 512m                             # 硬内存上限（空闲约 60-90MB）
  cpus: "1.0"
  networks:
    - scenemill-net                           # 仅内网可达，不配 ports 暴露到宿主机
  environment:
    - NODE_ENV=production
    - NODE_OPTIONS=--max-old-space-size=384
    - WORKER_INTERNAL_SECRET=${DSH_WORKER_INTERNAL_SECRET}
    - SCENEMILL_INTERNAL_BASE_URL=http://scenemill-platform:8080
```

> **注意 `read_only: true`**：这是检验“真正状态外置 + 轻量化”的试金石。去掉 `dsh-base` 和本地 JSONL 持久化后，Worker 容器完全可以在**只读根文件系统**下稳定运行，彻底杜绝容器磁盘膨胀和本地状态残留。

### 8.2 资源占用与并发容量估算（设计估算，需压测校准）

| 指标 | 重型方案（每用户/会话独立容器 + `dsh-base`） | **本方案（去 `dsh-base` 无头 Worker + 状态外置）** |
|---|---|---|
| **单实例空闲内存（RSS）** | 300 MB – 1 GB / 活跃用户容器 | **~60 – 90 MB**（整机共享 1 个容器，空闲 Session 自动 dispose） |
| **每增加 1 个并发活跃 Session** | 另启容器（数百 MB + 秒级冷启） | **~2 – 5 MB**（纯 JS 上下文对象 + 异步 HTTP 流，受 `compaction-basic` 封顶） |
| **单 512 MB 容器并发上限** | 1 个用户 | **~50 – 80 个并发活跃 Turn**（I/O 密集型，瓶颈在 LLM 并发而非本机 CPU） |
| **存储与磁盘占用** | 需独立卷/PVC 存 JSONL 与工作区 | **0 本地持久盘**（事件日志直入现有 `scenemill-db` PG，单轮对话约 5–20 KB JSONB） |
| **冷启动时间** | 容器 + `dsh-base` + 原生模块数秒至十余秒 | **< 1 秒**（极简 Profile 无 HMR/原生模块） |

---

## 9. 分阶段实施路线与验收门禁

建议按 4 个小闭环推进，每阶段均有可观测、可注入故障的验收门槛，严禁跳过安全与隔离验证：

| 阶段 | 核心交付 | 必须通过的验收门禁 |
|---|---|---|
| **Phase 0：极简 Profile 与内网 Worker 冒烟** | 独立 `scenemill-cloud-agent` Profile（去 `dsh-base`）、`@scenemill/dsh-http-worker`、Mock 工具与 `@scenemill/dsh-budget-guard` | 在 `read_only: true` + `mem_limit: 512m` 容器内启动成功；完成多步 Tool Calling + 流式 NDJSON 输出 + 步数超限熔断 + 中途 `/cancel` 协作取消 |
| **Phase 1：PG + RLS 外置持久化与崩溃恢复** | Flyway 迁移（`agent_session*` 三张 RLS 表 + 登记 `RlsTenantTableCatalog`）、Java `AgentPersistenceGateway`、`@scenemill/dsh-session-pg` + `dsh-session-checkpoint-policy` | (1) `StartupRlsVerifier` 全绿；(2) 双租户跨租户读写 0 行/404；(3) 双 Worker 抢占同一 Session 时旧 `generation` 追加被拒（`SessionOwnershipLostError`）；(4) 工具调用落盘后 `SIGKILL` 杀掉 Worker，重启恢复后模型收到 `TOOL_OUTCOME_UNKNOWN` 且不自动重提 |
| **Phase 2：Java BFF 闭环与复用 SceneMill `/mcp`** | `AgentSessionController`、短时委托令牌签发、`@scenemill/dsh-tool-bridge`（按 Preset 切片连 `/mcp`）、前端 `web-studio` / `circle-web-app` SSE 对接 | (1) `embedded` 与 `external` 双认证模式均正常；(2) `EXTERNAL` 协作者通过 Agent 访问未授权项目返回 404；(3) 改密/停用用户后在途令牌立即 401；(4) Java 侧零长事务占连接（事务外调用 DSH） |
| **Phase 3：高成本确认门禁、统一 LLM 代理与缩零压测** | Tier 2 高成本生成“提案卡片 + 人工确认”闭环、Java 内部 LLM 代理与 `BillingOutboxService` 对接、空闲 60s Session 自动 dispose 与 50 并发压测 | (1) 诱导提示词无法绕过确认直接触发 `VideoGenerationProvider.submit()`；(2) 50 并发 Turn 压测下 512 MB 容器无 OOM、空闲后 RSS 回落基线；(3) 记录实测首字延迟、单 Turn 内存高水位与冷启动恢复耗时 |

---

## 10. 已知风险、明确不做项与源码锚点

### 10.1 明确不做的事情（避免过度设计）

- **不把 DSH Worker 暴露给浏览器直连**：所有前端流量经 Java `api-server` 鉴权与 SSE 中继，不复用 DSH Web 的 launch token / cookie。
- **不在首期引入容器沙箱 / microVM / Shell 工具**：SceneMill 助手不需要运行用户任意代码；若未来出现“自定义 FFmpeg/Python 脚本”需求，再独立引入 External Executor 池，绝不放进当前共享 Worker。
- **不开放 Dynamic Cordis 运行时插件**：`node:vm` 不是安全边界，所有插件与 Preset 随受控镜像静态打包发布。
- **不在新表中引入悲观锁（`SELECT ... FOR UPDATE`）**：租约与 `seq` 连续性全部用 `generation` CAS + 主键唯一约束解决，严格遵守 SceneMill 并发规范。
- **不把 DSH `SessionEvent` 日志当成业务账本**：视频任务状态、计费冻结、项目授权事实源永远归 SceneMill 既有业务表；Session 日志只记录“模型看到了什么与建议了什么”。

### 10.2 主要源码与文档锚点

- **DSH 仓库（`deepseek-harness`）**：
  - 总体架构与能力 Seam：[docs/architecture.zh.md](../architecture.zh.md)
  - 极简无头组合范例：[packages/bundle/sdk-minimal/cordis.patch.yml](../../packages/bundle/sdk-minimal/cordis.patch.yml)
  - Session 持久化契约：[packages/session/session-persistence/src/index.ts](../../packages/session/session-persistence/src/index.ts) · [handle.ts](../../packages/session/session-persistence/src/handle.ts)
  - 检查点与未知结果策略：[packages/session/session-checkpoint-policy/README.zh.md](../../packages/session/session-checkpoint-policy/README.zh.md)
  - Agent Loop 生命周期：[packages/core/agent-loop/README.zh.md](../../packages/core/agent-loop/README.zh.md)
  - MCP 客户端桥接：[packages/mcp/mcp-client/README.zh.md](../../packages/mcp/mcp-client/README.zh.md)
  - SDK JSON-RPC 限制依据：[packages/sdk/server/README.zh.md](../../packages/sdk/server/README.zh.md)
  - 云端 SaaS 与多租户前置调研：[dsh-cloud-saas-agent-research.md](dsh-cloud-saas-agent-research.md) · [dsh-deployment-and-tenancy-deep-dive.md](dsh-deployment-and-tenancy-deep-dive.md)
- **SceneMill 仓库（`seedance-research`）**：
  - 工程红线与项目概览：[AGENTS.md](file:///Users/yangjiefeng/.hermes/workspace/seedance-research/AGENTS.md)
  - 系统架构与 LLM/计费/视频队列：[docs/ARCHITECTURE.md](file:///Users/yangjiefeng/.hermes/workspace/seedance-research/docs/ARCHITECTURE.md)
  - 可插拔认证与四层授权：[docs/IDENTITY-AND-AUTH.md](file:///Users/yangjiefeng/.hermes/workspace/seedance-research/docs/IDENTITY-AND-AUTH.md)
  - Stateless MCP Server 与工具预算：[docs/MCP-ONBOARDING.md](file:///Users/yangjiefeng/.hermes/workspace/seedance-research/docs/MCP-ONBOARDING.md)
  - 单机 ECS Docker 拓扑与 nginx SSE 配置：[docs/DEPLOYMENT.md](file:///Users/yangjiefeng/.hermes/workspace/seedance-research/docs/DEPLOYMENT.md)

---

## Dev Note

<details>
<summary>维护者上下文（非权威）</summary>

本文位于 `docs/drafts/`，为单语架构研究草稿，不构成 DSH 上游产品契约，也不替代 SceneMill 的正式实施规划（`docs/PLANNING.md`）。若进入 SceneMill 实施阶段，应在 SceneMill 侧按 `WORKTREE.md` 与 `MULTITENANCY-CHECKLIST.md` 建立隔离分支、Flyway 迁移和独立验收账本，并补齐 Phase 0–3 的实测指标（冷启动时间、50 并发 RSS 水位、故障注入恢复证据）。

</details>
