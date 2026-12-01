# SceneMill 轻量级云端 DSH 生产级硬化实施规划

> **实施目录（不变）**：`docs/drafts/scenemill-cloud-agent-poc/`
> **实施分支（不变）**：`research`（基于 `e05c36523e` / `59d8c82821` 基线）
> **实施模式**：**单一完整批次、一气呵成实施全部生产级事项**（不拆分为割裂的多期阶段；实施过程中按依赖顺序在 4 个检查点完成定向验证与本地 `git commit` checkpoint）。
> **规划方法论**：遵循 `~/.hermes/workspace/seedance-research/docs/PLANNING.md` 与 `QUALITY.md` 红线。
> **关联文档**：[研究报告](../dsh-scenemill-lightweight-cloud-agent-research.md) · [PoC README](./README.md) · [架构说明 HTML](../../../.archify/explainer-lightweight-cloud-dsh-20261130-111205/lightweight-cloud-dsh.html)

---

## 1. 问题与成功标准

### 1.1 当前问题
现有 PoC（`e05c36523e`）仅验证了“去 `dsh-base` 无头 DSH Worker + Java Spring Boot 控制面 + PostgreSQL 16 `FORCE RLS`”的技术可行性，但在认证鉴权、同租户跨项目隔离、续租失联防脑裂、优雅排空关停、多副本取消、真实上游 LLM 流式代理与计费、Tier 2 高成本提案防重放、SSE 断线续传、强类型 REST DTO 契约及可观测性方面存在 11 处明确的生产级缺口。若直接用于生产，将面临跨项目数据越权、脑裂双写、滚动发版腰斩对话、账单失控和重复触发视频生成等严重事故。

### 1.2 业务目标与可观察成功标准
完成本次单一批次实施后，系统必须同时满足以下可验证行为：

1. **零越权（身份与项目 ACL 闭环）**：移除所有 `X-Demo-*` 伪认证头；所有 `/api/agent/**` 入口统一由签名 Bearer JWT 构造不可变 `ScenemillPrincipal`；同租户 `EXTERNAL` 用户对未授权项目的 `runTurn`、`cancelTurn`、`replayEvents`、`streamSession`、`confirmProposal` 统一 fail-closed 返回 `404`；内网接口 `/internal/**` 与 `/mcp` 全部纳入 Spring Security 过滤器链校验，并支持内部密钥双密钥平滑轮换与启动期 fail-fast 强校验。
2. **零脑裂与无损关停**：PG 续租 SQL 强校验 `lease_expires_at > NOW()` 并返回 `cancelRequested`；Worker 续租被拒（409/412）、收到 `cancelRequested=true` 或连续 2 次续租失败时立即自中止本地 Turn 并驱逐句柄；多副本下任意节点调用 `POST /cancel` 均能通过 DB 协作标记 + 尽力直推可靠中止在途 Turn；`SIGTERM` 先令 `/internal/v1/health` 返回 `503 DRAINING`，再有界等待在途 Turn 协作取消并 `session/flush` 落盘，最后隔离释放租约并关闭服务（绝不挂死、绝不腰斩）。
3. **真实 LLM 流式代理、计费与成本红线闭合**：`InternalLlmProxyController` 升级为强制 HTTP/1.1 的 OpenAI-Compatible 流式代理（支持内置确定性 Mock 上游与真实上游环境变量切换），按模型白名单路由并按 `100 credits = 1 CNY` 在事务外编排 + 短事务写入 `agent_llm_usage_ledger`；强制租户/用户并发限流与日 Credits 预算熔断；Tier 2 提案持久化到 `agent_proposal` 表，确认接口通过 `UPDATE ... WHERE status='PENDING' RETURNING *` 原子占坑并支持 `displayedEstimatedCredits` 上浮保护，并发双击最多触发 **1 次** `VideoSubmissionGateway` 创建。
4. **断线续传与资源有界**：每条持久化 SSE 帧携带 `id: <seq>`，提供 `GET /api/agent/sessions/{sessionId}/stream?afterSeq=N` 支持重连先回放 PG 历史再尾随活跃流；Worker 请求体硬上限 1 MiB（超限 `413`）、事件追加硬上限（单条 256 KiB / 单批 1 MiB）且执行私有 Signed URL 脱敏拦截；切换 Preset 重建句柄不丢失 `projectId` / `ownerUserId`。
5. **强类型契约、精简镜像与可观测**：公开 Controller 全面替换为强类型 Java `record` DTO + OpenAPI `@Schema`/`@Operation` + `RestRouteSnapshotContractTest`；全链路透传 `X-Request-Id`；暴露 Micrometer/Prometheus 指标与 Worker `/internal/v1/metrics`；`Dockerfile` 收口仅复制最小运行包。

---

## 2. 范围与非目标

### 2.1 纳入本次一次性实施范围
全部修改严格限定在 `docs/drafts/scenemill-cloud-agent-poc/` 目录与 `research` 分支内：
- **数据库迁移**：新增前向迁移 `V2__production_hardening_proposal_cancel_billing.sql`（**严禁修改** `V1__init_agent_session_rls.sql`）。
- **Java 控制面（`java-backend/`）**：
  - 安全与启动门禁：`SecurityConfig`、`UserJwtAuthenticationFilter`、`InternalAuthFilter`、`AgentConfigEnvironmentPostProcessor`（`META-INF/spring.factories`）、`AgentPocProperties`。
  - 强类型契约与业务编排：`AgentSessionController`、`AgentProposalController`、`AgentProposalService`、`VideoSubmissionGateway`（SPI + PoC 确定性实现）、`TurnRateLimitAndBudgetGuard`、`dto/*`、`RestRouteSnapshotContractTest`。
  - 持久化与协作取消：`AgentPersistenceService`、`AgentPersistenceController`（`batchUpdate`、大小限制、Signed URL 拦截、`cancel_requested_at`、续租回传 `cancelRequested`）。
  - 真实 LLM 代理与计费：`InternalLlmProxyController`、`LlmProxyService`（HTTP/1.1 WebClient、模型白名单、真实上游/确定性上游双模式、`agent_llm_usage_ledger` 落账）。
  - 可观测性：`RequestIdFilter`、Micrometer 指标埋点、`/actuator/prometheus` 暴露。
