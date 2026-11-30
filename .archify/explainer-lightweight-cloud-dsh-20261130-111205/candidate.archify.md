# 轻量级云端 DSH 架构说明 {#lightweight-cloud-dsh}

裁剪掉 `dsh-base` 的无头 DSH Worker 配合状态外置缩零，可在 **512 MiB 内存上限** 内为 SceneMill 提供多租户云端 Agent 能力。

- 客户端保持纯 UI 形态，绕开 Safari 与 WebKit 的 `OPFS_SYNC_ACCESS_UNAVAILABLE` 阻塞。
- Worker 直接装配约 13 个 Cordis 核心插件，打包为独立 `node:22-alpine` 只读容器，宿主机无需装 Node.js。[](source:worker-index)
- 会话事件与租约全部外置到 PostgreSQL 16 + `FORCE RLS`，空闲 60 秒自动回收句柄并缩零。[](source:pg-rls)
- Java 控制面复用既有 `/mcp`、鉴权与计费边界，高成本视频生成经 `exec.concludeTurn()` 交回人工确认。[](source:poc-readme)

@answer scope="SceneMill 云端 Agent PoC · 2026-12-01 实测与加固"
@meta locale=zh-CN
@source worker-index title="无头 DSH Worker 核心插件装配" path=docs/drafts/scenemill-cloud-agent-poc/dsh-worker/src/index.mjs lines=10:55
@source pg-rls title="PostgreSQL FORCE RLS 建表与隔离策略" path=docs/drafts/scenemill-cloud-agent-poc/java-backend/src/main/resources/db/migration/V1__init_agent_session_rls.sql lines=56:74
@source poc-readme title="SceneMill Cloud Agent PoC 实测基线与加固记录" path=docs/drafts/scenemill-cloud-agent-poc/README.md lines=76:90
@source compose-file title="Docker Compose 三容器内网部署配置" path=docs/drafts/scenemill-cloud-agent-poc/docker-compose.yml lines=46:72
@source worker-dockerfile title="DSH Worker node:22-alpine 极简镜像定义" path=docs/drafts/scenemill-cloud-agent-poc/dsh-worker/Dockerfile lines=1:31

## 四层解耦架构如何分工？ {#system-topology}

Java 控制面独占鉴权、租户隔离、工具执行与计费，Node Worker 仅保留纯内存 Agent Loop 与状态同步。

@architecture id=cloud-dsh-arch title="轻量级云端 DSH 四层解耦架构"
| client | 桌面与移动端 | frontend |
| bff | Java BFF 控制面 | backend |
| worker | 无头 DSH Worker | cloud | source:worker-index |
| mcp | Stateless MCP | backend |
| llm_proxy | 内网 LLM 代理 | security |
| persist_gw | 持久化网关 | security |
| pg | PostgreSQL RLS | database | source:pg-rls |
| llm_up | 上游 LLM | external |
| client > bff | HTTPS / SSE | emphasis |
| bff > worker | NDJSON + JWT | emphasis |
| worker > persist_gw | 日志与续租 | security |
| persist_gw > pg | RLS + CAS | security |
| worker > mcp | 委托 JWT 工具 | default |
| worker > llm_proxy | 模型流式请求 | security |
| llm_proxy > llm_up | 托管 API Key | dashed |

@steps id=arch-walkthrough
| step-client | 桌面与移动端 | 仅渲染 SSE 文本流与确认卡片，不运行本地模型或 OPFS 存储。 | cloud-dsh-arch | client |
| step-bff | Java BFF 控制面 | 校验会话与项目 ACL，签发 5 分钟窄域委托 JWT，并在事务外调用 Worker。 | cloud-dsh-arch | bff |
| step-worker | 无头 DSH Worker | 以 `read_only: true` 运行，按 Turn 动态注入令牌、预算守卫与输出流。 | cloud-dsh-arch | worker |
| step-mcp | Stateless MCP | 按 Preset 裁剪工具域，将单会话工具数控制在 80 个上限内。 | cloud-dsh-arch | mcp |
| step-llm | 内网 LLM 代理 | 集中管理上游 API Key、路由与计费埋点，密钥不进入 Node 容器。 | cloud-dsh-arch | llm_proxy |
| step-pg | PostgreSQL RLS | 托管会话头、追加事件与租约表，支撑硬杀恢复与缩零后冷重启。 | cloud-dsh-arch | pg |