- **无头 DSH Worker（`dsh-worker/`）**：
  - `http-worker.mjs`（修复 Preset 切换丢 `projectId/userId`、1 MiB 请求体上限、优雅排空 `drainAndClose`、SSE 持久化 `seq`、`/internal/v1/metrics`、`X-Request-Id` 透传、续租失联自熔断回调）。
  - `session-http.mjs`（续租回传 `cancelRequested`、连续失败自熔断、双密钥兼容、超时保护）。
  - `tool-bridge.mjs`（Tier 2 `propose_video_generation` 调用 Java 持久化创建 `agent_proposal` 后再发 `approval_required` + `exec.concludeTurn()`；Signed URL 输出脱敏）。
  - `Dockerfile` 与 `docker-compose.yml`（仅复制最小依赖包、`HEALTHCHECK`、`stop_grace_period: 35s`、移除不安全默认密钥的 prod 放行）。
- **全套自动化回归与压测**：Java 单元/集成测试（真实 PG16 Testcontainers）、Worker 离线回归（`worker-smoke.test.mjs`）、E2E 与并发压测脚本（`scripts/verify-e2e.sh`）。

### 2.2 明确非目标
- **不改动 DSH 上游仓库**：严禁修改 `packages/`、`apps/`、根 `package.json`、`pnpm-workspace.yaml` 或 `vendor/`。
- **不改动其他目录或分支**：不跨仓修改 `seedance-research` 主仓业务代码，不新建分支，不触碰工作区中不属于 `docs/drafts/scenemill-cloud-agent-poc/` 的任何文件。
- **不开放危险宿主机能力**：Worker 始终零 `dsh-base`、零本地 FS/Shell/PTY、零直连 PostgreSQL、零持有上游 LLM API Key。
- **不引入新的重型外部中间件**：不引入 Redis、Kafka 或独立注册中心；多副本协作取消、限流与提案状态统一复用现有 PostgreSQL 16 + `FORCE RLS` + CAS。

---

## 3. 现状证据（代码级盲点审计）

以下 11 项缺口均已直接核验当前 `research` 分支源码（`e05c36523e`）：

| # | 严重度 | 现状代码锚点 | 实证缺口 |
| --- | --- | --- | --- |
| 1 | **P0** | `AgentSessionController.cancelTurn`, `replayEvents` | 仅调 `persistenceService.statSession(principal.tenantId(), sessionId)`，**未校验 `principal.canAccessProject(projectId)`**，同租户外部用户可直接读/取消他项目会话。 |
| 2 | **P0** | `SecurityConfig.PoCAuthFilter`, `application.yml` | `/api/agent/**` 依赖明文 `X-Demo-*` Header；`/mcp` 与 `/internal/agent/llm/**` 在链上 `permitAll()`；`internal-secret` 与 `jwt-secret-base64` 存在明文默认兜底，无启动期 `EnvironmentPostProcessor` 拦截。 |
| 3 | **P0** | `AgentPersistenceService.assertAndRenewLease`, `session-http.mjs#HttpSessionHandle._startLeaseHeartbeat` | SQL 未带 `AND lease_expires_at > NOW()`；续租捕获 `SessionOwnershipLostError` 仅停定时器，**不取消正在执行的本地 `agent` Turn**，也不处理网络连续失败，存在真脑裂风险。 |
| 4 | **P0** | `http-worker.mjs#drainAndClose` | `e05c36523e` 虽隔离了释放异常，但 `drainAndClose()` 仍直接对活跃句柄调用 `#evictSession()` 强制 `dispose()`，未先等在途 Turn 协作取消并 `session/flush`，滚动发版直接腰斩对话。 |
| 5 | **P0** | `http-worker.mjs#handleTurn` → `#ensureHandle` | `#handleTurn` 传入 `#ensureHandle` 的 `opts` 仅含 `{ tenantId, provider, model, preset, budget, delegatedAuth }`，遗漏 `projectId` 与 `userId`，导致切换 Preset 重建句柄时 `bindTurnScope` 写入 `undefined`。 |
| 6 | **P0** | `InternalLlmProxyController.chatCompletions` | 返回硬编码字符串与 `BillingOutboxPlaceholder` 日志，未对接真实上游流式 HTTP/1.1 转发、无模型白名单、无 Token 统计与 `agent_llm_usage_ledger` 落账。 |
| 7 | **P0** | `tool-bridge.mjs#propose_video_generation` | 提案仅在内存中生成 `prop_*` 并下发，无数据库 `agent_proposal` 持久化、无 `POST /confirm` 原子 CAS 门禁、无防双击重放与 `displayedEstimatedCredits` 保护。 |
| 8 | **P0** | `AgentSessionController.cancelTurn`, `AgentPocProperties.workerBaseUrl` | 仅支持单 Worker 地址直推；多副本下非持有节点返回 `409 OWNED_BY_OTHER_WORKER`，用户无法中止正在计费的远端 Turn。 |
| 9 | **P1** | `AgentSessionController.runTurn`, `http-worker.mjs#readJsonBody`, `AgentPersistenceService.appendEvents` | SSE 无持久化 `id: <seq>` 与断线 `afterSeq` 追尾流；`readJsonBody` 无字节上限可致 OOM；`appendEvents` 逐条 `INSERT` 无大小上限与私有 Signed URL 拦截。 |
| 10 | **P1** | `AgentSessionController` | 返回 `ResponseEntity<?>` 与 `Map<String, Object>`，无强类型 DTO、无 OpenAPI `@Schema`、无路由快照契约测试。 |
| 11 | **P1** | `dsh-worker/Dockerfile`, `application.yml` | `Dockerfile` 复制整个 `packages/` 目录（399 MB）；无 `X-Request-Id` 透传、无 Prometheus 指标、无租户并发与日预算限流。 |

---

## 4. 约束与不变量

1. **隔离与零上游污染**：所有变更严格位于 `docs/drafts/scenemill-cloud-agent-poc/`；不触碰 `packages/`、`apps/`、`pnpm-workspace.yaml` 及他人 WIP。
2. **多租户与项目级 Fail-Closed**：
   - PostgreSQL 业务连接角色 `scenemill_app` 必须保持 `NOBYPASSRLS`；
   - 所有新增租户表（`agent_proposal`、`agent_llm_usage_ledger`）必须同时开启 `ENABLE ROW LEVEL SECURITY` 与 `FORCE ROW LEVEL SECURITY`，策略统一绑定 `current_setting('app.current_tenant_id', true)`；
   - 任何跨租户或同租户未授权项目的读/写/取消/确认操作一律返回 `404`。
3. **无悲观锁与严格事务外外呼**：
   - 禁止新增任何 `SELECT ... FOR UPDATE` 或 `PESSIMISTIC_WRITE`；租约、取消标记、提案确认一律采用单条 `UPDATE ... WHERE ... RETURNING` 乐观 CAS；
   - Java → Worker、Java → 上游 LLM、Java → `VideoSubmissionGateway` 等外部 I/O 严禁包裹在数据库事务内，禁止引入 `REQUIRES_NEW`。
4. **Flyway Checksum 不可变**：禁止修改 `V1__init_agent_session_rls.sql` 的任何字节（含注释与空行）；全部结构变更放入 `V2__production_hardening_proposal_cancel_billing.sql`。
5. **成本与安全红线**：
   - 计费基准固定 `100 credits = 1 CNY`；
   - 一次用户确认最多触发一次 `VideoSubmissionGateway.submit(...)`；失败后旧提案终态为 `FAILED`，不得自动重提；
   - Tier 2 提案的 `estimatedCredits` **严禁信任 LLM 工具参数输入**，必须由 Java 控制面在落库时按 `ModelCatalog`（`publicModelId` × `durationSeconds`）权威计算；
   - `displayedEstimatedCredits` 存在时执行上浮保护（默认容忍阈值 0% 严格保护，可通过配置调整），缺失时跳过保护但不跳过正常计费；
   - 私有媒体预签名 URL（含 `X-Amz-Signature`、`Signature=`、`x-tos-signature` 等特征）严禁落入 `agent_session_event` 或日志。
6. **Spring 启动期校验（默认 Fail-Closed）**：`AgentConfigEnvironmentPostProcessor` 必须实现 `EnvironmentPostProcessor`、声明 `Ordered` 排在 `ConfigDataEnvironmentPostProcessor.ORDER + 1` 之后，并注册于 `java-backend/src/main/resources/META-INF/spring.factories`；**默认对所有非 `test` profile 强制生效**（不依赖显式激活 `prod` profile），校验最终有效值非空、长度达标且不含 `poc-` 占位前缀（`application.yml` 不再提供 `poc-` 生产兜底默认值）；单测使用真实 `StandardEnvironment`（先清空 `systemEnvironment`/`systemProperties`）验证。

---

## 5. 推荐方案与关键决策收敛

### 5.1 端到端数据流与状态契约
1. **认证与入口鉴权**：
   - 前端/调用方携带 `Authorization: Bearer <userJwt>` 访问 `/api/agent/**`。
   - `UserJwtAuthenticationFilter` 验签（HMAC-SHA256，支持 `userJwtSecretBase64`）并提取不可变 `ScenemillPrincipal(userId, tenantId, role, allowedProjects)`，不再接受任何 `X-Demo-*` Header。
   - `/internal/v1/persistence/**` 由 `InternalAuthFilter` 校验 `X-Internal-Worker-Secret`（常量时间比对 `internalSecret` 或 `previousInternalSecret`），授予 `ROLE_INTERNAL_WORKER`。
   - `/mcp` 与 `/internal/agent/llm/**` 由 `DelegatedJwtAuthenticationFilter` 在 SecurityFilterChain 层验签短时委托 JWT（5 min TTL，校验 `aud` / `tenantId` / `projectId` / `sessionId` / `allowedDomains`），不再 `permitAll()`。
2. **多副本协作取消与续租自熔断**：
   - `V2` 为 `agent_session_lease` 增加 `cancel_requested_at TIMESTAMPTZ NULL`。
   - 新 Turn 开始（`openSession(write)` / `createSession`）时清空 `cancel_requested_at = NULL`。
   - `POST /api/agent/sessions/{sessionId}/cancel`：先校验 `ScenemillPrincipal` 对会话 `projectId` 的权限（无权 404）→ 事务内执行 `UPDATE agent_session_lease SET cancel_requested_at = NOW(), updated_at = NOW() WHERE session_id = ? AND lease_expires_at > NOW() RETURNING owner_worker_id, generation` → 若无活跃租约返回 `ALREADY_IDLE`；若有活跃租约，事务外尽力直推 Worker `/cancel`（命中返回 `CANCELLED`，未命中/超时返回 `202 CANCEL_REQUESTED_ASYNC`）。
   - `AgentPersistenceService.renewLease` 执行 `UPDATE agent_session_lease SET lease_expires_at = NOW() + make_interval(secs => ?), updated_at = NOW() WHERE session_id = ? AND owner_worker_id = ? AND generation = ? AND lease_expires_at > NOW() RETURNING generation, (cancel_requested_at IS NOT NULL) AS cancel_requested`。
   - Worker 的 `HttpSessionHandle` 心跳间隔收紧至默认 `3000ms`（可配置，与 30s TTL 保持 10× 余量）：收到 `cancelRequested: true`、`409/412`（`SessionOwnershipLostError`）或连续 2 次网络错误时，触发 `onOwnershipAbort(sessionId, reason)`。为避免与 `#handleTurn` 并发竞态，回调仅负责：① 若该会话在 `#inFlightTurns` 中，设置 `entry.abortReason = reason`（`lease_lost` 或 `cancelled_remotely`）并调用 `entry.handle.agent.cancel({ kind: 'system', reason })`，由 `#handleTurn` 的 `finally` 统一收尾（`cancelled_remotely` 正常 `session/flush` 后输出 `turn_ended`；`lease_lost` 跳过无意义的 flush 写入并输出 `turn_error { code: LEASE_LOST }` 后驱逐句柄）；② 若该会话为空闲句柄，直接调用 `#evictSession(sessionId)`。
3. **优雅排空（`drainAndClose`）**：
   - 收到 `SIGTERM` / `SIGINT` 后置 `#draining = true`（`/internal/v1/health` 立即返回 HTTP `503` + `{ status: "DRAINING" }`，拒绝新 `/turns` 请求返回 `503`）。
   - 对所有 `#inFlightTurns` 中的活跃会话发出 `agent.cancel({ kind: 'system', reason: 'worker_draining' })`，并在总预算 `gracefulShutdownMs`（默认 `25000ms`）内等待所有在途 Turn 的完成 Promise 收敛（确保 `whenIdle()` 与 `session/flush` 由 `#handleTurn` 有序完成）。
   - 超时或全部收敛后，逐个 `try/catch` 隔离调用 `#evictSession()` 释放租约并记录告警，最后无条件执行 `server.close()` 与 `ctx.fiber.dispose()`。