## 生产与服务器如何部署？需要装 Node 吗？ {#deployment-topology}

服务器端需要运行 Node 22 来执行 DSH 核心包，但通过独立容器镜像交付，宿主机与 Java 服务无需安装 Node.js。[](source:worker-dockerfile)

@architecture id=deploy-arch title="三容器内网部署与零直连隔离边界"
| edge | 入口网关 | external |
| java_pod | Java 容器 :18080 | backend |
| node_pod | Node Worker :3100 | cloud | source:compose-file |
| pg_pod | PG16 容器 :5432 | database | source:pg-rls |
| llm_ext | 上游 LLM API | external |
| edge > java_pod | 公网 HTTPS/SSE | emphasis |
| java_pod > node_pod | 内网 NDJSON/回调 | security |
| java_pod > pg_pod | JDBC + RLS | security |
| java_pod > llm_ext | 托管 API Key | dashed |

| 部署单元 | 基础镜像 | 网络暴露面 | 资源与安全隔离 | 弹性扩缩容 |
| --- | --- | --- | --- | --- |
| Java 控制面 | `eclipse-temurin:21-jre-alpine` | 经网关对外提供 `:18080` | 持有 DB 凭据与 LLM API Key | 常驻无状态多副本 |
| 无头 DSH Worker | `node:22-alpine`（399 MB） | 仅私有内网 `:3100` {good:零公网暴露} | `read_only: true`、`USER node`、512 MiB 上限 {good:沙盒收口} | 空闲 60s 回收，支持缩零 |
| PostgreSQL 16 | `postgres:16-alpine` | 仅对 Java 控制面开放 `:5432` | `scenemill_app` `NOBYPASSRLS` + `FORCE RLS` | 托管高可用主从 |

@callout level=note title="生产环境的两种部署形态"
| 推荐形态：将 Worker 部署为独立无状态服务池（如 Kubernetes Deployment 或 Cloud Run），按空闲缩零。多副本间由 PG `generation` CAS 租约防脑裂。 |
| 过渡形态：小规模阶段可作为 Java Pod 的同机 Sidecar 部署，经本机回环通信减少网络跳数，进程与运行时仍完全隔离。 |

## 一次对话与高成本提案如何流转？ {#turn-sequence}

每次对话由 Java BFF 发起内网 NDJSON 流，Worker 在关键节点刷盘并在触发高成本操作时主动结束 Turn。

@sequence id=turn-flow title="单次 Turn 执行与 Tier 2 确认流转"
| actor ui | 前端 UI | frontend |
| actor java | Java BFF | backend |
| actor dsh | 无头 Worker | cloud |
| actor db | PG16 RLS | database |
| phase | 1. 鉴权与租约建立 |
| ui | java | POST /turns |
| java | dsh | NDJSON + 5min JWT | emphasis |
| dsh | db | CAS 抢租与事件重放 | security |
| phase | 2. 推理、工具调用与 Tier 2 提案 |
| dsh | java | 调用 /mcp 检查资产 |
| dsh | db | Flush 屏障落盘 | security |
| dsh | java | approval_required + concludeTurn | emphasis |
| java | ui | SSE 推送确认卡片 | return |
| phase | 3. 空闲缩零与人工确认 |
| dsh | db | 空闲 60s 释放租约 | dashed |
| ui | java | 用户确认触发生成 |