4. **真实 LLM 流式代理、模型白名单与计费账本**：
   - `LlmProxyService` 维护受控模型目录（`Map<String, ModelPricing>`，如 `deepseek-chat`、`deepseek-reasoner`、`scenemill-mock-v1`，单价显式换算为 `100 credits = 1 CNY`）。前端只能传已登记 `publicModelId`，未登记模型一律返回 `400 MODEL_NOT_ALLOWED`。
   - 底层使用独立配置的 `WebClient`（Reactor Netty `HttpClient.create().protocol(HttpProtocol.HTTP11)`，禁用自动重定向与 POST 自动重试，配置响应超时与连接超时）。
   - 当配置 `agent-poc.llm-upstream-base-url` 与 `agent-poc.llm-upstream-api-key` 时，真实流式转发 OpenAI-Compatible `POST /v1/chat/completions`（带 `stream_options: { include_usage: true }`）；未配置时走内置确定性 SSE 模拟上游（保障无网离线全绿）。
   - 流式结束后在事务外汇总 `promptTokens` / `completionTokens` 与 `creditsCost`，调用短事务持久化到 `agent_llm_usage_ledger`。
5. **租户限流与日预算熔断**：
   - `TurnRateLimitAndBudgetGuard` 在 `runTurn` 派发 Worker 前检查：① 基于 `agent_session_lease` 的当前租户活跃租约数（默认上限 `maxConcurrentTurnsPerTenant = 5`）；② 基于 `agent_llm_usage_ledger` 的当日租户已消耗 Credits（默认上限 `dailyCreditsLimitPerTenant = 10000`）。超限分别返回类型化 `429 RATE_LIMIT_EXCEEDED` 与 `429 BUDGET_EXCEEDED`。
6. **Tier 2 提案持久化与防重放闭环**：
   - 新增内部接口 `POST /internal/v1/persistence/proposals`（由 `tool-bridge.mjs#propose_video_generation` 调用，同时携带 `X-Internal-Worker-Secret` 与 `X-Delegated-Token: <delegatedToken>`）：Spring Security 过滤器链由 `InternalAuthFilter` 校验 `ROLE_INTERNAL_WORKER`（与 `DelegatedJwtAuthenticationFilter` 仅负责 `/mcp`、`/internal/agent/llm/**` 正交隔离，避免覆盖 `SecurityContextHolder`），Controller 内部再调用 `DelegatedTokenService.verify(delegatedToken)` 提取权威 `tenantId / userId / projectId / sessionId`（绝不信任请求体或 LLM 工具参数里的租户/项目/价格），按 `ModelCatalog` 计算权威 `estimated_credits`，写入 `agent_proposal (status='PENDING', action_fingerprint, estimated_credits)` 并返回真实 `{ proposalId, estimatedCredits }`。
   - Worker 收到持久化 `proposalId` 与权威 `estimatedCredits` 后发射 `approval_required` 帧并调用 `exec.concludeTurn()`。
   - 新增前端确认接口 `POST /api/agent/proposals/{proposalId}/confirm`（入参 `ConfirmProposalRequest(BigDecimal displayedEstimatedCredits)`）：
     1. 校验 `ScenemillPrincipal` 对提案 `projectId` 的访问权（无权 404）；
     2. 计算当前权威报价；若 `displayedEstimatedCredits != null` 且权威报价高于展示值，返回 `409 PRICE_INCREASED`（附精确数值）；
     3. 短事务原子占坑：`UPDATE agent_proposal SET status = 'EXECUTING', confirmed_at = NOW(), updated_at = NOW() WHERE id = ? AND status = 'PENDING' RETURNING *`；更新行数为 0 时按当前状态返回 `409 PROPOSAL_ALREADY_PROCESSED`（含既有 `targetTaskId`）；
     4. 事务外调用 `VideoSubmissionGateway.submit(proposal)`（SPI 接口，PoC 提供确定性内存实现，真实主仓可直接注入 `DirectVideoSubmissionProcessor`）；
     5. 短事务回写终态：`EXECUTED` + `target_task_id`（成功）或 `FAILED` + 结构化 `error_code`（失败，绝不退回 `PENDING` 或自动重试）。
7. **SSE 断线续传（Replay-then-Tail）与事件总线**：
   - `http-worker.mjs` 在 `session/event` 回调中为每条关键帧附带 `seq`；Java `AgentSessionController` 向前端发送 SSE 时携带 `.id(String.valueOf(seq))`，并在内存中维护轻量 `SessionStreamBroadcaster`（仅广播，非权威存储）。
   - 新增 `GET /api/agent/sessions/{sessionId}/stream?afterSeq=N`（支持 `Last-Event-ID` Header）：校验项目 ACL → 先从 PG 读取 `seq > afterSeq` 的全部持久化事件并推送 → 若 `findActiveLease` 存在活跃租约，则订阅 `SessionStreamBroadcaster` 按 `seq` 去重尾随直到 `turn_ended` 或 `turn_error` → 否则立即 `complete()`。
8. **输入/输出上限、Signed URL 脱敏与可观测性**：
   - `http-worker.mjs#readJsonBody` 限制最大 1 MiB（超限 `413`）；`AgentPersistenceService.appendEvents` 改为 `jdbcTemplate.batchUpdate`，限制单事件 ≤ 256 KiB、单批次 ≤ 1 MiB，并在序列化后用 `SignedUrlSanitizer` 拒绝或脱敏含预签名特征的参数（`X-Amz-Signature=`、`x-tos-signature=`、`Signature=`）。
   - 全链路 `X-Request-Id` 由 `RequestIdFilter` 生成/透传至 MDC、Worker Header、MCP Header 与 LLM Proxy Header。
   - `pom.xml` 引入 `micrometer-registry-prometheus`（仅轻量指标注册，无重型外部组件），暴露 `/actuator/prometheus` 与 Worker `/internal/v1/metrics`。
   - `dsh-worker/Dockerfile` 通过构建清单仅复制实际被 `link-workspace-packages.mjs` 引用的最小运行时包（剥离测试、源码 `.ts` 与未引用包），保持 `read_only: true`、`USER node`、`mem_limit: 512m` 与 `HEALTHCHECK`。

### 5.2 非阻断默认值与可逆边界
| 参数 | 推荐默认值 | 可逆边界与调整触发条件 |
| --- | --- | --- |
| Worker 心跳续租间隔 `LEASE_RENEW_INTERVAL_MS` | `3000ms`（租约 TTL `30s`） | 环境变量覆盖；若 PG 写 QPS 过高且多副本取消 SLA 可放宽至 5s，可调至 `5000ms`。 |
| 优雅排空宽限期 `GRACEFUL_SHUTDOWN_MS` | `25000ms`（Compose `stop_grace_period: 35s`） | 环境变量覆盖；需始终小于编排器 `terminationGracePeriodSeconds` 至少 10s。 |
| 租户默认并发上限 / 日预算 | `5` 并发 Turn / `10000` Credits（= 100 CNY） | 配置文件覆盖；接入主仓后可替换为租户级配额表。 |
| 单事件 / 单批 / 请求体大小上限 | `256 KiB` / `1 MiB` / `1 MiB` | 常量/配置覆盖；若未来支持超大 Tool 输出需先引入对象存储外部引用而非调大 JSONB。 |

---

## 6. 一次性实施蓝图与检查点（Single Pass，4 个 Checkpoint）

实施不拆多期，由执行者在同一轮开发任务中按依赖顺序连续完成全部 4 个 Checkpoint；每个 Checkpoint 完成后立即运行对应验证并执行本地 `git commit`（conventional commit，不 push）。

### Checkpoint A：迁移 `V2` + 真安全认证 + 启动门禁 + 强类型 DTO 契约
- **涉及文件**：
  - 新增 `java-backend/src/main/resources/db/migration/V2__production_hardening_proposal_cancel_billing.sql`
  - 新增 `java-backend/src/main/java/org/dddml/scenemill/agentpoc/config/AgentConfigEnvironmentPostProcessor.java` 与 `java-backend/src/main/resources/META-INF/spring.factories`
  - 新增 `java-backend/src/main/java/org/dddml/scenemill/agentpoc/auth/{UserJwtService,UserJwtAuthenticationFilter,DelegatedJwtAuthenticationFilter,InternalAuthFilter}.java`
  - 新增 `java-backend/src/main/java/org/dddml/scenemill/agentpoc/dto/*`（`TurnRequest`, `CancelTurnResponse`, `ReplayEventsResponse`, `ConfirmProposalRequest`, `ConfirmProposalResponse`, `ErrorResponse` 等强类型 record）
  - 修改 `SecurityConfig.java`、`AgentPocProperties.java`、`application.yml`、`AgentSessionController.java`
  - 新增测试：`AgentConfigEnvironmentPostProcessorTest.java`、`AgentSecurityAclTest.java`、`RestRouteSnapshotContractTest.java`（配 `src/test/resources/contracts/rest-route-snapshot.txt`）
- **退出条件**：
  1. `V1` 文件 `git diff` 为空，`V2` 在真实 PG16 Testcontainers 迁移成功；
  2. 无 `X-Demo-*` 残留；同租户跨项目 `EXTERNAL` 用户调所有会话/提案接口均返回 `404`；
  3. 缺生产密钥或含 `poc-` 默认值时，`AgentConfigEnvironmentPostProcessorTest`（真实 `StandardEnvironment`）阻断启动；
  4. `mvn clean test` 全绿后本地 `git commit`。

### Checkpoint B：持久化硬化 + 多副本协作取消 + Worker 自熔断与优雅排空
- **涉及文件**：
  - 修改 `AgentPersistenceService.java`、`AgentPersistenceController.java`（`lease_expires_at > NOW()`、`cancel_requested_at`、`batchUpdate`、大小限制、`SignedUrlSanitizer`）
  - 修改 `dsh-worker/src/plugins/session-http.mjs`（心跳 3s、处理 `cancelRequested` 与连续 2 次失败回调 `onOwnershipAbort`）
  - 修改 `dsh-worker/src/plugins/http-worker.mjs`（修复 `#ensureHandle` 透传 `projectId`/`userId`、1 MiB `readJsonBody` 限制、优雅排空 `drainAndClose`、SSE `seq`、`/internal/v1/metrics`、`X-Request-Id`）
  - 扩展测试：`AgentPersistenceFencingTest.java`、`worker-smoke.test.mjs`
- **退出条件**：
  1. `worker-smoke.test.mjs` 新增并全绿覆盖：① 续租被拒/连续失败立即中止在途 Turn；② 收到 `cancelRequested: true` 协作中止；③ 在途 Turn 遇 `drainAndClose()` 优雅取消并落盘且不挂死；④ 超大请求体返回 `413`；⑤ 切换 Preset 后 `projectId`/`ownerUserId` 完整保留；
  2. `AgentPersistenceFencingTest` 覆盖租约过期不可续租、多副本协作取消标记与 Signed URL 脱敏拦截；
  3. 本地 `git commit`。

### Checkpoint C：真实 LLM 流式代理 + 计费账本 + 限流 + Tier 2 提案 CAS + SSE 断线续传
- **涉及文件**：
  - 新增 `java-backend/src/main/java/org/dddml/scenemill/agentpoc/llm/{LlmProxyService,ModelCatalog}.java`，重构 `InternalLlmProxyController.java`（HTTP/1.1 WebClient、白名单、真实/内置双模式、`agent_llm_usage_ledger` 落账）
  - 新增 `java-backend/src/main/java/org/dddml/scenemill/agentpoc/orchestrator/{TurnRateLimitAndBudgetGuard,SessionStreamBroadcaster}.java`
  - 新增 `java-backend/src/main/java/org/dddml/scenemill/agentpoc/proposal/{AgentProposalService,AgentProposalController,VideoSubmissionGateway,StubVideoSubmissionGateway}.java`
  - 修改 `AgentSessionController.java`（新增 `GET /{sessionId}/stream?afterSeq=`、接入限流与预算守卫、SSE `id: <seq>`）
  - 修改 `dsh-worker/src/plugins/tool-bridge.mjs`（调用 Java 内部接口持久化 `agent_proposal` 后发射 `approval_required` + `exec.concludeTurn()`）
  - 新增/扩展测试：`InternalLlmProxyControllerTest.java`、`AgentProposalCasTest.java`、`AgentStreamResumeTest.java`