@callout level=note title="为什么不用常驻审批 Promise？"
| 挂起审批 Promise 会长期锁住 Worker 内存与数据库租约，直接阻断空闲缩零。 |
| `propose_video_generation` 调用 `exec.concludeTurn()` 立即结束 Turn，保证一次人工确认最多触发一次视频生成。 |

## 状态外置与多租户隔离怎么落库？ {#state-erd}

三张业务表共享 `tenant_id` 与 `FORCE RLS` 策略，配合 `generation` CAS 实现无锁单写者租约。[](source:pg-rls)

@diagram erd id=session-erd source=session.erd.json title="外置会话与租约数据模型（PostgreSQL 16）"

@facts
| 角色权限 | `scenemill_app` 必须设为 `NOBYPASSRLS`，三张表全部开启 `FORCE RLS` |
| 租户绑定 | 事务局部 `set_config('app.current_tenant_id', ?, true)`，未设 GUC 返回 0 行 |
| 租约续期 | 30 秒租约配合 10 秒 `.unref()` 心跳续租，全程零 `SELECT ... FOR UPDATE` |
| 事务边界 | Java 到 Worker 的内网 HTTP 流调用严格放在数据库事务外执行 |

## 轻量化裁剪带来了哪些收益与实测表现？ {#comparison-and-metrics}

去掉 `dsh-base` 后，Worker 镜像压至 399 MB，活跃峰值内存约 78 MiB，远低于 512 MiB 容器上限。[](source:poc-readme)

| 评估维度 | 浏览器端 DSH | 全量容器 DSH | 轻量云端 DSH（本方案） |
| --- | --- | --- | --- |
| Safari / 移动端兼容 | OPFS 同步锁受限 {bad:阻塞} | 服务端运行 | 纯 UI 客户端 {good:全端可用} |
| 容器镜像与攻击面 | 无服务端容器 | 约 2 GB + Shell/PTY {bad:偏重} | 399 MB + 只读根文件系统 {good:极简} |
| 内存占用与缩零 | 占用浏览器内存 | 常驻会话难缩零 {caution:高成本} | 峰值 78 MiB，空闲 60s 缩零 {good:弹性} |
| 多租户与计费治理 | 凭证暴露风险 {bad:难控} | 需重写鉴权层 | 复用 Java BFF + RLS + 代理 {good:统一} |

```mermaid title="DSH Worker 实测内存对比（MiB，2026-12-01 Docker 29.4 实测）"
xychart-beta
  x-axis ["空闲基线", "活跃Turn峰值", "60s回收后", "容器内存上限"]
  y-axis "MiB" 0 --> 550
  bar "实测与上限" [26, 78, 25.6, 512]
```

@facts
| 镜像体积 | 399 MB（仅保留最小 Cordis 运行时、`zod` 与 `@standard-schema/spec`） |
| 冷启动耗时 | 本地基础镜像缓存下，从 `docker compose up` 到 E2E 通过约 12 秒 |
| 硬杀恢复 | `docker kill -9` 后从 PG 重放事件并补写 `turn/end { interrupted }` |
| 错误契约 | Worker 流中途断开时，前端收到 `turn_error { code: WORKER_UNAVAILABLE }` |

## 第二轮审查加固与上线前核对清单 {#hardening-checklist}

第二轮代码审查补齐了续租心跳、墙钟超时、并发互斥、严格 fail-closed 租户隔离与内网 LLM 代理。[](source:poc-readme)

- [ ] 在宿主机运行 `worker-smoke.test.mjs`，确认 5 个离线测试套全部通过
- [ ] 使用 JDK 21 运行 `mvn clean test`，验证 PG 16 `FORCE RLS`、续租与 LLM 代理单测
- [ ] 执行 `docker compose up --build -d` 与 `bash scripts/verify-e2e.sh`，核对硬断言退出码为 0
- [ ] 核对容器 `docker stats` 峰值内存低于 100 MiB，且 60 秒后 `activeHandles` 归零
- [ ] 确认生产环境替换默认 `WORKER_INTERNAL_SECRET` 与 `JWT` 密钥后再开放流量