- **退出条件**：
  1. 并发双击 `POST /api/agent/proposals/{id}/confirm` 的真实 PG16 测试严格证明 `VideoSubmissionGateway.submit` 被调用 **恰好 1 次**，第二次返回 `409 PROPOSAL_ALREADY_PROCESSED`；`displayedEstimatedCredits` 上浮拦截生效；
  2. `InternalLlmProxyControllerTest` 证明未登记模型 `400`、流式转发后 `agent_llm_usage_ledger` 落账精确（`100 credits = 1 CNY`）、超并发/超日预算返回 `429`；
  3. `AgentStreamResumeTest` 证明断线后凭 `afterSeq` 无缝回放且不丢帧；
  4. 本地 `git commit`。

### Checkpoint D：可观测性 + 精简生产镜像 + 全链路压测验收
- **涉及文件**：
  - 新增 `RequestIdFilter.java`、`AgentMetrics.java`；更新 `pom.xml`（加入 `micrometer-registry-prometheus`）与 `application.yml`（暴露 `health,info,prometheus`）
  - 优化 `dsh-worker/Dockerfile`（仅复制实际引用的最小运行包、加 `HEALTHCHECK`）与 `docker-compose.yml`（`stop_grace_period: 35s`、显式测试密钥变量、健康检查依赖）
  - 升级 `scripts/verify-e2e.sh`（改用真实签名 JWT、验证越权 404、多副本协作取消、并发双击提案、断线 `afterSeq` 续传、`SIGTERM` 优雅重启、20 并发压测与 `/actuator/prometheus` + `/internal/v1/metrics` 指标增长）
  - 同步更新 `README.md` 与本文尾部「实施进度」账本
- **退出条件**：
  1. 全部自动化验收矩阵（§7 阶段 A）一次性全绿；
  2. Docker 镜像体积与压测 RSS 实测值记录入账本；
  3. 确认 `git status` 无 `docs/drafts/scenemill-cloud-agent-poc/` 之外的变更，本地 `git commit`。

---

## 7. 验证计划

### 7.1 阶段 A：确定性 Mock + 真实 PG16 必跑门禁（无外部费用，CI 与本机必绿）
1. **Worker 离线回归**：
   ```bash
   node --test docs/drafts/scenemill-cloud-agent-poc/dsh-worker/src/test/worker-smoke.test.mjs
   ```
   覆盖：多步工具、热句柄令牌刷新、续租心跳、续租失联自熔断、协作取消、墙钟超时、并发 409、跨租户 403、在途 Turn 优雅排空不挂死、超大包 413、Preset 切换不丢字段、提案持久化闭环。
2. **Java 编译、契约与真实 PG16 集成测试（JDK 21）**：
   ```bash
   cd docs/drafts/scenemill-cloud-agent-poc/java-backend
   mvn clean test -Dscenemill.test.postgres-image=postgres:16
   ```
   覆盖：`AgentConfigEnvironmentPostProcessorTest`、`AgentSecurityAclTest`、`RestRouteSnapshotContractTest`、`AgentPersistenceFencingTest`、`DelegatedTokenServiceTest`、`InternalLlmProxyControllerTest`、`AgentProposalCasTest`、`AgentStreamResumeTest`。
3. **全链路 Docker Compose 联调、故障演练与 20 并发压测**：
   ```bash
   cd docs/drafts/scenemill-cloud-agent-poc
   docker compose up --build -d
   bash scripts/verify-e2e.sh
   docker compose down -v
   ```
   硬断言：`verify-e2e.sh` 使用零依赖内置 HS256 签名函数（`openssl` 或 `node`）按 `docker-compose.yml` 的测试 `AGENT_POC_USER_JWT_SECRET` 现场签发标准 Bearer JWT（绝不留免登录测试后门），逐项断言：真实 JWT 鉴权、同租户跨项目 404、跨租户 404、工具调用与提案权威报价落库、并发双击提案仅 1 次执行、计费账本有正数 credits 记录、断线 `afterSeq` 续传完整、`SIGTERM` 在途优雅排空、`kill -9` 冷恢复、20 并发 Turn 下 Worker RSS 低于 256 MiB 且空闲 60s 后 `activeHandles == 0`、Prometheus 指标非零。

### 7.2 阶段 B：真实 LLM 上游探针（默认关闭，仅在获授权后显式 opt-in）
- **必要性**：仅在阶段 A 全绿后，验证 `LlmProxyService` 的 HTTP/1.1 流式透传、真实上游 `usage` 字段解析与真实模型触发 `propose_video_generation` 的 JSON Schema 兼容性。
- **执行约束**：
  - 仅通过命令行临时注入 `AGENT_POC_LLM_UPSTREAM_BASE_URL` 与 `AGENT_POC_LLM_UPSTREAM_API_KEY`（严禁写回任何 `.env` 或提交日志）；
  - 显式 `-Dscenemill.real.llm.enabled=true` 触发；
  - 固定单次探针模型（如 `deepseek-chat`），严格上限 **≤ 3 次调用**、单次超时 **60s**；
  - 前台运行观察日志，验证响应非空、工具调用 schema 合法、`agent_llm_usage_ledger` 落账无误后立即停止。

---

## 8. 发布与恢复

1. **向前兼容的迁移顺序**：`V2__production_hardening_proposal_cancel_billing.sql` 仅对 `agent_session_lease` 追加可空列 `cancel_requested_at` 并新增 `agent_proposal` / `agent_llm_usage_ledger` 两张表，对运行中的 `V1` 零破坏、无长表锁。
2. **双密钥无损轮换**：更新密钥时先将旧密钥放入 `AGENT_POC_PREVIOUS_INTERNAL_SECRET`、新密钥放入 `AGENT_POC_INTERNAL_SECRET` 滚动发布 Java → 滚动发布 Worker 切到新密钥 → 移除 `PREVIOUS`。
3. **可观测信号与告警**：
   - `agent_lease_fencing_total` 或 `agent_lease_renew_fail_total` 突增 → 检查 PG 延迟或 Worker GC 停顿；
   - `agent_worker_rss_bytes / 536870912 > 0.75` → 检查句柄泄漏或触发扩容；
   - `agent_turn_active` 长时间高企且 `agent_llm_proxy_duration_seconds` P99 飙升 → 熔断上游模型或开启降级开关。
4. **安全停止与回退**：
   - 关闭总开关 `agent-poc.enabled=false` 立即拒绝新 Turn（`503 AGENT_DISABLED`），在途 Turn 优雅收尾；
   - 应用镜像回退无需回滚 `V2` DDL；孤儿租约在 30s TTL 后自动过期。

---

## 9. 遗留事项（不阻断本次一次性实施）

| 遗留项 | 影响 | 推荐默认 | 重新评估触发条件 |
| --- | --- | --- | --- |
| 并入 `seedance-research` 主仓时的 `VideoSubmissionGateway` 与 `ScenemillMcpServer` 真实 Bean 替换 | 本目录内以确定性 SPI 桩与受控 MCP 闭环验证，不跨仓改动主仓 | 本目录先完成全部 SPI 契约与测试；迁入主仓时仅替换 2 个 Spring Bean 注入 | 本规划验收通过并立项合入 `seedance-research` 主仓时 |
| 前端 `web-studio` / `circle-web-app` 抽屉 UI 接入 | 不阻断后端与 Worker 生产级硬化 | 本批次先锁定强类型 REST DTO + SSE 协议 + `rest-route-snapshot.txt` | 后端与 Worker 全绿验收后立即启动前端接入 |
| 历史 `agent_session_event` 90 天冷归档/清理作业 | 长期存储成本 | 先建 `(tenant_id, created_at)` 索引预留清理条件，暂不执行不可逆物理删除 | 生产日均会话事件量超过 500 万行时 |

---

## 10. 实施进度（唯一权威账本）

> 按 `PLANNING.md` §6 采用“规划尾部唯一账本”模式；开始编码前状态为 `READY_FOR_IMPLEMENTATION`。每次完成 Checkpoint 后先更新本节并本地 `git commit`，再推进下一项。

- **当前基线**：仓库 `deepseek-harness`，分支 `research`，目录 `docs/drafts/scenemill-cloud-agent-poc/`，规划基线 `15ed0d8194`。
- **未触碰边界**：`packages/`、`apps/`、根 `package.json`、`pnpm-workspace.yaml`、`V1__init_agent_session_rls.sql`。
- **总体状态**：`VERIFIED`（2026-12-01 宿主机全量实测：4 个 Checkpoint 全部跑通，过程中发现并修复 1 个生产级缺陷，见下文「宿主机验证修复记录」）。

| Checkpoint | 状态 | 对应提交 | 验证证据 |
| --- | --- | --- | --- |
| Checkpoint A（V2 迁移 + 真认证 + EPP + 强类型 DTO） | `verified` | `a30c24d75f` | `mvn clean test` 15/15（V2 迁移、HS256 认证、EPP、ACL 契约） |
| Checkpoint B（持久化硬化 + 多副本协作取消 + Worker 自熔断与优雅排空） | `verified` | `a447bd6604` | `node --test` 失租自熔断/协作取消/413/优雅排空全绿；SIGTERM 2.2s 优雅关停 |
| Checkpoint C（真实 LLM 代理 + 计费账本 + 限流 + Tier 2 CAS + SSE 续传） | `verified` | `2e0165c107` | E2E [5/9] 双击确认 200+409 CAS；[6/9] HTTP/1.1 代理计费；[7/9] SSE replay-then-tail |
| Checkpoint D（可观测性 + 精简镜像 + 全链路 E2E 脚本与账本同步） | `verified` | `ef57c5bcd7` | E2E 9/9 全绿；Prometheus 端点；20 并发压测通过（见下表） |

### 10.1 宿主机验证实测数据（2026-12-01）

| 验证项 | 命令 | 结果 |
| --- | --- | --- |
| Worker 离线回归 | `node --test dsh-worker/src/test/worker-smoke.test.mjs` | 7/7 通过，进程 1.9s 正常退出 |
| Java 全量测试 | `mvn clean test -Dscenemill.test.postgres-image=postgres:16`（JDK 21） | 初测 15/15；审查修复轮后 **19/19**（新增 `TurnRateLimitAndBudgetGuardTest` 4 项） |
| 全链路 E2E | `docker compose up --build -d && bash scripts/verify-e2e.sh` | 9/9 硬断言全绿，`Production-hardened E2E verification passed!` |
| 并发压测 | 初版 `verify-concurrency.sh 20` | 20/20 并发 Turn 2.1s 完成，峰值 RSS 51.26 MiB，回收后 `activeHandles: 0`（提交 `195a307061`、`3c5bb35bf5`） |
| 两段式并发限流压测 | `bash scripts/verify-concurrency.sh 4 5`（本轮重写） | 单租户 10 并发：admitted=5 / rejected_429=5；4×5=20 多租户全部完成，峰值 RSS **51.41 MiB**；65s 回收后 `activeHandles: 0`；同租户 follow-up 200（槽位零泄漏） |
| 优雅重启 | `docker restart scenemill-dsh-worker` | 2.19s 完成，SIGTERM 排空 → 重新监听，无挂起 |
| 硬杀冷恢复 | `docker kill -9` → `docker start` | 同一 Session 从 PG 重放续跑，事件链连续（seq 59 → 66） |
| Worker 镜像 | `docker images` | **179 MB**（修复前 399 MB，-55%） |
| Java 镜像 | `docker images` | 292 MB |
| Worker RSS（空闲） | `docker stats` | 27.3 MiB / 512 MiB（5.34%） |
| Java RSS（空闲） | `docker stats` | 418 MiB |

### 10.2 宿主机验证修复记录

**修复：Docker 镜像内 Worker 启动失败（`ERR_MODULE_NOT_FOUND: @deepseek-ai/dsh-typert-protocol`）**

- **根因**：`dsh-worker/Dockerfile` 手写 COPY 清单仅列 13 个运行时包，而 Checkpoint A–D 使真实闭包增长到 **32 个 workspace 包**（如 `dsh-llm` 新增依赖 `dsh-typert-protocol`、`dsh-tools` 新增 `dsh-sandbox` 等）。宿主机测试全绿（宿主机 `node_modules` 完整），但容器内启动即失败——这是手工维护清单的固有漂移风险。
- **修复**：
  1. 新增 `dsh-worker/stage-runtime.mjs`：从 Worker 源码的 `@deepseek-ai/*` import 语句自动推导运行时闭包，递归展开 `dependencies` + 非可选 `peerDependencies`，复制去 `node_modules` 的包源码 + 两个第三方依赖（`zod`、`@standard-schema/spec`）+ `@deepseek-ai` scope 软链，产出独立可运行目录与 `runtime-closure.json` 清单。
  2. Dockerfile 改为多阶段构建：stage 阶段用完整 repo 跑 `stage-runtime.mjs` 产出 `/runtime`，final 阶段仅 `COPY --from=stage /runtime ./`（22 MB 内容）。任何未来新增的传递依赖会自动进入镜像，不再漂移。
  3. 删除旧的 `link-workspace-packages.mjs`（已被 `stage-runtime.mjs` 取代）。
- **验证**：隔离目录启动测试通过（32 包 + 2 第三方，22 MB），容器 healthy，E2E 9/9 全绿。
- **提交**：`dsh-worker/Dockerfile`、`dsh-worker/stage-runtime.mjs`（新增）、删除 `dsh-worker/link-workspace-packages.mjs`。

**修复：`verify-concurrency.sh` 初版卡死（两个脚本缺陷）**

- RSS 采样循环用 `sleep 0.25`，且 `docker stats` 慢于采样间隔，导致后台循环永不退出、`trap rm -rf` 与其竞争。改为 `sleep 1` 并在 cleanup 中显式 kill 后台 job。
- 20 个 Turn 用子 shell 包 curl + `wait`（无参数）会等所有后台 job（含采样循环）。改为记录具体 PID 并逐个 wait。

**修复：租户并发限流 TOCTOU 绕过（P1，2026-12-01 审查轮）**

- **证据**：`application.yml` 配置 `max-concurrent-turns-per-tenant: 5`，但 `verify-concurrency.sh` 对同一租户突发 20 个 Turn 全部 200、零 429。根因：`checkOrThrow` 仅查询 PG `agent_session_lease`，而租约由 Worker 回调持久化网关写入，突发请求在毫秒窗口全部绕过。
- **修复**（提交见 10.3）：`TurnRateLimitAndBudgetGuard` 新增 `acquireSlotOrThrow(tenantId)`——进程内 `ConcurrentHashMap<String, AtomicInteger>` CAS 原子占坑，并与 DB `countActiveLeasesForTenant` 取 `Math.max` 双重护栏；超限抛 `RateLimitExceededException`（429 `RATE_LIMIT_EXCEEDED`）。返回 `TurnSlot implements AutoCloseable`（`AtomicBoolean` 幂等释放）。`AgentSessionController.runTurn` 在 Worker 流 complete/error、SSE onCompletion/onTimeout/onError、以及同步异常全部路径上幂等释放。
- **回归**：`TurnRateLimitAndBudgetGuardTest` 4 项——同一租户并发 10 次 acquire 恰好 5 成功/5 抛限流、DB 租约数计入护栏、预算失败释放已占坑位、分离槽 close 幂等。
- **实测**：单租户 10 并发 admitted=5 / rejected_429=5；拒绝日志 `localInFlight=5 dbActiveLeases=0` 证明拦截来自入口占坑而非事后租约查询。

### 10.3 审查修复轮（2026-12-01）

| 修复 | 内容 | 提交 |
| --- | --- | --- |
| 运行时闭包自动推导（P1 级生产缺陷） | Worker 镜像手工 COPY 清单漂移导致容器启动即 `ERR_MODULE_NOT_FOUND`；改为 `stage-runtime.mjs` 从 import 自动推导 32 包闭包，多阶段构建 | `195a307061` |
| 并发压测脚本与首轮实测记录 | 新增 `verify-concurrency.sh`，修复采样循环/等待语义两处卡死；账本更新 | `3c5bb35bf5` |
| 租户限流 TOCTOU 根治（本轮 P1） | 入口原子占坑 + 全路径幂等释放 + DB 双重护栏 + 4 项并发回归 | `40578c1a49` |
| `stage-runtime.mjs` 边界加固（本轮 P2） | import 正则兼容双引号与动态 `import()`；外部包传递依赖递归展开（不可解析即 fail-fast）；镜像排除 `src/test` | `b92e50ed24` |
| 两段式限流压测与账本追溯（本轮 P3） | 单租户 429 硬断言 + 释放验证；4×5 多租户压测 + 单位自适应 RSS 换算；`KEEP_TMP` 取证开关 | `e68aaba438` |
| 压测采样器泄漏与峰值缺失修复 | 采样循环改按探针 PID 后台运行并显式终止，峰值断言存在且 < 256 MiB | `77cdbb1ef9` |
| 账本与 README 指标同步 | §10.1 填入 19/19 与 51.41 MiB 等最终实测 | `1fde867e62` |
| 限流器与槽位释放语义优化 | DB 租约快照移出 CAS 循环（每次 claim 仅查一次库）；槽位释放改挂 Worker 流 `doFinally`，SSE 秒断不再提前释放容量 | `4dd7105fc6` |
| 探针脚本竞态修复 | E2E 步骤 1 的 `curl \| grep -q` pipefail 写错误；RSS 采样器在突发前启动、跨两阶段采样 | `1bbc67d0a1` |

### 10.4 已定稿的设计决策（不要回退）

**槽位绑定 Worker 真实流 + 断连不取消**（`4dd7105fc6`）是最终生产语义，明确**不采用** cancel-on-disconnect：

1. SceneMill 含移动端（`circle-web-app`）与 Safari 场景，切后台/锁屏/弱网导致 SSE 断开是常态；断连即取消会作废已完成的推理与工具调用，白烧 Token。
2. 若断连即释放 Java 槽位而 Worker 仍在后台跑，异常客户端循环"发请求 → 立刻断开"即可绕过每租户 5 并发上限，打爆 LLM 账单与 Worker 内存。按真实在跑的 Worker Turn 计数是防刷底线。
3. 重连与取消各有正交通道：重连走 `GET /api/agent/sessions/{sessionId}/stream?afterSeq=N`（携带 `Last-Event-ID`，不占新槽位），不应自动重放 `POST /turns`（会被 Worker `409 SESSION_BUSY` 挡住）；用户主动中止走 `POST /api/agent/sessions/{sessionId}/cancel`（PG `cancel_requested_at` + 3s 心跳协作中止并释放槽位）。

**后续 agent 注意**：不要把"断连后槽位仍被占用"当作缺陷"修复"回提前释放或自动取消；这是防刷与弱网体验的正确取舍。PoC 到此定稿，不再需要 coding agent 继续修改。

**下一步恢复入口**：无阻塞项。可按主仓接入流程评审后合并。
