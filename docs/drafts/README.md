---
description: "DSH 研究草稿的目录级导读：按 Agentic UI、Browser-Native、Cloud/Durable Agent 和工程运营分组，说明研究结论、证据层级、推荐阅读路径与 PoC 入口。"
---

# DSH 研究草稿导读

## Summary

最新可运行入口：[成熟 React SaaS 三路线同口径实验](saas-agentic-ui-comparison-poc/README.md)及其[复杂续约实验](saas-agentic-ui-comparison-poc/complex/README.md)。前者在同一 Browser-Native DSH Loop 上，分别用原生 DSH UI、assistant-ui、CopilotKit 接入相同业务组件和 mock API；后者让 assistant-ui 与 CopilotKit 在真实 Chrome、Playwright WebKit 上完成同一跨客户批量续约流程，并核对工具结果、业务 receipt 与版本冲突。先读基础[验收说明](saas-agentic-ui-comparison-poc/manual-acceptance.md)和[测试记录](saas-agentic-ui-comparison-poc/test-results.md)，复杂操作按其[手动验收](saas-agentic-ui-comparison-poc/complex/manual-acceptance.md)；选型判断以[Web UI 评估](dsh-web-ui-quality-and-agentic-ui-framework-assessment.md#三份-poc-后的路线重评)为准。

`docs/drafts/` 保存 DSH 当前阶段的跨包研究、架构判断、实施方案、PoC 和工程备忘。本文是这个目录的入口，不替代各专题文档，也不是 DSH 已发布运行时行为的权威说明。

如果只想理解最近关于 Agentic UI 和 Browser-Native DSH 的大图景，先读本文的[研究总览](#研究总览)，再读[综合报告](dsh-browser-native-agentic-ui-research.md)、[Web UI 与框架选型评估](dsh-web-ui-quality-and-agentic-ui-framework-assessment.md)和[外部 SaaS Agentic UI 报告审阅](saas-agentic-ui-report-review.md)，然后查看[browser-native-dsh-poc](browser-native-dsh-poc/README.md)、[assistant-ui 增量 PoC](assistant-ui-browser-native-dsh-poc/README.md)和[CopilotKit 增量 PoC](copilotkit-browser-native-dsh-poc/README.md)。

当前最重要的事实边界是：Browser-Native v2 PoC 已验证真实 DSH Agent Loop 可在 Dedicated Worker、同源 LLM proxy 和远程 Session persistence 上运行；当前产品默认执行面已转为 **durable-first**（服务端 durable host 执行主 composer 的 turn，Worker 仅在 durable 不可用时降级并在界面明示），两者共用同一 6 工具 roster。[现状入口](browser-native-dsh-poc/CURRENT-STATE.md)给出该结论、一键回归与未闭环项。基础同口径实验又让 DSH 原生 UI、assistant-ui 和 CopilotKit 在相同 mock SaaS 任务、工单、账单组件/API 上完成业务闭环。复杂续约实验第一阶段以 CopilotKit 为主验收路线，验证了跨页面上下文、共享业务组件、原生 frontend tool/HITL、取消、刷新和写权恢复；随后 assistant-ui 也在同一个复杂真实模型故事的 Chrome 与 Playwright WebKit 入口跑通。DSH 原生入口保留 scripted 复杂故事证据，未完成等量真实模型复杂矩阵。它们仍是 mock 业务和受控 PoC，不证明生产 SaaS API、权限、事务、receipt 或多租户安全。研究中的 SaaS 前提是“已有丰富业务 GUI，但没有聊天层”：三条路线都是新增唯一聊天/Agentic UI 层，不取代原有业务页面，也不应并行挂载多套可见聊天层。

当前判断按场景分层：assistant-ui 与 CopilotKit 都完成同一复杂真实模型故事；在 DSH 默认 Loop 必须是唯一执行者的设定下，assistant-ui 目前需要维护的适配责任更窄、总接入成本更低。CopilotKit 的前端工具和 HITL 确有真实应用交互价值，但需要 DSH 专属 AG-UI 分段适配，本轮未显示它减少业务实现或测试步骤；若大量复用其应用交互能力，可再做盈亏平衡验证。DSH 原生 UI 适合愿意采用 DSH Client/Conversation/Slot 体系的产品，但没有完成等量真实模型复杂矩阵。完整证据见[统一选型评估](dsh-web-ui-quality-and-agentic-ui-framework-assessment.md#三份-poc-后的路线重评)和[复杂实验评估](saas-agentic-ui-comparison-poc/complex/design-and-assessment.md)。

Browser-Native 的交互恢复证据区分默认 legacy HITL 与临时 timed HITL：timed schema 在 Chrome 中可于刷新后按原 callId 恢复并接收迟答；后续官方 composer 已加入显式 Stop，并用 Chrome Worker/DSH 验证 legacy 与 timed 活动等待均以 `aborted` 收束且没有后续写入。Escape stop shortcut 仍忽略 pending interaction，关闭 keyed 问题卡仍只隐藏、不取消。详见[timed HITL 生命周期验证](browser-native-dsh-poc/timed-hitl-lifecycle-validation-plan.md)、[活动 HITL Stop 计划](browser-native-dsh-poc/active-hitl-stop-validation-plan.md)和[进度](browser-native-dsh-poc/active-hitl-stop-validation-progress.md)。

## Table of Contents

- [如何使用这个目录](#如何使用这个目录)
- [研究总览](#研究总览)
- [推荐阅读路径](#推荐阅读路径)
- [Agentic UI 与 Browser-Native](#agentic-ui-与-browser-native)
- [Web UI 质量与框架选型](#web-ui-质量与框架选型)
- [外部 SaaS Agentic UI 报告审阅](#外部-saas-agentic-ui-报告审阅)
- [Cloud Agent、Durability 与隔离](#cloud-agentdurability-与隔离)
- [工程实现与运营](#工程实现与运营)
- [Browser-Native PoC 目录地图](#browser-native-poc-目录地图)
- [PoC 手动验收与经验](#poc-手动验收与经验)
- [证据层级与状态标记](#证据层级与状态标记)
- [当前统一结论](#当前统一结论)
- [维护规则](#维护规则)
- [Dev Note](#dev-note)

-----

## 如何使用这个目录

### 五分钟了解大图景

1. 阅读本文的[研究总览](#研究总览)和[当前统一结论](#当前统一结论)。
2. 阅读[Browser-Native 环境下实现 Agentic UI：DSH 综合深度调研报告](dsh-browser-native-agentic-ui-research.md)的 Summary、[PoC 事实核查](dsh-browser-native-agentic-ui-research.md#dsh-与-poc-的事实核查)和[最终判断](dsh-browser-native-agentic-ui-research.md#最终判断)。
3. 阅读 [DSH Web UI 实现质量与 Agentic UI 框架选型评估](dsh-web-ui-quality-and-agentic-ui-framework-assessment.md)的[结论先行](dsh-web-ui-quality-and-agentic-ui-framework-assessment.md#结论先行)、[三份 PoC 后的路线重评](dsh-web-ui-quality-and-agentic-ui-framework-assessment.md#三份-poc-后的路线重评)和[按产品场景选择集成位置](dsh-web-ui-quality-and-agentic-ui-framework-assessment.md#按产品场景选择集成位置)。
4. 阅读[外部 SaaS Agentic UI 报告审阅](saas-agentic-ui-report-review.md)，区分可保留的工程方法、已核实的官方能力和不应继续传播的行业化表述。
5. 阅读 [Browser-native DSH PoC 现状入口](browser-native-dsh-poc/CURRENT-STATE.md) 的架构结论、回归入口与未闭环项，再按需读 [PoC README](browser-native-dsh-poc/README.md) 的当前实现快照和验证章节。
6. 如果要验证“assistant-ui 接管聊天、DSH 保留执行和 Session 事实”，运行 [assistant-ui + Browser-Native DSH 增量 PoC](assistant-ui-browser-native-dsh-poc/README.md)。
7. 阅读 [Browser-Native 工具清单与配置裁剪调研](browser-native-dsh-poc/browser-native-tool-roster-and-configuration-research.md)，理解为什么当前 PoC 会继承不适用的主机工具，以及 Browser-specific preset 的配置落点。
8. 需要理解复杂 SaaS 场景时，继续读[复杂续约实验设计](saas-agentic-ui-comparison-poc/complex/design-and-assessment.md)和[复杂实验测试记录](saas-agentic-ui-comparison-poc/complex/test-results.md)；前者拥有架构判断，后者拥有实际通过与未执行边界。
9. 需要亲自验收时，按 [Browser-Native DSH PoC 手动验收说明](browser-native-dsh-poc/manual-acceptance.md)启动基础入口；复杂场景按[复杂实验手动验收](saas-agentic-ui-comparison-poc/complex/manual-acceptance.md)启动，并按文档标注区分三路线基础对照和 CopilotKit 主验收。

### 三十分钟形成技术判断

按主题分组阅读。组内保持写入顺序，编号保持原值，既有账本里的“drafts 索引 N”引用仍可按编号定位；每条保留原有结论摘要，详细证据在链接文档内。

| 分组 | 编号 | 建议先读 |
| --- | --- | --- |
| 研究与方案 | #1–#9 | #1 事实核查、#2 UI 评估、#6 实施方案 |
| 早期持久化与恢复 | #10–#20 | #10 高价值验证、#13 恢复边界、#16 OPFS 大文件 |
| 交接、HITL 与传输 | #21–#32 | #22 handoff 安全、#24 timed HITL、#26 传输可靠性 |
| 跨存储与分块传输 | #33–#44 | #33 跨存储恢复、#36 分块上传、#40 本地写权 |
| 能力、审批与 Session 编排 | #45–#57 | #47 权限审批、#50 审批完整性、#56 Session 连续性 |
| 跨标签、后台与安全 | #58–#68 | #58 跨标签审批、#62 关页语义、#68 Worker 隔离 |
| 性能、准入与本地加固 | #69–#83 | #69 性能基线、#76 准入控制、#80 本地后端准入 |
| 格式、边界与 durable | #84–#101 | #85 路径穿越、#92 durable 重启、#100 导出导入 |
| 产品、安全与就绪度 | #102–#114 | #102 黄金路径、#110 16 Session UI、#111 就绪度、#114 威胁模型 |

#### 研究与方案

1. [DSH Agentic UI 事实核查](dsh-agentic-ui-research.md)：理解既有 SaaS GUI、DSH Tool view、Conversation Node 和业务 API 的关系。
2. [DSH Web UI 实现质量与 Agentic UI 框架选型评估](dsh-web-ui-quality-and-agentic-ui-framework-assessment.md)：理解当前 UI 的工程质量、具体交互闭环、通用能力缺口和第三方方案的职责边界。
3. [Browser-Native Agent Loop 研究](dsh-browser-native-agent-loop-research.md)：理解 Agent Loop 驻留位置、浏览器 Tool、同源 LLM proxy 和相关生态。
4. [Browser-Native Runtime 研究](dsh-browser-native-runtime-research.md)：理解 Worker、Cloud Workspace、本机桥接、持久化和 owner handoff 的运行时限制。
5. [dsh-TUI 参考架构启发备忘](dsh-tui-reference-architecture-memo.md)：区分可迁移的 Session adapter、能力发布、回放和恢复纪律，以及不能迁移的 TTY/Node 主机假设。
6. [Browser-Native 实施方案](dsh-browser-native-agent-implementation-plan.md)：查看协议、包归属、测试矩阵、迁移和上线限制。
7. [Browser-Native PoC v2 规划与进度](browser-native-dsh-poc/browser-native-dsh-plan-v2.md)和[进度记录](browser-native-dsh-poc/browser-native-dsh-progress-v2.md)：区分设计提案与实际验证。
8. [assistant-ui + Browser-Native DSH 增量 PoC](assistant-ui-browser-native-dsh-poc/README.md)：验证第三方聊天层不另建 Agent Loop，如何通过 DSH Session Controller 接入真实 Worker Host。
9. [Browser-Native Durable Workspace 规划与进度](browser-native-dsh-poc/durable-workspace-plan.md)及[实施记录](browser-native-dsh-poc/durable-workspace-progress.md)：验证 OPFS/IndexedDB 本地 bytes、pending/retry 恢复和真实 DSH 文件工具在 Worker 重建后的行为；其中模型无关的 503 刷新恢复入口是 [durable-workspace-recovery.e2e.mjs](browser-native-dsh-poc/tests/durable-workspace-recovery.e2e.mjs)。
#### 早期持久化与恢复

10. [Browser-Native 高价值验证计划](browser-native-dsh-poc/high-value-validation-plan.md)及[进度](browser-native-dsh-poc/high-value-validation-progress.md)：验证上传失败、commit unknown、Workspace writer lease/fencing、文件操作矩阵和 Session/Workspace receipt 协调；明确哪些仍未接入 Agent Loop。
11. [Browser-Native 下一批 P0 验证计划](browser-native-dsh-poc/next-high-value-validation-plan.md)及[实施进度](browser-native-dsh-poc/next-high-value-validation-progress.md)：Chrome 已验证本地 snapshot/blob 损坏时 fail closed、真实 IndexedDB abort 的错误与 retry 保留、真实 DSH `write` 工具产生 PoC-only Session receipt，以及 receipt append 中断后杀 Worker、刷新并重开同一 Session 的恢复；quota/eviction、浏览器进程崩溃和带 Workspace lease 的完整页面生命周期仍未验证。
12. [Browser-Native 下一批验证计划](browser-native-dsh-poc/next-round-validation-plan.md)及[进度](browser-native-dsh-poc/next-round-validation-progress.md)：三项真实 Chrome/Worker 验证均通过 scripted LLM，包括已提交 Workspace 缓存清除后重建、Agent `write → read → edit → write` 的 Session receipt 对账，以及同标签页刷新后含“resume 已成功但响应丢失”注入的 writer lease 恢复与旧 token fencing；真实模型、quota/eviction 和 OS 级浏览器进程崩溃未验证。
13. [Browser-Native 恢复边界验证计划](browser-native-dsh-poc/recovery-boundary-validation-plan.md)及[实测进度](browser-native-dsh-poc/recovery-boundary-validation-progress.md)：真实 Chrome 验证 DSH `write` 在本地 durable 前/后的 Worker 强制终止及 `TOOL_OUTCOME_UNKNOWN` 恢复、本地损坏数据导出、双标签 writer lease 倒计时重试与 fencing；Safari、真实模型和 OS 级浏览器崩溃未验证。
14. [Browser-Native 交互与恢复验证计划](browser-native-dsh-poc/browser-runtime-integrity-validation-plan.md)及[实测进度](browser-native-dsh-poc/browser-runtime-integrity-validation-progress.md)：Chrome/scripted LLM 验证默认问答与工作目录工具、清除浏览器缓存后 backend 503 时 fail-closed、真实 Worker 写权交接，并回归缓存重建和 mutation/snapshot crash window；自然 eviction、OS crash、Safari、多实例 backend 和真实模型工具选择未验证。
15. [Browser-Native 完整性与生命周期验证计划](browser-native-dsh-poc/next-integrity-and-lifecycle-plan.md)及[进度](browser-native-dsh-poc/next-integrity-and-lifecycle-progress.md)：真实 Chrome 验证冷 hydrate 分块 hash、OPFS orphan 保守回收、durable pagehide 本地屏障，以及 Session receipt、Workspace commit unknown 与 writer fencing 的组合恢复；不把结果外推为块级 delta、后台 Agent 或跨存储原子事务。
16. [OPFS 外置大文件的 DSH 工具闭环计划](browser-native-dsh-poc/opfs-agent-file-tools-validation-plan.md)及[进度](browser-native-dsh-poc/opfs-agent-file-tools-validation-progress.md)：真实 Chrome Worker/DSH Host 在 12 MiB 冷 hydrate 文件上验证 scripted `read → grep → edit → read` 和刷新恢复；后续 64 MiB copy-on-write edit 的当前资源证据见第 34 项，不沿用早期 materialize 路径的容量结论。Browser-native `grep`/`glob` 不等同 ripgrep。
17. [Browser-native 文件工具与载荷安全计划](browser-native-dsh-poc/browser-file-tools-validation-plan.md)及[进度](browser-native-dsh-poc/browser-file-tools-validation-progress.md)：验证 Worker 内置 `grep`/`glob`、搜索和编辑载荷上限、失败后继续以及取消 helper 后的 Worker 可用性；真实模型自主选工具仍未由本批证明。
18. [Browser-Native 能力预检与插件兼容性计划](browser-native-dsh-poc/browser-capability-preflight-plan.md)及[进度](browser-native-dsh-poc/browser-capability-preflight-progress.md)：集中声明 Worker profile 的能力，验证 boot 前 fail-closed 预检、默认 profile 的受限 Shell 语义和真实 LLM 独立 roster 回归；不把静态清单或模块加载外推为全部插件兼容。
19. [Workspace 持久化 metadata 与 blob 生命周期验证计划](browser-native-dsh-poc/durable-metadata-and-blob-lifecycle-validation-plan.md)及[进度](browser-native-dsh-poc/durable-metadata-and-blob-lifecycle-validation-progress.md)：验证 backend 冷启动对损坏 metadata 的 fail-closed、文件/MinIO blob GC 对跨 Workspace 引用和 pending upload 的保留，以及未知 staging metadata 的保守保留；不推断多实例对象存储安全或生产云行为。
20. [Browser-Native 深度运行时验证计划](browser-native-dsh-poc/next-deep-runtime-validation-plan.md)及[进度](browser-native-dsh-poc/next-deep-runtime-validation-progress.md)：验证长 Session 刷新 hydrate、同 turn 并行只读工具、`assistant/attempt` append 失败收束和大文件 materialize/external backing 边界；Safari、自然 eviction、OS crash、多实例 backend 和真实 LLM 大型 tool args 仍未验证。
#### 交接、HITL 与传输

21. [Browser-Native 会话目录与观察交接验证计划](browser-native-dsh-poc/next-catalog-observer-bridge-validation-plan.md)及[进度](browser-native-dsh-poc/next-catalog-observer-bridge-validation-progress.md)：验证初始 handoff receipt、Session catalog 分页、多观察者单写者和跨边界载荷预算；其中 handoff 安全结论已由第 22 项的后续复核取代，不外推为分布式 HA 或云端 Durable Worker。
22. [Browser-Native handoff 安全与恢复验证计划](browser-native-dsh-poc/next-handoff-security-and-recovery-plan.md)及[进度](browser-native-dsh-poc/next-handoff-security-and-recovery-progress.md)：修复并验证旧 owner 重放取回新 bearer、旧 receipt 凭据迁移、未结算工作拒绝、rename 后 unknown durability、响应丢失与并发 fencing；handoff 仍只转移 PoC Session 写权，不启动 Cloud Agent。
23. [Browser-Native handoff 安全点验证计划](browser-native-dsh-poc/next-session-handoff-safe-point-plan.md)及[进度](browser-native-dsh-poc/next-session-handoff-safe-point-progress.md)：由服务端从 DSH Session event log 判定 turn、step 与工具是否已结算；覆盖 caller 伪报 pending 列表、append/handoff 竞态和真实 Chrome Worker 活跃 turn，不宣称 Workspace/Session 双 lease 原子转移。
24. [Browser-Native timed HITL 生命周期验证计划](browser-native-dsh-poc/timed-hitl-lifecycle-validation-plan.md)及[进度](browser-native-dsh-poc/timed-hitl-lifecycle-validation-progress.md)：Chrome/Worker 验证同轮回答、超时迟答、刷新后原 callId 恢复和 durable answer 去重；活动问答 Stop 的后续验证见专门计划。
25. [Browser-Native 活动 HITL Stop 验证](browser-native-dsh-poc/active-hitl-stop-validation-plan.md)及[进度](browser-native-dsh-poc/active-hitl-stop-validation-progress.md)：官方问答 composer 的显式 Stop、legacy/timed DSH cancellation、continued question 负例和真实 LLM smoke。
26. [Browser-Native Session 传输可靠性验证](browser-native-dsh-poc/session-transport-resilience-validation-plan.md)及[进度](browser-native-dsh-poc/session-transport-resilience-validation-progress.md)：验证 append 限额切批、已提交响应丢失后的 seq 对账、连续 503 后恢复、Workspace receipt 单次结算与真实 LLM 冒烟；不宣称 pending outbox、Worker 终止恢复或 Session/Workspace 原子事务。
27. [Browser-Native Worker 启动前运行期能力探测](browser-native-dsh-poc/runtime-capability-probe-validation-plan.md)及[进度](browser-native-dsh-poc/runtime-capability-probe-validation-progress.md)：Chrome 验证 IndexedDB outbox、同源 backend 和可选 OPFS 的实际可用性；必要探测失败时不创建 Host、不发送 Session/LLM 请求，恢复后继续 scripted turn，并另行记录真实 LLM smoke。
28. [Browser-Native 运行期能力发布与撤销](browser-native-dsh-poc/runtime-capability-publication-validation-plan.md)及[进度](browser-native-dsh-poc/runtime-capability-publication-validation-progress.md)：验证 DSH Session request header 与模型 schema 一致、本地 Workspace durability 失败后撤销工具并拒绝迟到调用、云端 commit pending 与本地失败的区分，以及刷新后由新 Worker 恢复工具；quota 故障时序使用 scripted Chrome E2E，另有真实 LLM 普通读写烟测。
29. [Browser-Native Worker 控制通道连续性验证](browser-native-dsh-poc/next-control-channel-conformance-validation-plan.md)及[进度](browser-native-dsh-poc/next-control-channel-conformance-validation-progress.md)：验证页面与 Worker 控制帧的 `control-ready` 基线、连续 `channelId/seq`、重复去重、跳号/同序冲突 fail-closed 和刷新后的新通道；真实 LLM 只做普通文件 smoke，不把控制通道当作 Session event log。
30. [Browser-Native 控制通道载荷约束验证](browser-native-dsh-poc/next-control-payload-bounds-validation-plan.md)及[进度](browser-native-dsh-poc/next-control-payload-bounds-validation-progress.md)：验证 exact-key schema、4 KiB UTF-8 文本与 16 KiB JSON frame 上限、未知/循环数据拒绝、诊断脱敏及坏帧后的新 Worker 状态恢复；真实 LLM 只验证普通 DSH 文件闭环未受影响。
31. [Browser-Native 复制标签页恢复隔离验证](browser-native-dsh-poc/next-tab-recovery-isolation-validation-plan.md)及[进度](browser-native-dsh-poc/next-tab-recovery-isolation-validation-progress.md)：Chrome 复现并阻断 opener 复制 Workspace-only、Session-only 和完整恢复凭据；验证无 Web Locks fail-closed、刷新接管、旧 fencing 拒绝及同 Session 单次续聊。BFCache 只测合成 `pagehide.persisted`，不替代真实往返；真实 LLM smoke 单独验证普通文件恢复。
32. [Browser-Native Workspace 并发 revision 与长编辑 fencing](browser-native-dsh-poc/workspace-concurrent-revision-validation-plan.md)及[进度](browser-native-dsh-poc/workspace-concurrent-revision-validation-progress.md)：验证 observer read 与 owner commit 竞态、1,000-entry manifest 下轻量 revision API 的响应规模，以及 32 MiB OPFS edit 期间 writer lease 转移；Chrome scripted 竞态与真实 LLM 普通文件 smoke 分开记录，不外推为跨存储事务、多 backend HA 或生产对象存储。

#### 跨存储与分块传输

33. [Browser-Native DSH 跨存储工具恢复验证](browser-native-dsh-poc/cross-store-tool-recovery-validation-plan.md)及[实施进度](browser-native-dsh-poc/cross-store-tool-recovery-validation-progress.md)：Chrome scripted DSH `write` 验证 receipt Session flush 已 durable、响应丢失后终止 Worker 并重启同 dataDir backend；刷新后不重放 prompt、工具或 commit，receipt outbox 对账完成。真实 LLM 普通文件闭环已单独完成；OS/自然存储故障、跨存储事务和流式 UI 响应性仍未验证。
34. [Browser-Native 跨存储 checkpoint 与业务副作用对账](browser-native-dsh-poc/cross-store-checkpoint-reconciliation-plan.md)及[实施进度](browser-native-dsh-poc/cross-store-checkpoint-reconciliation-progress.md)：operation ledger 绑定 Workspace、Session 和 mock 业务 receipt，Chrome Worker/OPFS/IndexedDB 响应丢失恢复后只保留一次业务副作用；真实 LLM 只完成普通文件 smoke，单进程 JSON ledger、多实例 backend 与跨存储原子事务仍未验证。
35. [OPFS 标准工具资源包络验证](browser-native-dsh-poc/opfs-standard-tool-envelope-validation-plan.md)及[实施进度](browser-native-dsh-poc/opfs-standard-tool-envelope-validation-progress.md)：Chrome 验证 12/64 MiB 标准文件工具、4×16 MiB 冷工作集、Worker heap 采样与 64 MiB commit unknown 恢复；真实 LLM 普通文件 smoke 单独通过。该批记录完整变化文件上传；当前固定偏移复用的成本和限制见[分块复用计划](browser-native-dsh-poc/chunk-reuse-upload-validation-plan.md)及[进度](browser-native-dsh-poc/chunk-reuse-upload-validation-progress.md)。采样和算法计数不代表进程内存上限或全部 I/O。
35. [Browser-Native Workspace 内容定义分块验证](browser-native-dsh-poc/content-defined-chunking-validation-plan.md)及[实测进度](browser-native-dsh-poc/content-defined-chunking-validation-progress.md)：18 个 Chrome Dedicated Worker/OPFS workload 比较 gear-based CDC 与固定偏移上行估算、块长分布、读取和 hash 成本；8/8 核心移位场景达到准入门槛。合成原始结果见[Chrome 数据](browser-native-dsh-poc/content-defined-chunking-chrome-results.json)，实际上传与恢复另见[协议验证](browser-native-dsh-poc/content-upload-protocol-validation-progress.md)。
36. [Browser-Native 内容分块上传协议规划](browser-native-dsh-poc/content-upload-protocol-validation-plan.md)及[实施进度](browser-native-dsh-poc/content-upload-protocol-validation-progress.md)：显式 CDC 协商、实际缺块 HTTP 上传、来源授权、完整文件验证、同 operation 重启续传与服务端 I/O 成本；保留默认固定分块和完整 blob 权威。
37. [Browser-Native 不可变块对象存储规划](browser-native-dsh-poc/chunk-object-storage-validation-plan.md)及[实施进度](browser-native-dsh-poc/chunk-object-storage-validation-progress.md)：验证复用块引用、文件版本、pending GC、重启恢复与实际磁盘成本；完整文件 hash 和 manifest CAS 仍独立于块上传。
38. [Browser-Native 验证下载流规划](browser-native-dsh-poc/verified-stream-download-validation-plan.md)及[实施进度](browser-native-dsh-poc/verified-stream-download-validation-progress.md)：针对冷恢复读取放大验证有界读取、OPFS 完整性发布、取消和 GC 引用释放；成本与真实模型分别验收。
39. [Browser-Native 缓存发布恢复规划](browser-native-dsh-poc/cache-publication-recovery-validation-plan.md)及[实施进度](browser-native-dsh-poc/cache-publication-recovery-validation-progress.md)：验证持久化下载意图、跨 Worker 本地互斥、pending/retry 保护和强制终止后的恢复；不将可重建 cache 与唯一的本地副本混同。
40. [Browser-Native 本地写权与代际规划](browser-native-dsh-poc/local-writer-fencing-validation-plan.md)及[实施进度](browser-native-dsh-poc/local-writer-fencing-validation-progress.md)：验证 snapshot ABA、失效 Worker、保留式 IndexedDB 升级与完整 Host 接管，区分本地 epoch、Web Lock 和远端 lease。
41. [Browser-Native 只读 range backing 规划](browser-native-dsh-poc/observer-range-backing-validation-plan.md)及[实施进度](browser-native-dsh-poc/observer-range-backing-validation-progress.md)：验证多观察者私有 OPFS、完整 hash、驻留预算、alias、强杀回收和完整 Host 的 read/grep/stale，不触碰 writer metadata。
42. [Browser-Native 独立业务 API 幂等与未知副作用验证](browser-native-dsh-poc/external-business-idempotency-validation-plan.md)及[实施进度](browser-native-dsh-poc/external-business-idempotency-validation-progress.md)：独立 HTTP 业务服务持有 durable idempotency receipt，Chrome Worker/OPFS/IndexedDB 验证响应丢失、服务/backend 重启、查询不可用、并发重试和身份/payload 冲突；不把 PoC JSON store 外推为生产 exactly-once 或跨存储原子事务。

43. [Browser-Native 并行 Agent Loop 与 Workspace writer fencing](browser-native-dsh-poc/concurrent-agent-execution-validation-plan.md)及[进度](browser-native-dsh-poc/concurrent-agent-execution-validation-progress.md)：真实 Chrome 双 Worker/DSH Host 在共享 authority 下并发运行独立 Session，验证双 backend LLM 路由、owner/observer 工具权限和 32 MiB 长 edit 的 lease 接管 fencing；真实 LLM 另验证普通文件工具与刷新恢复，未证明生产 HA、模型自主冲突协调或渐进 UI 流式效果。
44. [Browser-Native Worker 运行时模块追踪](browser-native-dsh-poc/worker-runtime-module-trace-validation-plan.md)及[进度](browser-native-dsh-poc/worker-runtime-module-trace-validation-progress.md)：将 packer 静态 request graph 与 Chrome scripted/真实 LLM Worker trace 对账；结果只覆盖执行过的模块请求，不证明 Node 兼容性、全部插件能力或未触发模块不可达。
#### 能力、审批与 Session 编排

45. [Browser-Native Node 文件能力验证](browser-native-dsh-poc/node-builtin-file-capability-validation-plan.md)及[进度](browser-native-dsh-poc/node-builtin-file-capability-validation-progress.md)：真实 Chrome 验证 DSH `ctx.fs` 工具路径、同一 VFS 的 Node shim 直接读取、grep fallback、OPFS durable edit 和 `node:net.createServer()` 拒绝；Worker 级 trace 不采集参数，且不能归因到单个工具或证明 Node API 完整兼容。
46. [Browser Worker DSH skill 文件系统集成验证](browser-native-dsh-poc/worker-skill-filesystem-validation-plan.md)及[进度](browser-native-dsh-poc/worker-skill-filesystem-validation-progress.md)：validation-only Chrome profile 运行真实 `dsh-skill-filesystem`、`dsh-skill` 和 `dsh-tool-skill`，验证 VFS watcher、目录变化、Session catalog、OPFS 保存失败、同 Session 刷新和真实 LLM；结果不启用默认 Browser profile，也不证明页面关闭后 watcher 持续运行。
47. [Browser-Native 权限与审批生命周期验证](browser-native-dsh-poc/permission-approval-lifecycle-validation-plan.md)及[进度](browser-native-dsh-poc/permission-approval-lifecycle-validation-progress.md)：Chrome Worker 复用正式权限预设、沙箱和审批服务，验证只读拒绝、工作区写入、审批拒绝、Full access 风险确认及 Session 权限事件；真实 LLM 仅做普通 smoke，`allowed-once`、取消/超时和强杀后专门恢复仍未验证。
48. [Browser-Native Session 挂载与恢复验证](browser-native-dsh-poc/session-mount-lifecycle-validation-plan.md)及[进度](browser-native-dsh-poc/session-mount-lifecycle-validation-progress.md)：真实 Chrome Dedicated Worker 验证三个 Session 的 active/parked 投影、history-before-live、重复事件、owner 状态、Worker identity 重连和 dispose 后 unknown/late result；真实 LLM 仅复跑普通文件与刷新恢复，不把 PoC-local coordinator 写成正式多 Session UI 或后台 Agent。
49. [Browser-Native Session projection 与写权观察验证](browser-native-dsh-poc/session-projection-authority-validation-plan.md)及[进度](browser-native-dsh-poc/session-projection-authority-validation-progress.md)：真实 Chrome Worker 验证 projection baseline、Session 过滤、A/B 切换、reseed、detach/re-attach，以及只读 observer 与同源 writer authority 的分离；真实 LLM 只做普通文件接线 smoke，不证明正式多 Session UI 或后台 Agent。
50. [Browser-Native 审批完整性与 Worker 刷新恢复](browser-native-dsh-poc/approval-integrity-recovery-validation-plan.md)及[进度](browser-native-dsh-poc/approval-integrity-recovery-validation-progress.md)：Worker projection 只展示仍锚定未结算 `tool/call` 的 FIFO 审批，UI claim 明确不是 durable decision；真实 Chrome 验证正式审批拒绝、Session audit、刷新后的 `TOOL_OUTCOME_UNKNOWN`、无重发 LLM 和无文件副作用。本计划只覆盖 `allowed-once` replay；正式 UI Allow once 与 Agent cancel 由第 51 项验证。
51. [Browser-Native 审批授权与取消结算](browser-native-dsh-poc/approval-settlement-lifecycle-validation-plan.md)及[进度](browser-native-dsh-poc/approval-settlement-lifecycle-validation-progress.md)：Chrome 验证正式 UI Allow once 与唯一文件副作用、同一模型响应中两项 exclusive bash 调用的串行允许/拒绝、Worker test MessagePort 触发的公开 Agent `cancel()` 和后续 turn 恢复；取消路径不代表当前 UI 提供 Stop 控件，同时保留刷新 unknown 回归及真实 LLM 多轮记忆/todo smoke。
52. [Browser-Native 单 Worker 多 Session Agent Loop 验证](browser-native-dsh-poc/same-worker-multi-session-validation-plan.md)及[进度](browser-native-dsh-poc/same-worker-multi-session-validation-progress.md)：Chrome 中一个 Dedicated Worker/Host 同时运行三个真实 DSH Agent Loop，验证并发模型等待、单 Agent 取消、Session 输入隔离和 dispose；真实 LLM 仅回归普通文件/Session 刷新路径，不代表真实模型多 Agent 并发、CPU 并行或容量上限。
53. [Browser-Native 单 Worker CPU 阻塞与协作式让出](browser-native-dsh-poc/single-worker-cpu-contention-validation-plan.md)及[进度](browser-native-dsh-poc/single-worker-cpu-contention-validation-progress.md)：Chrome 156 真实 Worker/DSH Agent Loop 对比同步 CPU 工具阻塞和 cooperative yield，记录 peer Session 响应、取消消息与主线程帧；scripted barrier 提供确定性并发时序，真实 LLM 只回归普通文件/刷新路径，不代表任意工具可抢占、性能 SLA 或容量结论。
54. [Browser-Native 多 Session Worker 隔离验证](browser-native-dsh-poc/next-session-worker-isolation-validation-plan.md)及[进度](browser-native-dsh-poc/next-session-worker-isolation-validation-progress.md)：Chrome 对比共享 Worker 与每 Session 一 Worker 的 CPU 阻塞和强制终止影响，并以 1/2/4 个页面 Worker 各三轮记录资源诊断；独立拓扑目前使用两个同源页面，不是单页 Worker pool，资源样本不能推导每 Worker heap 或生产容量。
55. [Browser-Native Session 编排、route 切换与 admission 验证](browser-native-dsh-poc/next-session-orchestration-validation-plan.md)及[进度](browser-native-dsh-poc/next-session-orchestration-validation-progress.md)：Chrome 156 在一个 Dedicated Worker 中运行三个真实 DSH Agent，验证 active/parked 投影、目标取消、运行中 route switch 拒绝、失败 route 后恢复和 validation-only admission；scripted barrier 不证明真实模型多 Agent 并发，真实 LLM 只回归普通文件与刷新恢复，四 Agent 上限不是生产容量。

56. [Browser-Native Session 连续性验证](browser-native-dsh-poc/next-session-continuity-validation-plan.md)及[进度](browser-native-dsh-poc/next-session-continuity-validation-progress.md)：Chrome 156 在真实 Dedicated Worker 中验证 busy Agent 的 durable next-turn、`keepInbox` 取消保留、resume 后 model route fidelity、闭合 turn fork 和运行中 text open-tail fork；真实 LLM 只回归普通文件/刷新路径，open tool unknown、Workspace fork、跨设备恢复和后台 Agent 仍未验证。
57. [Browser-Native 父 Session 停止的取消传播](browser-native-dsh-poc/subagent-stop-propagation-validation-plan.md)及[进度](browser-native-dsh-poc/subagent-stop-propagation-validation-progress.md)：定义顶层用户 Stop 递归取消活动子 Agent、子 Session 保留、结算通知只入 inbox 不唤醒的语义；Worker 内 `spawn` subagent E2E 与真实 LLM 流式/`bash sleep` 工具执行中断均通过，定向 child interrupt 保持不传播。
#### 跨标签、后台与安全

58. [Browser-Native 跨标签审批归属](browser-native-dsh-poc/cross-tab-approval-validation-plan.md)及[进度](browser-native-dsh-poc/cross-tab-approval-validation-progress.md)：确定审批决策权属于 Session 拥有者标签；并发标签失败关闭且 0 后端请求、0 卡片；拥有者退出后待决审批只结算一次 `TOOL_OUTCOME_UNKNOWN`，不重问、不重放，恢复后新 turn 正常完成。
59. [Browser-Native 附件安全 GC 与增量 hydrate](browser-native-dsh-poc/attachment-gc-validation-plan.md)及[进度](browser-native-dsh-poc/attachment-gc-validation-progress.md)：确定 durable Session `FileBlock` 是唯一引用权威、孤儿需过宽限期、上传代守卫扫描窗口；backend 合同测试与 Chrome E2E 证明在用附件不被删除、孤儿被回收、`scan-stale` 与复用保护生效，重复 hydrate 复用校验结果；定时 sweep 用注入时钟验证年轻孤儿保留、超期删除、interval 回收和第二实例拒绝。
60. [Browser-Native CDP 页面隐藏/冻结能力](browser-native-dsh-poc/cdp-freeze-capability.md)：Chrome 156 自动化会话无法用 `setPageVisibilityOverride`、`setWebLifecycleState` 或虚拟时间暂停制造 hidden/frozen 页面；`Page.setWebLifecycleState('frozen')` 只是 no-op，Worker lease 继续续租，因此不能替代后台标签自然节流的证据。
61. [Browser-Native 跨标签 lease 与审批组合](browser-native-dsh-poc/cross-tab-lease-approval-validation.md)：Session 归属与 Workspace writer lease 正交；并发前台标签无 writer token 且不触达后端，后台 owner 保持 lease 并获批写入 Workspace revision 1，owner 关闭后接管取得新 fencing token，待决审批只结算一次且不重放。
62. [Browser-Native 标签页关闭后的后台 Agent 语义](browser-native-dsh-poc/tab-close-background-agent-semantics.md)：关闭标签即回收 Dedicated Worker，不提供后台续跑；Session 控制权与 writer lease 在 pagehide 释放（2949 ms 接管，TTL 5000 ms），关闭后无 Session event、模型请求或延迟写入；接管时开放工具结算一次 `TOOL_OUTCOME_UNKNOWN`、turn 结算一次 `interrupted`，不重放。
63. [Browser-Native WebKit/Safari 与 OS 级挂起能力](browser-native-dsh-poc/webkit-os-suspend-capability.md)：Playwright WebKit 26.4 的 OPFS `getDirectory()` 在页面与 Worker 均失败且无 sync access handle，preview 在 boot payload 阶段不可用、durable 明确报 `OPFS_SYNC_ACCESS_UNAVAILABLE`；同一 harness 在 Chromium 147 完成 durable/ephemeral 与 turn 对照。Safari 26.6.2 因未开启 `Allow remote automation` 无法建立 WebDriver 会话，落档为环境不可测。`SIGSTOP` Chrome renderer 超过 4 秒 lease TTL 后，backend 判定 `WORKSPACE_OWNERSHIP_LOST`、接管 fencing token 递增；恢复后页面不再续租、拒绝写入，刷新以新 token 恢复。
64. [Browser-Native 真实模型自主委托与父停止取消传播](browser-native-dsh-poc/real-subagent-cancel-validation.md)：真实托管模型 `LongCat-2.5` 仅凭 prompt 自主调用 `subagent`；父子模型流同时进行时停止父 Session，得到 parent `aborted/user`、child `aborted/parent`，停止后无新模型请求、无第二个 turn 或 Session，结算通知在恢复 prompt 前回放；主 GPT 组因配额耗尽未参与，凭据未打印或落盘。
65. [Browser-Native 刷新与 Worker 崩溃的在途 turn 恢复](browser-native-dsh-poc/reload-crash-recovery-validation.md)：刷新在 2083 ms（TTL 5000 ms）内恢复同一 Session，持久化前缀逐项不变，只追加三个 closer 与一个 `session/end-seed`；开放工具结算一次 `TOOL_OUTCOME_UNKNOWN`、turn 结算一次 `interrupted`，不重放、不重发模型、延迟写入不落地，同 Session 可继续。CDP `self.close()` 绕过 pagehide 的 Worker 崩溃在 2959 ms 内恢复，`ownerEpoch` 与 fencing token 各递增一次；与关闭标签的差异是刷新/崩溃自动重开并结算，关闭仅在下一次拥有者打开时结算。
66. [Browser-Native 存储边界与故障注入](browser-native-dsh-poc/storage-boundary-fault-injection.md)：真实 `write` 期间的 OPFS 配额失败使工具结果 `isError` 并带 quota 诊断，store 自动重试一次提交完整 revision 1，无半份数据；未确认保存使 Worker 撤下 Workspace 工具（第二 turn 写入 0），刷新 hydrate revision 1 并重发工具后写入 revision 2，首文件不变。正式 `storage-sqlite` 四类注入 4/4：SQLITE_FULL 拒绝且不部分提交、恢复预算后可重试；带 `-wal`/`-shm` 的未 checkpoint 快照可恢复，主文件单副本会丢失 WAL 提交；损坏库拒绝且文件不变；只读库首次写显式失败，主文件与 `-shm` 可写后恢复。
67. [Browser-Native 后台常驻可行性](browser-native-dsh-poc/background-residency-feasibility.md)：Service Worker 无 `self.document`、无 `Worker` 构造器、OPFS 无 `createSyncAccessHandle`，现有 Host/Workspace 写路径无法在其中实例化；三项能力探测与三次关页短作业（零 window client 下约 2.0–2.1 秒完成）、Background Sync 离线注册后 `clients=0` 启动并完成 `sync` 事件，但早期运行观察到作业冻结到新页面打开才继续；`ServiceWorker.stopAllWorkers` 后作业停在 2/12 步且重开不恢复。结论：需要跨关页存活的 Agent turn 仍需服务端常驻 host，Service Worker 只适合短的、幂等后台任务与唤醒。
68. [Browser-Native Worker 隔离与安全](browser-native-dsh-poc/worker-isolation-and-security.md)：Chrome 156 在三套响应头下探测工具执行可达面。Worker 无 `document`/`window`/页面存储/`require`，`process.env` 仅 `DSH_HOME`/`HOME`，`IndexedDB` 可用；同源请求 200，带 ACAO 的跨源响应可读、无 CORS 为 opaque 或 `TypeError`，0 个 `Authorization`，principal cookie 未到达跨源端点（跨源服务仅端口不同且 cookie 有 `Path` 限定）；CSP `connect-src` 使跨源请求在离开 Worker 前被拦截（服务端记录 0 次），COOP/COEP 产生 `crossOriginIsolated=true` 并拦截缺 CORP 的 `no-cors` 加载，CORS 读取不受影响；三套响应头下 scripted `bash` turn 均完成。结论：浏览器不是工具的网络或凭据边界，白名单与凭据隔离需要服务端代理或部署 CSP。
#### 性能、准入与本地加固

69. [Browser-Native 性能基线](browser-native-dsh-poc/performance-baseline.md)：1 个与 4 个并行 Session 的冷启动/hydrate/首个 scripted turn 与 JavaScript 堆。强 GC 后冷启动 `synced` 中位数 2.32 秒与 3.08 秒，hydrate 1.94 秒与 2.71 秒，首个 turn 146 ms 与 213 ms；page 堆约 42.7 MB、Worker 每页约 37.2 MB，两种规模下均不增长，单页合计最坏约 79.9 MB。harness 以环境变量提供可收紧的冷启动/hydrate/单页堆回归阈值，并断言 Workspace 同步、hydrate 历史投影、Worker 数与每页堆平坦。结论：4 个并行 Session 仍在秒级，性能不是引入服务端常驻 host 的理由；扩展成本主要来自 CPU 争用。仅在单台 macOS 开发机 headless Chrome 采样，未覆盖其它浏览器、真实网络/模型、8 个以上 Session 与长时间泄漏。
70. [Browser-Native 会话规模曲线](browser-native-dsh-poc/session-scale-curve.md)：同一 Session 在 100/300 turns（每 turn 一个 `read`、每 20 turns 一个 32 KB 写）下，事件 1,345/4,017、durable JSON 1.55/4.64 MB、hydrate 2.07/2.57 秒、page 堆 77.0/108.5 MB、Worker 堆 41.7/46.2 MB；浏览器存储不随 turn 增长（IDB 恒 221 KB、origin 0.38→0.71 MB、outbox 0），hydrate 无模型重放并可继续。未声明 `contextWindow` 时 301 turns 零 compaction 且每次 mount 警告 `no context capacity`，声明 4,096/8,192 窗口分别在首 turn/第 5 turn 触发，`tool/call` 不重复；按 4 字符/token 推算 128k 窗口约第 200 turn 首次压力 compaction。大读页改为按字节预算截断并 `hasMore` 续读，附合同测试。
71. [Browser-Native 多 Session 争用上限](browser-native-dsh-poc/multi-session-contention.md)：每 Session 独立 BrowserContext 与 Worker，1/8/16 路同时提交 scripted turn。turn 中位数 257/615/1,694 ms、p95 258/757/1,824 ms，冷启动 2.2/5.4/13.8 秒，页堆恒定 46.7 MB，CPU 1.2–1.6/4.5–5.1/5.3–5.8 核；16 路挂载、放行 8 路时中位数 892 ms、p95 1,154 ms，CV 由 0.095 升到 0.199。结论：同时执行 turn 上限 8、冷启动并发 4–8，更多 Session 可挂载但 turn 排队；瓶颈是 Worker/页面调度与单进程 backend 而非内存。一次早先 16 路运行有 3/48 首次 boot fetch 失败、重载恢复，失败率未表征。
72. [Browser-Native 模型流断开与重连](browser-native-dsh-poc/llm-network-interruption.md)：真实 Chrome 中切断上游 SSE（流出 4 字符后）与浏览器到 backend 的 4 条 TCP 连接（流出 8 字符后）。两类中断分别以 `UPSTREAM_LLM_STREAM_FAILED` 与 `BROWSER_NATIVE_STREAM_INTERRUPTED` 收束，后者正文记录 9 个 chunk、8 个文本字符、0 个工具参数字节与 request id，并保留 `OFFLINE-` 前缀；各只产生 1 次上游请求、0 个 retry 事件，浏览器断连无需刷新即恢复，续跑 turn 均完成。Session 43 事件、四个 prompt 各 1 条，刷新前后事件前缀一致；新增合同测试锁定上游断流收束且无 `finish` chunk。默认 provider 因 HTTP 403 配额不足，上游切断仍用本地 SSE stand-in；真实 `LongCat-2.5` smoke 另验证正常流式路径以 `completed` 收束。
73. [Browser-Native 凭据隔离与服务端代理原型](browser-native-dsh-poc/credential-isolation-proxy.md)：Chrome Worker 在 `connect-src 'self'` 下只能经 backend 的 `capability`+`origin`+`pathPrefix`+方法授权代理外联。白名单内请求成功且上游收到注入凭据；白名单外目标、Worker 自带 `authorization`、`file:` scheme 分别返回 `EGRESS_HOST_NOT_ALLOWED`/`EGRESS_FORBIDDEN_HEADER`/`EGRESS_SCHEME_REJECTED` 且目标收到 0 请求；授权路径外 `/admin/secret` 与仅共享字符串前缀的 `/privatex/echo` 返回 `EGRESS_PATH_NOT_ALLOWED`，`POST /private/echo` 返回 `EGRESS_METHOD_NOT_ALLOWED`，`/limited/echo` 连续 4 次返回 `[200,200,429,429]` 且上游只收到 2 次；13 次探针各 1 条审计，路径/方法/限流可追溯且不含 query/凭据；302 不跟随，上游回显凭据只得到 `[REDACTED]`，`set-cookie` 被剥离；Worker 无凭据环境变量，直连被 CSP 拦截。合同测试 64/64。密钥仍位于 backend 进程，审计与 usage 已写入 `dataDir/observability` 并在重启时恢复，限流仍为单进程 capability 级窗口。
74. [Browser-Native 长转录渲染成本](browser-native-dsh-poc/long-transcript-rendering.md)：真实 composer 跑到 300 turns（DOM 15,830 节点、73,485 可见字符），20 步滚动主线程 423.5 ms、无 >50 ms 长任务；12,000 字符两段流式追加在 150 turns 为 391 ms、0 长任务，300 turns 为 909.6 ms、8 个长任务（最长 80 ms、单帧 695 ms）。据此把必须虚拟化的触发线定为 300 turns / 16,000 DOM / 75,000 字符，并修正了 `submitPrompt` 在读页字节预算之后轮询不到最新 `turn/end` 的测试缺陷。
75. [Browser-Native contextWindow 声明与 128k compaction](browser-native-dsh-poc/context-window-compaction.md)：profile 为 `llm-browser-native` 声明 `contextWindow: 131072`、为 `compaction-basic` 声明 `headroomTokens: 16384`，压力线 104,857 tokens 在真实 Chrome 第 29 turn 触发 1 组 compaction；633 个事件、durable 1.78 MB，刷新后 634 个事件完整重建并可继续第 43 turn；`no context capacity`/`headroom tokens` 警告为 0，backend `/config` 不含窗口，证明容量来自 profile。解析顺序为 backend 显式容量优先、profile 兜底、都缺时暴露警告。
76. [Browser-Native 准入控制](browser-native-dsh-poc/admission-control.md)：backend 成为跨标签页权威，同时执行 8 个 turn（FIFO 排队，30 秒超时 503）与同时挂载 16 个 Session（第 17 个 429），`/admission` 暴露队列位置、等待时长与计数器。Chrome 156 用 16 个独立 context/Worker 验证：barrier 固定 admitted turn 后确定观测到 8 active、21–22 queued、位置连续、8 个排队 turn 属不同 Session；释放后全部完成、`timedOut=0`、`maxQueueWaitMs` 276–425 ms，第 17 个挂载被拒。16 路 turn 中位数 875–1,272 ms、p95 906–1,278 ms（对照无上限 1,694/1,824、客户端放行 8 的 892/1,154）；后端准入不消除页面侧 CPU 争用，严格 8 路延迟仍需 Worker 级 gate。合同测试 63/63。
77. [Browser-Native 流式追加性能修复](browser-native-dsh-poc/long-transcript-rendering.md#流式追加性能修复)：`packages/client/ui-chat` 的 `scrollToBottom` 去掉重复测量，流式增长时的尾部落地改为由 `ResizeObserver` 在 layout 之后完成，不再在 commit 内强制全文档布局。300 turns、12,000 字符追加的交替对照：长任务 4–5 → 1 个、长任务总时长 261 → 96 ms、turn 535 → 454 ms、单帧 487 → 450 ms；原 harness 复测为 909.6 → 787.4 ms、8 个/476 ms → 1 个/73 ms、695.4 → 629.1 ms。`content-visibility` 阈值虚拟化与 rAF 合并实测无此收益；真正虚拟化仍未实现。
78. [Browser-Native 断流诊断修复](browser-native-dsh-poc/llm-network-interruption.md#断流诊断修复)：浏览器 response body 读取拒绝不再落入 `UNKNOWN`，PoC LLM adapter 抛出 `BROWSER_NATIVE_STREAM_INTERRUPTED`，正文记录断开前的 chunk、文本字符与工具参数字节，保留 request id 与已收到的部分 delta；E2E 断言 code/正文/requestId/`OFFLINE-` 前缀，真实 `LongCat-2.5` 流式 smoke 通过，续跑 turn 仍完成且无重试。
79. [Browser-Native egress 路径/能力授权、审计与限流](browser-native-dsh-poc/credential-isolation-proxy.md)：白名单细化到 `capability` + `origin` + `pathPrefix` + 方法，路径按段边界匹配；授权外 `/admin/secret`、`/privatex/echo` 与 `POST /private/echo` 分别以 `EGRESS_PATH_NOT_ALLOWED`/`EGRESS_METHOD_NOT_ALLOWED` 拒绝且上游 0 请求；capability 级固定窗口让 `/limited/echo` 连续 4 次得到 `[200,200,429,429]`、上游仅 2 次；13 次探针各 1 条审计，可按 request id 追溯路径/方法/限流且不含 query/凭据。合同测试 64/64；审计默认仅内存，限流为单进程窗口。
80. [Browser-Native 本地后端请求准入](browser-native-dsh-poc/local-backend-hardening.md)：回环 backend 在路由前要求回环 Host 与 API 同源 `Origin`/`Sec-Fetch-Site`，并拒绝凭据形状的查询参数。修复前伪造 Origin 读 manifest、cross-site 取 manifest、伪造 Origin 调 `/llm`、`Host: attacker.example` 探测 health、`?access_token=` 均为 200；修复后分别为 403 `ORIGIN_FORBIDDEN`、403、403、403 `HOST_FORBIDDEN`、400 `CREDENTIAL_IN_QUERY`，同源 `/llm` 仍 200。身份 cookie 保持 HttpOnly/SameSite=Strict/Path 限定；合同测试 5/5、既有 backend 合同 64/64、真实 Chrome scripted E2E 完成。同机进程互认证、预览 origin 内 XSS、owner token 轮换与 Safari/WebKit 未覆盖。
81. [Browser-Native 跨 principal 隔离与拒绝审计](browser-native-dsh-poc/principal-scoped-session-isolation-progress.md)：同一 backend 下两个 principal cookie 读 A 的 manifest/附件/lease 均 403 `WORKSPACE_FORBIDDEN`，读/写 A 的 Session 404 `SESSION_NOT_FOUND`，B catalog 不含 A 的 Session；新增 `app.accessAudit()` 按 principal digest、route、resource、code、status 记录拒绝，保留 200 条且不含原始 principal/cookie/token/附件内容；合同测试 70/70。Chrome A→B→A E2E 因 BN-P2-038 的 fail closed 仍是缺口。
82. [Browser-Native 服务端 durable turn host](browser-native-dsh-poc/durable-host-progress.md)：服务端以 `turnId` 幂等持有文本 turn，关页后继续执行；Chrome 156 中关页 400 ms 后重开标签仍读到相同开场事件与 running 状态，模型释放后读到 6 事件、1 个 `turn/end`、`durableThroughSeq=5`，重放不新增模型请求，第二 turn 完成，重开标签可接管写权，另一 principal 404 `TURN_NOT_FOUND`；`LongCat-2.5` 真实模型完成 `DURABLE_REAL_SMOKE_OK`；Node 合同测试与既有 70/70 通过。运行记录写入 `dataDir/durable-runs.json`，重启以 `DURABLE_HOST_RESTARTED` 结算未完成 turn；产品 UI 只读挂载、取消与重启恢复已补齐，工具/审批闭环与多 backend 仍不完整。
83. [Browser-Native 冷启动镜像下载可靠性](browser-native-dsh-poc/cold-start-reliability.md)：定位 16 路冷启动 boot payload 失败为 Chromium 在冷启动并发多 Worker 大响应体时取消镜像下载（服务端 `finished=false`/`ECONNRESET`，Worker 在 `inflateImageStream` 读 body 抛 `TypeError: Failed to fetch`；页面内并发 fetch 与小文件 Worker fetch 均正常）；`storage/image-fetch.ts` 改为最多 3 次幂等重试，仅重试 `TypeError` 与 408/429/5xx，退避 250 ms × 尝试序号 + 0–250 ms 抖动，4xx 立即失败。spec 5/5；16 路注入每个 Worker 首次 abort 的 E2E 每轮 32 个镜像请求、0 失败；无故障 16 路 × 3 轮 48/48。Chromium 内部取消来源未定位，重试只保证可恢复。
#### 格式、边界与 durable

84. [Browser-Native Session 格式升级路径](browser-native-dsh-poc/session-format-upgrade.md)：backend 镜像 `SESSION_FORMAT_VERSION = 4`，load 时拒绝非当前版本 header（422 `SESSION_FORMAT_UNSUPPORTED`，`details` 带 `storedVersion`/`expectedVersion`），`list` 不返回该会话，非 owner 404，`create` 拒绝旧 header 且不覆盖旧文件；Worker 映射为正式 `SessionFormatUnsupportedError` 并用 `sessionFormatVersionRefusal()` 生成方向感知文案。新合同测试 2/2，既有 backend 合同 80/80。本构建不提供迁移/降级，旧日志原样保留；未模拟旧版浏览器 OPFS 数据或跨主机 `dataDir`。
85. [Browser-Native 路径穿越与文件边界](browser-native-dsh-poc/path-boundary-probing.md)：Workspace 路径、附件/blob、Session/durable id 与静态预览的穿越探测；修复编码分隔符（`%2f`/`%2e`/`%5c`/`%00`）、Windows 盘符与 dist 内根外符号链接。新测试 4/4，相关回归 92/92；未覆盖本地符号链接、多层编码与 Windows 路径语义。
86. [Browser-Native 提示注入驱动的危险动作](browser-native-dsh-poc/prompt-injection-boundaries.md)：恶意工具输出诱导外传/越权写入；egress 白名单拒绝未授权 origin、编码前缀绕过、URL 内嵌凭据与禁用头，未配置 egress 时 404；Workspace 越界写入 400 且根外 canary 不变；跨 principal 附件 403。新测试 4/4；审批默认 `ask` 由既有 E2E 覆盖，未跑真实模型 smoke。
87. [Browser-Native 资源耗尽防护](browser-native-dsh-poc/resource-limits.md)：8 MiB body 上限、并发请求 64/连接 128、30 s 请求与 15 s 头超时、5 s keep-alive、1 s 连接检查；durable 模型超时覆盖响应体读取。9 MiB body 413、并发超出 503 `SERVER_BUSY`、慢 body 2 017 ms 关闭、durable 1 281 ms 结算 `DURABLE_LLM_TIMEOUT`。新测试 4/4；内存上界按路径推算，未采集 RSS，磁盘容量无配额。
88. [Browser-Native durable 工具执行与中途接管](browser-native-dsh-poc/durable-tool-continuation.md)：durable host 在无客户端读取时执行 `read`/`write` Workspace 工具，重开标签可从任意 `fromSeq` 接管 NDJSON 事件流；16 条事件与 Session 日志逐字段相等、模型请求 3 次且重放不重复执行、运行中 lease 拒绝接管。新测试 1/1；修复 finish reason 漏读与起始事件未发布；未跑真实 provider。
89. [Browser-Native 可观测性](browser-native-dsh-poc/observability.md)：`/observability/metrics` 导出 HTTP/模型/队列/租约/durable turn 指标与 Prometheus 文本，`/observability/failure` 给出单 turn 证据包，`/observability/reconciliation` 给出重启恢复记录；401/404 分类、空白 completion 归类为 turn 失败、证据不含 prompt、跨 principal 404。拒绝访问、provider usage 与最后一次快照写入 `dataDir/observability`，重启恢复最近 200/1 000 条；journal 3 项测试与既有 observability 测试 4/4 通过。指标计数仍按进程归零，跨实例聚合需外部采集。
90. [Browser-Native durable 取消](browser-native-dsh-poc/durable-cancellation.md)：`POST /session/durable/stop` 中止在途模型请求并以 `aborted`/`user` 结算，释放租约、计入 `cancelled` 指标；模型只请求 1 次、事件 `seq` 连续、attach 回放一致、重复 stop 幂等、跨 principal 404。新测试 1/1，同批回归 7/7；取消在 step 边界生效，重启后无法取消。
91. [Browser-Native durable 审批](browser-native-dsh-poc/durable-approval.md)：durable `write` 强制 `ask`，未批准不写盘，拒绝/超时/取消都补 `tool/result`；同一审批跨客户端只结算一次，跨 principal 404。新测试 1/1，同批回归 7/7；审批状态在内存，重启丢失。
92. [Browser-Native durable 重启恢复](browser-native-dsh-poc/durable-host-restart.md)：`dataDir/durable-runs.json` 记录未结算 turn，backend 在监听前 `recover()`，补 `isError` 的 `tool/result`、关闭 step、以 `DURABLE_HOST_RESTARTED` 结算，bump `ownerEpoch` 清空 owner token；不重放模型或工具。fork 子进程 + `SIGKILL` 测试 2/2：重启后模型请求 0、工具调用 0、Workspace 为空、journal 删除、新 claim 成功、下一 turn 完成；同批回归 4/4。不续跑、不回滚已提交副作用、journal 非事务。
93. [Browser-Native 多 host 竞争与租约接管](browser-native-dsh-poc/durable-multi-host.md)：`dataDir` 锁保证单 backend，`ownerToken`/`ownerEpoch` 保证单写者。测试 2/2：同时启动 `ready: 1, refused: 1`（`BACKEND_ALREADY_RUNNING`）；并发 claim `[200,409]`（`SESSION_ALREADY_OWNED`，`retryAfterMs` 约 30 000）；epoch 1 → 2、重启接管后 3；旧 token 为 `SESSION_OWNERSHIP_LOST`；durable 运行中 open/append 409、第二 turn `SESSION_TURN_ACTIVE`；结算后 open 200 且下一 turn 完成。同批回归 6/6。无共享数据库或分布式租约，跨实例 handoff 与 Workspace fencing 组合未验证。
94. [Browser-Native 真实模型 durable 全链路](browser-native-dsh-poc/durable-real-provider.md)：LongCat-2.5 真实端点跑审批 + 取消 + 重启恢复。首次运行发现 ~62 秒响应耗尽 30 秒 Session 租约（`SESSION_OWNERSHIP_LOST`），加入 `driveTurn` 期间每租约 1/3 的续租心跳后通过：审批 `completed` 且写盘、待决 stop → `cancelled`、待决 `SIGKILL` → 重启 `recovered: 1`/`DURABLE_HOST_RESTARTED`、`modelRequestsAfterRestart: 0`、journal 删除；71 494 ms，3 次真实请求；scripted 回归 8/8。依赖本机 `docs/drafts/.env`，单一 provider、取消未覆盖流式中途。
95. [Browser-Native durable 附件与 Workspace 写入一致性](browser-native-dsh-poc/durable-workspace-consistency.md)：durable 输入只有文本 prompt，附件引用要求数组 `file` 块且工具路径只到 `/dsh/home/workspace/`，附件不适用。已审批提交的 23 字节文件在 `SIGKILL` 重启后 manifest `hash`/`bytes` 与 blob 字节不变、11 条 Session 事件类型不变、`recovered: 0`、journal 删除；下一 turn `read` 读回原内容并 `completed`/`turn: 2`。新测试 1/1，同批回归 8/8；崩溃窗口不回滚已提交文件。
96. [Browser-Native 已结算 turn 转录窗口](browser-native-dsh-poc/long-transcript-rendering.md#转录窗口已实现)：`packages/client/ui-chat` 保留最近 150 个 turn，更早的已加载 turn 由 `data-chat-window-boundary` 行代替；只在跟随尾部时前进，恢复的读者不窗口化，TurnNavigator 跳转与“加载更早”先展开 floor。300 turns 真实 Chrome：DOM 15,830 → 8,182、flow item 1,200 → 600、assistant step 300 → 150，20 步滚动 423.5 → 146.2 ms，12k 字符追加 787.4 → 332.1 ms、长任务 1 个/73 ms → 0、单帧 629.1 → 209 ms、turn 637 → 366 ms，页面错误与外部请求 0。harness 预算收紧为 DOM ≤ 20,000、滚动 ≤ 350 ms、追加 ≤ 500 ms，并断言隐藏 turn 数等于 `turns − 150`；镜像构建改为复制以避开 static realpath 校验造成的 404。逐行虚拟列表、单个超大 turn、页内查找与 600+ turns 未覆盖。
97. [Browser-Native 真实模型小窗口 compaction 质量](browser-native-dsh-poc/real-model-compaction.md)：profile 声明 8192 窗口与 512 headroom，真实 LongCat-2.5 在第 5 turn 触发 1 组 start/summary/end；摘要 1,548 字符、遮蔽 3,300 tokens，首轮唯一码字在第 6 turn 原样召回，63 个事件/86 KB durable 刷新后完整重建，第 7 turn 继续完成。provider 上报 7 次请求、30,064 输入 / 887 输出 / 合计 30,951 tokens；警告、页面错误与跨源请求均为 0。512 token 摘要 cap 会以 `summarization truncated at the token cap` 失败，测试以 `compactMaxTokens: 1024` 覆盖；只测单模型单次，未覆盖摘要链、数值/路径召回、账单对账与限流注入。
98. [Browser-Native 移动端能力探测](browser-native-dsh-poc/mobile-capability.md)：`iPhone 15` + WebKit 26.4 与 `Pixel 7` + Chromium 147 设备仿真都有 Worker、Service Worker、Web Locks、IndexedDB，均无 `SharedArrayBuffer`；Android Worker 有 OPFS sync access handle，durable preview 同步成功、写入回读通过并完成 1 个 19 事件 scripted turn；iOS 的 `getDirectory()` 在页面返回 `UnknownError`、Worker 直接失败，启动门报 `OPFS_SYNC_ACCESS_UNAVAILABLE`。内存接口只有 Android 提供（`jsHeapSizeLimit` 约 3.76 GB、`deviceMemory` 32），iOS 三者皆无、只有约 1 GB 存储 quota。仿真运行桌面引擎，iOS 真机/模拟器 WebDriver 未执行；替代方案只有取舍记录。
99. [Browser-Native 冷启动预热](browser-native-dsh-poc/cold-start-prewarm.md)：阶段拆解显示 `bootStart` → `sourceChosen` 约 0.2 ms、→ `workerProbed` 约 105 ms、→ `hostConnected` 约 545 ms、→ `synced` 约 2,230 ms，约 1.67 秒在 host 连接之后。预热 Worker 中位数 2,176 ms（+54 ms，噪声级），1.5 秒模拟选择停留下 3,692 → 3,805 ms（慢 113 ms）；可重叠窗口仅约 13 ms。boot payload 预取因静态资源 `no-store` 与 Worker tunnel 读取而无效。默认不启用预热；未测 probe 与 connect 并行。
100. [Browser-Native Session 导出与导入](browser-native-dsh-poc/session-export-import.md)：可移植包 `dsh-session-bundle` v1 携带 `sessionFormatVersion` 4、Session 头与事件、`durableThroughSeq` 与 content-addressed 附件；带附件的 2 事件 Session 导出后以新 id 导入，事件与附件读回一致。8 类坏数据全部被拒：版本 `UNSUPPORTED_BUNDLE_VERSION`(409) / `SESSION_FORMAT_UNSUPPORTED`(422)、序号断档与无类型事件 `INVALID_BUNDLE`(400)、附件缺失/摘要/字节数不符与 id 冲突(409)，被拒 id 不在列表且源 Session 未变。请求上限 8 MB，只适合小附件，未覆盖 fork 继承链与跨实例迁移。
101. [Browser-Native 双 provider 真实兼容](browser-native-dsh-poc/dual-provider-compatibility.md)：同一 LLM proxy 分别打 OpenAI-compatible LongCat-2.5 与 Anthropic-compatible MiniMax，真实完成流式文本（1,582/1,209 ms）、`echo` 工具调用（1,600/924 ms）、usage（67/72 tokens）和取消（908/518 ms）；确定性 fake upstream 覆盖 401/429/529 分类、流内 `overloaded_error`、空响应、断流和取消关闭上游（约 22 ms）。记录 system/工具历史/stream/usage 的协议差异，以及 retry 分类、thinking signature、附件与 `tool_result.is_error` 缺口。
#### 产品、安全与就绪度

102. [Browser-Native 黄金路径端到端](browser-native-dsh-poc/golden-path-e2e.md)：真实 LongCat-2.5 在预览 UI 完成提问→只读拒绝→审批升级→写工作区→刷新恢复→导出导入。启动 2,267 ms、黄金 turn 70,144 ms、刷新 5,006 ms；审批 `allowed-once`，工作区文件 20 bytes，刷新重建 44 个事件且不增加模型请求，导出 45 事件/33,174 bytes 后以新 id 导入一致。审批卡现已展示工具参数；导出已有页面入口；缺口是依赖精确提示词。
103. [Browser-Native 大附件分片上传与取消](browser-native-dsh-poc/chunked-attachment-upload.md)：8 MiB 以上走 begin/chunk/commit/abort，staging 与对象分目录存放；16 MiB scripted Chrome 上传为 4 个 4 MiB 请求，commit 校验整文件 SHA-256。取消测试在第 0 片后暂停，`DELETE` 清空 staging 且不发布对象；错误偏移、提前 commit、摘要失败与坏数据均被拒，启动 sweep 回收超过 1 小时 TTL 的残留并保留已发布对象。缺口：无刷新续传、分片独立摘要、配额与多实例锁。
104. [Browser-Native 产品可见性](browser-native-dsh-poc/product-visibility.md)：失败码由 `TurnErrorNodeView` 经 `Tag` 组件渲染，容器带 `data-turn-error-code`；`ADMISSION_TIMEOUT` 消息带超时瞬间的 `queue position N`，排队期间另有 400 ms 轮询的实时位次横幅（`role="status"`/`aria-live="polite"`/`aria-atomic="true"`）。第二标签页打开同一 Session 显示 `session-conflict` 状态条（`role="alert"`/`aria-live="assertive"`），提供重载按钮；持有写租约后显示导出按钮，导出期间 `aria-busy`、结果区为 `role="status"`。Chrome E2E 断言三类失败/排队/冲突 DOM，并用焦点 + Enter 验证重试与导出键盘路径。缺口：阻塞态不自动移动焦点、未做屏幕阅读器人工验证、位次为轮询视图、非租约 open 失败无专门文案。
105. [Browser-Native Worker 内 Session 记忆](browser-native-dsh-poc/browser-native-memory.md)：OPFS provider 按 `(workspaceId, sessionId)` 存 JSON 文件，`memory` 工具是唯一 consumer 且 schema 不暴露 scope；写入先落盘再追加 `memory/entry`，保持模型可见内容可从日志重建。Chrome scripted E2E：跨 Session 读取互斥、文件头篡改 `MEMORY_ISOLATION_VIOLATION`、第二个 `BrowserContext` 0 条；8 条条目写入中位数 1.2–1.7 ms、读取 0.5–0.6 ms。缺口：关键词检索、上限为模块常量、仅验证 roster 注册、无多 Session 编排与 UI。
106. [Browser-Native 工具能力矩阵与降级](browser-native-dsh-poc/tool-capability-matrix.md)：验证 roster 的模型请求恰好包含 `edit`/`glob`/`grep`/`read`/`todo_write`/`working_directory`/`write`，`bash`、`pwsh`、`web_search`、`web_fetch`、`subagent`、`job_run`、`read_image` 与所有 `browser_*` 均不出现；未注册 `bash` 调用返回 `unknown tool "bash"`、零 Workspace commit，同轮 `read` 读回 VFS fixture。`shell` 仅产品 profile 且固定命令表受限，`subagent` 仅专用 roster 的 `spawn`+`maxDepth: 1`，`web`/`browser-use` 需更换执行位置。
107. [Browser-Native profile 工具策略](browser-native-dsh-poc/approval-policy-configuration.md)：真实模型在单 Session 内把 `write` 从 profile 的 ask 改为 deny、allow、ask 并即时生效；deny 经 `ctx.tools.guard` 单调执行，prepended allow 监听器无法放行，模型收到拒绝后继续并正常结束 turn。`tool-policy/decided` 审计与 `approval/asked`+`allowed-once` 可按 callId 关联，deny 不进入审批。策略仅按工具名匹配，正式 profile 未注册也无 UI。
108. [Browser-Native token 预算与计量](browser-native-dsh-poc/token-budget-metering.md)：真实模型 Session 计量 2346 输入/16 输出与 backend 独立解析的 provider usage 逐值相等；Session 限额压到已用量以下后下一 turn 在 fetch 前被拒绝并渲染 `TOKEN_BUDGET_EXCEEDED`，上游请求数不增，`budget/exceeded` 一条；租户限额路径同样在请求前阻断并写租户审计。预算插件仅在验证 roster，跨 Session 汇总阻断与费用换算未覆盖。
109. [Browser-Native 会话检索与规模上限](browser-native-dsh-poc/session-query-browser-scale.md)：120 个持久化 Session 下 `session-query` 列表 3.2 ms、cwd 精确过滤 2.6 ms 且 60/60 命中，全文检索 60/60 无重复、单 Session 内 1 条。验证镜像把 `openAt` 改为 `first-search` 后索引仍因 Worker 无 `node:sqlite.DatabaseSync` 无法打开，退化为线性扫描 255.8 ms；列表与精确过滤可留在 Worker，排名/大语料检索必须有服务端依赖。同轮修复持久化 `list()` 只取第一页 50 条的问题，改为按 `hasMore` 翻页。
110. [Browser-Native 16 Session 仪表盘 UI](browser-native-dsh-poc/session-dashboard-16.md)：17 行（16 个持久化种子 + preview 自身）下 reload 到可交互 4,851 ms（Worker 冷启动主导）、首屏增量 2 ms、折叠展开 94 ms、打开 65 ms、切换 79 ms、后台 turn 中切换 72 ms、失败后切换 49 ms，均在落定上限内。默认折叠为 5 行 + `Show N more sessions`；种子行显示 `Untitled`，idle 行无状态文案，后台 turn 完成后出现 `Completed`。排队时实时位次横幅从 `position 2 of 2` 前移到 `position 1 of 1`，并断言 `role`/`aria-live`/`aria-atomic`；失败码经 `Tag` 渲染而非裸 `<code>`，列表仍可交互且 `pageerror` 为 0。
111. [Browser-Native 产品就绪度 go/no-go](browser-native-dsh-poc/product-readiness-go-no-go.md)：一页汇总全部已落档结论与缺口，结论为“有条件 GO”：生产路径定为 durable 服务端 host 主执行、浏览器 Worker 作纯浏览器降级/离线路径；同一 10 任务真实模型基准两侧均 10/10，durable 29 请求 / 23,318 tokens / 12.8 秒，Worker 39 请求 / 91,734 tokens / 22.4 秒，工具面统一为 6 个。真实 Host/Agent Loop、Session 持久化、Workspace 恢复、审批 deny、token 计量、8 turn/16 挂载、检索与 16 Session UI 均有证据；纯浏览器仍无法承担 Session 权威、全文检索排名、租户预算/费用与 egress，跨节点关页接管未验证，必须由服务端提供。明确列出自然后台节流不可测、Safari/iOS 明确不支持（见[浏览器支持矩阵](browser-native-dsh-poc/browser-support-matrix.md)）、跨主机 HA 未验证；立项前五项必做已全部完成，证据见各节与[威胁模型](browser-native-dsh-poc/threat-model.md)。
112. [Browser-Native 服务端交付物与单实例/多实例边界](browser-native-dsh-poc/server-delivery-boundaries.md)：立项前第 1 项决策。把 Session 权威、检索索引、租户预算与费用、egress 代理、durable host 定为试点服务端交付物，逐项给出权威内容、单实例已验证边界、多实例前置条件与证据缺口；明确试点只支持单进程同源服务，共享 `dataDir`、多进程写同一 Session、跨主机接管与跨实例 handoff 均未实现未验证。共同不变量为同源凭据边界、单写者单调 epoch、模型可见即可重建、预算先于出网、审计可追溯。
113. [Browser-Native 浏览器支持矩阵](browser-native-dsh-poc/browser-support-matrix.md)：立项前第 3 项决策。试点只支持 Chromium 桌面（Chrome、Edge、Chromium）；Safari、Firefox、iOS/iPadOS 与移动浏览器明确不支持，不承诺 iOS OPFS 兜底。页面在创建 Worker 前按 UA 与 Dedicated Worker、MessageChannel、OPFS、IndexedDB、SubtleCrypto 顺序判定，失败时显示本地化 `[data-browser-native-unsupported]` 提示且不启动 Session；证据为支持判定单测与 Safari UA 下的启动门禁 E2E。
114. [Browser-Native 威胁模型](browser-native-dsh-poc/threat-model.md)：立项前第 5 项决策。以“客户端执行、服务端权威”为模型，列出 7 类资产、8 行权威判定表与 14 项威胁（每项含现有控制、证据与残余风险），并给出五项未闭环风险与关闭条件：预览页内 XSS、同机进程互认证、预览与 API 同源、常规 turn 的工具策略/预算阻断在 Worker、审计 JSONL 可被同机同用户进程改写。新增 invariants 测试 2/2：real 模式下 provider key 不经 health/config/上游失败错误体回显，API 无 CORS 且带 `nosniff`，审计只存 principal digest。

### 需要实现或审查代码时

优先阅读[实施方案](dsh-browser-native-agent-implementation-plan.md)，再读 [PoC 当前实现与限制](browser-native-dsh-poc/README.md)、[PoC v2 规划](browser-native-dsh-poc/browser-native-dsh-plan-v2.md)和对应的实现、测试文件。研究报告解释为什么这样设计；v2 规划定义目标，代码和测试确定实际字段、行为和验证范围。[旧版实验协议](browser-native-dsh-poc/protocol.md)只用于追溯独立实验，不能作为 v2 的当前协议说明。

### 研究 Cloud Agent 或 Durable Workspace 时

从[Cloud Agent 架构建议](dsh-cloud-agent-architecture-recommendation.md)开始，按需要进入[Cloud Agent OSS 全景](dsh-cloud-agent-oss-landscape-review.md)、[Cloud 项目本地代码阅读备忘](dsh-cloud-projects-local-code-reading-memo.md)、[部署与租户隔离](dsh-deployment-and-tenancy-deep-dive.md)和[Remote Durable Workspace](dsh-remote-durable-workspace-pgfs-research.md)。E2B/CubeSandbox 的对比文档用于具体基础设施选型，不是 Browser-Native Agentic UI 的前置阅读。

Browser-Native DSH 的云端 Workspace 增量同步实验从 [PoC 规划](browser-native-dsh-poc/cloud-backed-workspace-sync-plan.md)进入；[实施进度](browser-native-dsh-poc/cloud-backed-workspace-sync-progress.md)只记录已执行验证，不替代规划中的验收标准。浏览器本地 durable store 另见 [durable Workspace 规划](browser-native-dsh-poc/durable-workspace-plan.md)、[进度与经验教训](browser-native-dsh-poc/durable-workspace-progress.md)和 [变更账本](browser-native-dsh-poc/change-ledger.md)。

-----

## 研究总览

### 三条研究轴

当前研究围绕三个相互连接、但不能互相替代的轴展开：

| 研究轴 | 回答的问题 | 主要成果 |
|---|---|---|
| Interaction plane：Agentic UI | 用户在 Chat UI 中看到什么、操作什么，怎样复用已有 SaaS GUI，以及当前 Web UI 是否适合作为实现基础 | `dsh-agentic-ui-research.md`、`dsh-browser-native-agentic-ui-research.md`、`dsh-web-ui-quality-and-agentic-ui-framework-assessment.md` |
| Execution plane：Browser-Native | Agent Loop 在哪里运行，怎样访问浏览器状态和前端 Tool | `dsh-browser-native-agent-loop-research.md`、`dsh-browser-native-runtime-research.md`、`dsh-browser-native-vfs-cloud-sync-research.md`、PoC v2 |
| Durability plane：Cloud/Durable Agent | 页面退出、机器故障或长任务发生后，谁继续执行以及状态如何恢复 | Cloud Agent 系列、Remote Durable Workspace、实施方案中的 handoff 章节 |
| Coordination plane：Agent 协作 | 多个 agent 如何互相通信、共享任务状态，跨进程与跨厂商时用什么协议 | `dsh-agent-collaboration-research.md` |

三条轴合并后的目标拓扑是：

```text
Main Thread
  existing SaaS UI + typed capability registry + user gesture
        ↕ MessageChannel
Dedicated Worker
  DSH Agent Loop + Tool registry + Session projection
        ↕ same-origin HTTPS
Backend
  LLM proxy + identity/tenant authorization + business API + Session authority
        ↕ explicit handoff
Durable Worker / Job
  long-running or background execution
```

### 一句话结论

Browser-Native Agentic UI 不是“模型生成任意 HTML”，而是“浏览器中的 DSH Agent Loop 通过类型化、版本化、受授权的 UI capability 复用既有 SaaS GUI；Main Thread 负责界面和用户手势，服务端负责业务授权、权威副作用和长期任务，Session 负责模型可见事实的回放与恢复”。

### 研究成果之间的依赖关系

```text
Agentic UI 事实核查
  → Web UI 质量与框架选型评估
  → Browser-Native Agent Loop 研究
  → Browser-Native Runtime 研究
  → Browser-Native 实施方案
  → Browser-Native DSH PoC v2
  → 综合 Agentic UI 方案
```

这不是严格的提交或实现顺序，而是读者理解问题的推荐顺序。综合报告把产品命题、运行时边界和 PoC 事实合并；PoC 仍然是“已实现/已验证”最重要的证据入口。

-----

## 推荐阅读路径

### 路径 A：产品和交互设计

适合回答“为什么要把已有 SaaS GUI 带进 Chat UI、这和 Generative UI 有什么区别”。

1. [DSH Agentic UI 事实核查](dsh-agentic-ui-research.md)
2. [综合 Agentic UI 报告](dsh-browser-native-agentic-ui-research.md)
3. [综合报告中的 Typed UI Capability 设计](dsh-browser-native-agentic-ui-research.md#typed-ui-capability-设计)
4. [综合报告中的客户创建时序](dsh-browser-native-agentic-ui-research.md#完整业务时序客户创建)

### 路径 A.1：Web UI 和框架选型

适合回答“当前 DSH Web UI 的实现质量如何、应该改造还是引入第三方框架”。

1. [DSH Web UI 实现质量与 Agentic UI 框架选型评估](dsh-web-ui-quality-and-agentic-ui-framework-assessment.md)
2. [assistant-ui 与 CopilotKit：Browser-Native DSH 的长期 UI 选型](assistant-ui-copilotkit-browser-native-dsh-assessment.md)：核查框架能力，并判断未来是否值得替换聊天或应用交互职责。
3. [CopilotKit Browser-Native DSH PoC](copilotkit-browser-native-dsh-poc/README.md)：实测聊天内 SaaS 工作项操作和 DSH tool/session 闭环。
4. [成熟 SaaS 三路线同口径实验](saas-agentic-ui-comparison-poc/README.md)：同一业务组件/API 下的基础路线对照。
5. [复杂续约实验](saas-agentic-ui-comparison-poc/complex/README.md)：assistant-ui 与 CopilotKit 同口径验证批量业务交互；DSH 原生 UI 保留 scripted 对照，真实模型矩阵不等量。
6. [Web Client architecture](../subsystems/web-client.md)
7. [Web Client Slots](../subsystems/slots.md)

### 路径 B：运行时和协议实现

适合回答“怎样把 Agent Loop 放进 Worker、怎样调用模型、怎样持久化和恢复”。

1. [Browser-Native Agent Loop 研究](dsh-browser-native-agent-loop-research.md)
2. [Browser-Native Runtime 研究](dsh-browser-native-runtime-research.md)
3. [Browser-Native 实施方案](dsh-browser-native-agent-implementation-plan.md)
4. [Browser-Native VFS 与云端增量同步调研](dsh-browser-native-vfs-cloud-sync-research.md)：默认插件持久化分类、Session append-only 边界、Workspace manifest/blob/chunk、outbox、冲突与 Session/Workspace reconciliation。
5. [PoC v2 当前实现与限制](browser-native-dsh-poc/README.md#当前实现快照)
6. [PoC v2 进度](browser-native-dsh-poc/browser-native-dsh-progress-v2.md)
7. [Durable Workspace 规划](browser-native-dsh-poc/durable-workspace-plan.md)与[进度/经验教训](browser-native-dsh-poc/durable-workspace-progress.md)：区分 OPFS/IndexedDB 本地恢复能力、云端 commit 和尚未消除的 post-commit 崩溃窗口。
8. [进阶恢复验证计划](browser-native-dsh-poc/advanced-recovery-validation-plan.md)与[进度/经验教训](browser-native-dsh-poc/advanced-recovery-validation-progress.md)：真实 Chrome 验证离线 retry、CAS 冲突保留和 writer lease 过期接管。
9. [存储隔离与重启验证计划](browser-native-dsh-poc/storage-isolation-and-restart-validation-plan.md)与[进度](browser-native-dsh-poc/storage-isolation-and-restart-validation-progress.md)：Chrome 验证 quota 类写失败、backend 重启租约 fencing 和同源多身份 Workspace 隔离。
10. [文件工具持久化确认计划](browser-native-dsh-poc/durable-tool-ack-validation-plan.md)与[进度/经验教训](browser-native-dsh-poc/durable-tool-ack-validation-progress.md)：真实 DSH `write` 在 IndexedDB 保存失败时写入 Session 错误；同 Session 显式重试验证本地 durable 状态、Workspace commit 和 Session receipt 对齐。
11. [易失文件状态隔离计划](browser-native-dsh-poc/volatile-workspace-isolation-plan.md)与[进度/经验教训](browser-native-dsh-poc/volatile-workspace-isolation-progress.md)：真实 Chrome 验证 IndexedDB 持久化失败后 Agent 不能读取、搜索或继续修改仅存在 Worker 内存的文件；刷新恢复 durable 基线，再由同 Session 新调用显式重试。
12. [运行时完整性验证计划](browser-native-dsh-poc/next-runtime-integrity-validation-plan.md)与[进度](browser-native-dsh-poc/next-runtime-integrity-validation-progress.md)：Chrome/scripted E2E 验证活动 Worker lease heartbeat 和续租故障恢复、Workspace 初始化失败停止续租、Agent 写入未知 commit 与 backend 重启、HITL 等待期间刷新后的诚实中断及同 Session 新 turn 续聊，以及 IndexedDB 前向版本 fail-closed 和恢复导出；原问答 Promise 不跨刷新恢复。

13. [文件规模与分块传输验证计划](browser-native-dsh-poc/large-file-scale-validation-plan.md)与[进度](browser-native-dsh-poc/large-file-scale-validation-progress.md)：验证 1 MiB Workspace chunk staging、缺块续传、hash/size 校验、backend 重启、OPFS 分块写入、16/64 MiB Chrome 文件和 1,000 小文件；明确仍有完整 `MemoryVfs` bytes、完整下载组装、独立 Session JSON 上限和 PoC 本地 backend 限制。
14. [故障边界与存储后端验证计划](browser-native-dsh-poc/mock-and-crash-boundary-validation-plan.md)与[实测进度](browser-native-dsh-poc/mock-and-crash-boundary-validation-progress.md)：真实 Chrome 验证 OPFS/IndexedDB 单侧丢失、Chrome `SIGKILL` 后身份缺口、双 backend 共用 `dataDir` 的数据覆盖、大型 tool args 安全拒绝，以及 MinIO blob 上传、Range 读取、outage、对象丢失恢复和 backend 重启；自然 eviction、OS/磁盘 crash、真实模型大参数和生产云存储未验证。
15. [容量与进程安全验证计划](browser-native-dsh-poc/next-capacity-and-process-safety-plan.md)与[进度](browser-native-dsh-poc/next-capacity-and-process-safety-progress.md)：真实 Chrome 已验证 OPFS sync-handle range backing 让已提交 Workspace 文件在刷新后不驻留 VFS heap，并验证 `dataDir` 单写者、第二实例 fail-closed、`SIGKILL` 后冷启动恢复和 operation replay；不将本机单写者锁说成 HA，也明确 hydrate 的临时完整校验读取。
16. [文件工具下一批验证计划](browser-native-dsh-poc/browser-file-tools-next-validation-plan.md)与[进度](browser-native-dsh-poc/browser-file-tools-next-validation-progress.md)：验证 Worker 内结构化 `grep`/`glob` 的遍历、分块 UTF-8、结果预算、二进制拒绝、取消和失败后继续；明确不引入完整 Shell/WASI runtime，也不把文件级分块读取写成块级同步。
19. [Browser-Native 文件搜索隔离计划](browser-native-dsh-poc/browser-file-search-isolation-validation-plan.md)及[进度](browser-native-dsh-poc/browser-file-search-isolation-validation-progress.md)：真实 Chrome DSH turn 验证内容 regex、grep `include` 与 glob matcher 的可终止 Worker、单批超时、超长行拒绝、取消及失败后继续；真实 LLM 只覆盖普通 grep，不证明恶意输入下的模型行为。
20. [Browser-Native 模型流故障验证计划](browser-native-dsh-poc/llm-stream-failure-validation-plan.md)及[进度](browser-native-dsh-poc/llm-stream-failure-validation-progress.md)：真实 Chrome/DSH Worker 验证文本和工具流半包、Worker 流中止刷新、Stop/上游取消与 Session/Workspace fail-closed 语义；fake upstream 只验证代理取消传播，真实供应商自然断流仍未验证。
21. [Browser-Native 多 backend 共享 authority 验证计划](browser-native-dsh-poc/multi-instance-backend-authority-validation-plan.md)及[进度](browser-native-dsh-poc/multi-instance-backend-authority-validation-progress.md)：真实 Chrome 验证两个 backend 通过 round-robin 路由共享 Session/Workspace/LLM owner authority、进程重启和 Workspace response loss 对账；真实模型只完成流/恢复 smoke，PoC authority 仍是单进程 JSON service。
22. [Browser-Native 共享 authority 并发与恢复验证计划](browser-native-dsh-poc/shared-authority-concurrency-validation-plan.md)及[进度](browser-native-dsh-poc/shared-authority-concurrency-validation-progress.md)：双 backend Node 合同矩阵验证 Session/Workspace/业务 effect 并发与幂等；Chrome 双页验证唯一 claim、主体隔离、authority outage fail-closed 和 Worker/文件恢复。真实模型未触发工具，多 Agent Loop、authority 进程强杀和生产 HA 未验证。

23. [Composer 通用文件附件验证计划](browser-native-dsh-poc/generic-file-attachment-validation-plan.md)与[进度/经验](browser-native-dsh-poc/generic-file-attachment-validation-progress.md)：真实 DSH composer 的 FileUploads → Session FileBlock → Worker OPFS/VFS → 标准 `read` → 刷新补水闭环；scripted Chrome 覆盖 16 MiB 流式上传，真实 LLM 覆盖小文件多轮读取，附件不改变 Workspace manifest，并记录身份、事务和存储限制。
24. [附件提交与恢复验证计划](browser-native-dsh-poc/attachment-commit-recovery-validation-plan.md)与[进度/经验](browser-native-dsh-poc/attachment-commit-recovery-validation-progress.md)：Chrome 定向触发 OPFS quota、backend 503、附件对象发布后响应体截断及 Session FileBlock append 响应丢失；检查 retry、hash 幂等、Session readback 去重和真实 LLM 正常附件 smoke，并明确自然 eviction、OS crash、取消竞态与跨存储事务限制。
25. [附件取消与发布竞态验证计划](browser-native-dsh-poc/attachment-cancellation-validation-plan.md)与[进度](browser-native-dsh-poc/attachment-cancellation-validation-progress.md)：真实 Chrome composer 分别在 Worker OPFS staging 写入中、backend 对象发布前及发布后 receipt 返回前移除文件；核对 AbortSignal、两侧 staging 清理、不可撤销的已发布对象、Session 无 FileBlock 和纯文本续聊，并明确不安全 GC 尚未实现。
26. [附件 Worker 强制终止恢复验证计划](browser-native-dsh-poc/attachment-worker-crash-recovery-validation-plan.md)与[进度](browser-native-dsh-poc/attachment-worker-crash-recovery-validation-progress.md)：真实 Chrome 验证 Web Lock 保护双标签活动 staging、Worker 强杀后的 OPFS 临时项回收、backend 部分上传清理、对象发布后 receipt 未知和同 hash 显式重试；真实 LLM 仅复验正常附件路径，不覆盖自然 eviction、OS crash 或附件引用 GC。

### 路径 C：直接复现 PoC

适合需要运行、修改或审查现有实验代码的开发者。

1. [PoC README](browser-native-dsh-poc/README.md)：入口、运行命令和当前边界。
2. [v2 规划](browser-native-dsh-poc/browser-native-dsh-plan-v2.md)：为什么选择现有 preview、Worker profile 和 provider injection。
3. [v2 当前实现快照](browser-native-dsh-poc/README.md#当前实现快照)：正式 Session DTO、owner token、30 秒 lease/续租和持久化语义，以及尚未实现的请求幂等账本、跨进程 owner epoch 和完整恢复目标。
4. [v2 backend](browser-native-dsh-poc/backend-v2.mjs)、[Worker](browser-native-dsh-poc/browser-native-worker.ts)和[providers](browser-native-dsh-poc/browser-native-providers.ts)：实现入口。
5. [backend contract tests](browser-native-dsh-poc/tests/backend-v2.test.mjs)和[browser E2E](browser-native-dsh-poc/tests/browser-native-v2.e2e.mjs)：行为证据。
6. [手动验收说明](browser-native-dsh-poc/manual-acceptance.md)：真实浏览器、工具调用、多轮记忆、流式输出、刷新续接和故障排查。
7. [工具连续尝试事实核查](browser-native-dsh-poc/agent-loop-tool-attempt-analysis.md)：用真实 Session 解释工具可见性、模型决策、默认 Agent Loop 和 Browser-Native 能力缺口之间的关系。
8. [工具清单与配置裁剪调研](browser-native-dsh-poc/browser-native-tool-roster-and-configuration-research.md)：核查 profile、agent preset、`tool-web` 开关和 Browser-specific capability 的设计边界。
9. [运行时验证报告](browser-native-dsh-poc/runtime-validation-report.md)与[下一轮验证进度](browser-native-dsh-poc/next-validation-progress.md)：区分 Chrome 最新复测、历史 WebKit/Safari 结果和未验证的生产边界。
10. [进阶恢复 E2E 测试](browser-native-dsh-poc/advanced-recovery-validation-progress.md)：包含可复制命令、fencing/冲突证据、已知限制和旧标签页安全拒绝表现。
11. [存储隔离与重启 E2E](browser-native-dsh-poc/storage-isolation-and-restart-validation-progress.md)：查看 quota fault 注入与 durable retry、单 backend 重启后的 lease epoch，以及共享 origin 存储中的身份隔离结果。
12. [Agent 文件工具 durable ack E2E](browser-native-dsh-poc/tests/agent-workspace-durable-ack.e2e.mjs)：复现并验证本地保存失败不再成为成功工具结果，随后同会话重试只提交一次。
13. [Agent 易失文件状态隔离 E2E](browser-native-dsh-poc/tests/agent-workspace-volatile-failure.e2e.mjs)：验证失败的 `edit`、被阻止的 `read`/`grep`/`glob`/`write`、Worker 刷新恢复与同 Session 显式重试。
14. [Agent Workspace 崩溃窗口 E2E](browser-native-dsh-poc/tests/agent-workspace-crash-window.e2e.mjs)：真实 DSH `write` 在 OPFS/IndexedDB 保存前后终止 Worker，核对 Session recovery、远端 commit、禁止重放和同 Session 续聊。
15. [本地 corruption 恢复包 Chrome E2E](browser-native-dsh-poc/tests/durable-workspace-corruption.e2e.mjs)：验证损坏 metadata、缺失 blob、hash mismatch 的本地导出保留与远端不变。
16. [双标签 writer lease Chrome E2E](browser-native-dsh-poc/tests/workspace-writer-expiry.e2e.mjs)：验证冲突提示、倒计时重试、释放后接管和旧 fencing token 拒绝。
17. [运行时完整性验证 E2E](browser-native-dsh-poc/next-runtime-integrity-validation-progress.md)：包含五项新 Chrome E2E 与 lease 回归的实际命令、结果和限制。
18. [故障边界验证 E2E](browser-native-dsh-poc/mock-and-crash-boundary-validation-progress.md)：记录五类新验证的 Chrome/Node/MinIO 版本、命令、失败观察、恢复结果和明确限制。
19. [可写分块编辑验证](browser-native-dsh-poc/chunk-backed-edit-validation-progress.md)：记录 64 MiB OPFS copy-on-write 原型、六个故障点、资源预算和当前 DSH `edit` 的 materialize 对照。
20. [External reference 编辑验证](browser-native-dsh-poc/reference-backed-edit-validation-progress.md)：记录 external reference 接入 `MemoryVfs` mutation、Workspace range cache/upload、manifest CAS、compact receipt、真实 Chrome 刷新恢复和失败重试；明确不是正式 `edit` 或块级 delta。
21. [External reference Agent Loop 验证](browser-native-dsh-poc/external-edit-agent-loop-validation-progress.md)：验证标准 DSH `edit` 的 Session durable 屏障、Workspace commit unknown/backend 重启恢复、OPFS 句柄恢复 fallback，以及并发 CAS conflict 下 local/remote 版本均不被静默覆盖。
22. [通用文件附件 Chrome E2E](browser-native-dsh-poc/tests/browser-native-file-attachment.e2e.mjs)与[backend contract tests](browser-native-dsh-poc/tests/attachment-backend.test.mjs)：复现正式 composer 上传、真实 DSH `read`、Session FileBlock、清除 OPFS 后补水，以及对象授权、摘要校验、中断清理和 backend 重启读取。
23. [多 backend 共享 authority E2E](browser-native-dsh-poc/tests/multi-instance-backend.e2e.mjs)：真实 Chrome 通过 round-robin proxy 命中两个 backend，重启 backend/authority，并验证 Workspace commit response loss 只保留一个 operation；真实 LLM 路径单独报告未触发工具的限制。
24. [附件提交与恢复 Chrome E2E](browser-native-dsh-poc/tests/attachment-commit-recovery.e2e.mjs)：复现 quota 拒绝后的 composer Retry、上传 503、对象提交后响应截断及 FileBlock append unknown；所有故障路径使用 scripted LLM，真实 LLM 正常路径另由通用文件附件 E2E 验证。
25. [附件取消 Chrome E2E](browser-native-dsh-poc/tests/attachment-cancellation.e2e.mjs)：通过真实 composer remove 中止 OPFS staging 写入、backend 发布前上传及发布后 receipt；验证临时项清理、已发布对象保留、late receipt 不复活 UI 或进入 Session，用户可继续提交纯文本。

### 路径 D：Cloud Agent 和长期执行

适合回答“浏览器不在线时谁继续工作、Cloud Workspace 怎样和 Agent 工具保持一致”。

1. [Cloud Agent 架构建议](dsh-cloud-agent-architecture-recommendation.md)
2. [Cloud SaaS Agent 研究](dsh-cloud-saas-agent-research.md)
3. [部署与租户隔离深度调研](dsh-deployment-and-tenancy-deep-dive.md)
4. [Remote Durable Workspace](dsh-remote-durable-workspace-pgfs-research.md)
5. [E2B 与 CubeSandbox 深度对比](dsh-e2b-vs-cubesandbox-deep-comparison.md)
6. [CubeSandbox 深度调研](dsh-cubesandbox-deep-research.md)

### 路径 E：多 agent 协作与跨进程协议

适合回答“两个独立运行的 agent 如何互相通信、共享任务状态，跨机器时用什么协议”。

1. [DSH Agent 协作深度调研](dsh-agent-collaboration-research.md)：区分委派与 peer 协作，核实 Agent Teams 的单进程边界与 Session 单写者约束，并提出尚未实现的 broker + peer 插件方案与 ACP／A2A 选型。

-----

## Agentic UI 与 Browser-Native

| 文档 | 角色 | 读者应带走的结论 |
|---|---|---|
| [dsh-agentic-ui-research.md](dsh-agentic-ui-research.md) | 产品命题、外部事实核查、DSH 代码考古 | Agent 应复用既有 SaaS 能力和 UI，而不是生成第二套业务系统；当前 DSH 有 Tool、Session、Tool view 和 Conversation Node 扩展点，但没有现成 CRM Agentic UI 协议。 |
| [dsh-browser-native-agent-loop-research.md](dsh-browser-native-agent-loop-research.md) | Browser-Native 定义、生态比较、DSH 缺口 | 完整 Browser-Native Agent 要让 Loop 驻留 Dedicated Worker；同源 LLM proxy、结构化 UI state、前端 Tool 和 owner 语义都必须明确。 |
| [dsh-browser-native-runtime-research.md](dsh-browser-native-runtime-research.md) | Worker、Cloud Workspace、本机桥接、持久化和恢复 | Worker 不是 durable daemon，浏览器隔离不是业务授权；执行世界、存储、owner 和 handoff 必须分别建模。 |
| [dsh-browser-native-agent-implementation-plan.md](dsh-browser-native-agent-implementation-plan.md) | 工程实施方案 | 复用 DSH Loop 和 Session；用独立 `/api/llm`、Main/Worker typed bridge、profile 分类、owner fencing 和 durable handoff 逐阶段落地。 |
| [dsh-browser-native-agentic-ui-research.md](dsh-browser-native-agentic-ui-research.md) | 两类研究的综合报告 | 三份 PoC 后的推荐架构；区分已跑通的 mock 业务 UI、未验收的原生前端工具调度和生产业务安全。 |
| [dsh-web-ui-quality-and-agentic-ui-framework-assessment.md](dsh-web-ui-quality-and-agentic-ui-framework-assessment.md) | 三条聊天/Agentic UI 路线与同口径业务实验 | 相同业务闭环三者都能做；assistant-ui 是轻量接入评估基线，CopilotKit 是额外应用交互设施候选，DSH Web UI 适合接受其装配体系的产品。 |
| [assistant-ui-copilotkit-browser-native-dsh-assessment.md](assistant-ui-copilotkit-browser-native-dsh-assessment.md) | 第三方框架事实核查与长期演进 | 不把 assistant-ui 限定为普通聊天，也不把 v1 CopilotKit PoC 外推到 v2；同一真实业务流程决定最终选择。 |
| [copilotkit-browser-native-dsh-poc/README.md](copilotkit-browser-native-dsh-poc/README.md) | CopilotKit + Browser-Native DSH 可运行 PoC | 验证既有 SaaS mock 工作台数据进入 Agent 对话、聊天内编辑/确认业务操作并结算回原 DSH turn；真实业务 API 仍未接入。 |
| [saas-agentic-ui-report-review.md](saas-agentic-ui-report-review.md) | 外部 SaaS Agentic UI 报告的事实核查与整合 | 保留 Agentic UI 评估轴、Controlled/Declarative/Open-ended 光谱和业务 capability 配方；修正 CopilotKit 默认化、Open-JSON-UI 官方化和行业已收敛等过度表述。 |
| [browser-native-dsh-poc/agent-loop-tool-attempt-analysis.md](browser-native-dsh-poc/agent-loop-tool-attempt-analysis.md) | Browser-Native 工具尝试事实核查 | 工具连续调用由 LLM 根据可见工具、系统提示和前一步结果生成；DSH Loop 负责执行、记录和推进，不内置本次天气问题的固定 bash 重试次数。 |
| [browser-native-dsh-poc/browser-native-tool-roster-and-configuration-research.md](browser-native-dsh-poc/browser-native-tool-roster-and-configuration-research.md) | Browser-Native 工具清单与配置裁剪 | 可以通过 profile/preset 配置移除不适用工具；当前 PoC 仍缺少 Browser-specific preset，Browser 工具应按 UI、业务 API、授权和 durable job 重新设计。 |

-----

## Web UI 质量与框架选型

专题结论见[路线重评](dsh-web-ui-quality-and-agentic-ui-framework-assessment.md#三份-poc-后的路线重评)：原生 UI 内部扩展性不等于外部 SaaS 低迁移成本；相同业务流程已经在三条路线通过 mock 对照。选择应比较组件接线、交互设施与维护成本，而不是沿用旧 PoC 的不等价功能排名。

这不是永久采用某一框架的决定。真实产品仍须验证自身复杂组件、认证态、API 和设计系统；同口径实验不替代生产试点。CopilotKit 已使用固定版本 `/v2` API，但原生前端工具调度与生产注入支持仍未验收，不能把 renderer 的闭环外推成全部框架能力已验证。

## 外部 SaaS Agentic UI 报告审阅

[外部 SaaS Agentic UI 报告审阅](saas-agentic-ui-report-review.md)记录对 `/Users/yangjiefeng/Downloads/SaaS引入Agentic-UI深度调研报告.md` 的事实核查。它保留“Agentic UI 不等于聊天气泡”、Controlled/Declarative/Open-ended 光谱、业务 capability 配方和治理反模式，同时修正 CopilotKit 默认化、Open-JSON-UI 官方化、A2UI 版本和“行业已经收敛”等过度表述。

-----

## Cloud Agent、Durability 与隔离

| 文档 | 角色 | 适合什么时候读 |
|---|---|---|
| [dsh-cloud-saas-agent-research.md](dsh-cloud-saas-agent-research.md) | Cloud SaaS Agent 的架构与产品问题 | 需要理解云端 Agent 的执行、会话、工作区、租户和运营面。 |
| [dsh-cloud-agent-oss-landscape-review.md](dsh-cloud-agent-oss-landscape-review.md) | 开源 Cloud Agent 项目全景 | 需要比较开源项目的运行时、隔离、持久化和可借鉴边界。 |
| [dsh-cloud-agent-architecture-recommendation.md](dsh-cloud-agent-architecture-recommendation.md) | 面向 DSH 的 Cloud Agent 架构建议 | 需要从全景研究收敛到 DSH 的架构选择。 |
| [dsh-cloud-projects-local-code-reading-memo.md](dsh-cloud-projects-local-code-reading-memo.md) | 外部 Cloud 项目源码阅读备忘 | 需要核对具体项目源码，而不是只看项目介绍。 |
| [dsh-deployment-and-tenancy-deep-dive.md](dsh-deployment-and-tenancy-deep-dive.md) | 部署、租户、网络和资源隔离 | 需要评估多租户上线和安全边界。 |
| [dsh-remote-durable-workspace-pgfs-research.md](dsh-remote-durable-workspace-pgfs-research.md) | Remote Durable Workspace / PostgreSQL-backed filesystem | 需要让 Shell、Git、LSP 和 `ctx.fs` 共享一个可持久化工作区。 |
| [dsh-e2b-vs-cubesandbox-deep-comparison.md](dsh-e2b-vs-cubesandbox-deep-comparison.md) | E2B 与 CubeSandbox 选型对比 | 需要选择具体 sandbox 基础设施。 |
| [dsh-cubesandbox-deep-research.md](dsh-cubesandbox-deep-research.md) | CubeSandbox 单项深度调研 | 需要进一步研究 CubeSandbox 的存储、网络和自托管能力。 |

Cloud/Durable 研究回答的是 Browser-Native 的“后半程”：浏览器适合主持当前交互，但长期任务、业务副作用和跨设备恢复需要服务端或 Durable Worker 接管。它们不是 Agentic UI 的替代实现，而是 Browser-Native UI 要想生产化时必须接上的持久化和 ownership 层。

-----

## 工程实现与运营

| 文档 | 角色 | 适合什么时候读 |
|---|---|---|
| [dsh-developer-reading-guide.md](dsh-developer-reading-guide.md) | DSH 代码库阅读路线和架构定位 | 新开发者需要从架构、包边界和入口开始阅读代码时。 |
| [dsh-superagent-prototype-research.md](dsh-superagent-prototype-research.md) | Super-agent 的团队协作定位、组织责任与技术职责、原型实现及 DSH 参考价值 | 需要区分个人多任务与团队协作、评价团队收益，并核对原文设计和原型实现时。 |
| [dsh-superagent-runtime-facts-and-enterprise-gap.md](dsh-superagent-runtime-facts-and-enterprise-gap.md) | Super-agent 原型的运行事实、BYOM 模型与企业化差距 | 需要核对 Router/Worker 的进程关系、端侧 daemon 是否存在、隔离分层与开源替代是否成立时。 |
| [dsh-herdr-agent-management-research.md](dsh-herdr-agent-management-research.md) | DSH Agent 与 Herdr 状态观察、reporter 和恢复 | 需要把 Agent 状态接入外部终端管理或 watchdog 时。 |
| [dsh-agent-collaboration-research.md](dsh-agent-collaboration-research.md) | DSH agent 之间的协作形态、跨进程边界与协议选型 | 需要让多个 agent 互相通信、共享任务状态，或评估 ACP／A2A 时。 |
| [dsh-research-branch-push-memo.md](dsh-research-branch-push-memo.md) | 研究分支提交、推送和文档登记流程 | 需要把新的研究草稿安全存档到当前研究分支时。 |

这些文档不是 Browser-Native Agentic UI 的产品设计，但提供了实现研究所需的代码阅读、外部状态观察和研究分支维护入口。

-----

## Browser-Native PoC 目录地图

### 当前 v2 的事实入口

| 文件 | 事实所有权 |
|---|---|
| [CURRENT-STATE.md](browser-native-dsh-poc/CURRENT-STATE.md) | 零上下文现状入口：durable-first 架构结论、一键回归与关键测试入口、已验证硬结论、未闭环项与下一批候选。 |
| [README.md](browser-native-dsh-poc/README.md) | 运行入口、v2 当前快照、验证命令、目录边界和历史版本说明。 |
| [browser-native-dsh-plan-v2.md](browser-native-dsh-poc/browser-native-dsh-plan-v2.md) | v2 设计目标、接入决策、profile、backend 协议要求和验收定义；不代表条目均已实现。 |
| [browser-native-dsh-progress-v2.md](browser-native-dsh-poc/browser-native-dsh-progress-v2.md) | 当前人工验收、测试结果、已修复缺口和未完成范围。 |
| [manual-acceptance.md](browser-native-dsh-poc/manual-acceptance.md) | 两个 PoC 共用的启动命令、手动验收脚本、Session 证据和故障排查。 |
| [change-ledger.md](browser-native-dsh-poc/change-ledger.md) | PoC 目录外接线、upstream 重放和删除条件。 |
| [runtime-validation-report.md](browser-native-dsh-poc/runtime-validation-report.md) | Chrome 最新复测与历史 WebKit/Safari 部分证据；记录真实模型、VFS、Session、刷新和 Worker 生命周期的验证矩阵及限制。 |
| [runtime-validation-manual.md](browser-native-dsh-poc/runtime-validation-manual.md) | 可复制的 scripted/real E2E、Chrome 长回复流式观测、浏览器存储探测、生命周期测试和人工验收步骤；后续浏览器复测仅用 Chrome。 |
| [tests/browser-storage-boundary.e2e.mjs](browser-native-dsh-poc/tests/browser-storage-boundary.e2e.mjs) | 已有 Chrome/WebKit 的 Storage API 与 OPFS 能力探测结果，不替代 DSH Session durability；本轮不复跑 WebKit。 |
| [next-validation-plan.md](browser-native-dsh-poc/next-validation-plan.md) / [进度](browser-native-dsh-poc/next-validation-progress.md) | 已完成批次的 Chrome 运行时验证计划与进度；Safari 测试按当前安排暂停。 |
| [cloud-backed-workspace-sync-plan.md](browser-native-dsh-poc/cloud-backed-workspace-sync-plan.md) | 云端 Workspace 同步 PoC 的目标、协议、验收标准和仍未完成的浏览器压力/生产化工作。 |
| [workspace-recovery-consistency-plan.md](browser-native-dsh-poc/workspace-recovery-consistency-plan.md) / [进度](browser-native-dsh-poc/workspace-recovery-consistency-progress.md) | 恢复前 revision 分类、retry/pending 分层重放、原请求摘要对账、未知结果隔离与本地数据导出；真实 Chrome 故障验证和真实 LLM 冒烟分别记录。 |
| [cloud-backed-workspace-sync-progress.md](browser-native-dsh-poc/cloud-backed-workspace-sync-progress.md) | 已执行的 Workspace 同步证据：真实 Chrome/LLM 四轮闭环、文件变更矩阵、OS backend 重启、8 客户端协议并发、失败观察和限制。 |
| [durable-workspace-plan.md](browser-native-dsh-poc/durable-workspace-plan.md) / [durable-workspace-progress.md](browser-native-dsh-poc/durable-workspace-progress.md) | 浏览器本地 OPFS/IndexedDB durable Workspace 规划、实现进度、503 刷新恢复证据和未完成故障矩阵。 |
| [shared-workspace-observer-validation-plan.md](browser-native-dsh-poc/shared-workspace-observer-validation-plan.md) / [进度](browser-native-dsh-poc/shared-workspace-observer-validation-progress.md) | 两个独立 Session 共享单 writer Workspace 的只读 observer、stale revision 拒绝、共享 retry snapshot 隔离、显式刷新接管和 fencing 证据；真实 LLM 普通文件 smoke 与 scripted 并发验收分开记录。 |
| [session-projection-authority-validation-plan.md](browser-native-dsh-poc/session-projection-authority-validation-plan.md) / [进度](browser-native-dsh-poc/session-projection-authority-validation-progress.md) | Session projection 的 baseline、Session 过滤、切换、reseed、detach/re-attach 与真实 Worker 证据；同源 authority E2E 验证 observer 可读但不能 append、并发 claim 只有一个 writer；不把 projection 当事实源或后台 Agent。 |
| [workspace-concurrent-revision-validation-plan.md](browser-native-dsh-poc/workspace-concurrent-revision-validation-plan.md) / [进度](browser-native-dsh-poc/workspace-concurrent-revision-validation-progress.md) | Observer 工具前后 revision 校验、revision-only 响应规模、工具执行期间 owner commit 的真实 Chrome 竞态，以及 32 MiB OPFS edit 期间 lease 转移后的旧 writer fencing。 |
| [operational-envelope-validation-plan.md](browser-native-dsh-poc/operational-envelope-validation-plan.md) / [进度](browser-native-dsh-poc/operational-envelope-validation-progress.md) | 上游 release merge 后的四个验证交付面：默认 Browser 工具清单、lazy archive 和插件兼容矩阵、Chrome 多负载容量基线、quota 与正常进程重启恢复；Safari、自然 eviction 和 OS crash 仍未验证。 |
| [mock-and-crash-boundary-validation-plan.md](browser-native-dsh-poc/mock-and-crash-boundary-validation-plan.md) / [进度](browser-native-dsh-poc/mock-and-crash-boundary-validation-progress.md) | 局部浏览器存储丢失、Chrome `SIGKILL`、多 backend 竞争、大型工具参数和 MinIO blob 验证；记录身份恢复与共享 `dataDir` 限制，不把故障注入外推为自然 eviction、OS crash 或生产对象存储。 |
| [browser-lifecycle-ownership-validation-plan.md](browser-native-dsh-poc/browser-lifecycle-ownership-validation-plan.md) / [进度](browser-native-dsh-poc/browser-lifecycle-ownership-validation-progress.md) | 首次 Session/Workspace claim 竞争、冻结页面时 Worker 续租、身份 cookie 丢失导出、Chrome BFCache 诊断及 1/4/8 Worker 容量；真实 BFCache 未命中，容量数据为单机诊断。 |
| [operational-compatibility-matrix.md](browser-native-dsh-poc/operational-compatibility-matrix.md) | 当前 checkout 中真实 Chrome Worker 已执行、由同源 backend 提供、明确排除和逐插件尚未验证的能力；不把模块加载视为插件兼容。 |
| [worker-dependency-closure-validation-plan.md](browser-native-dsh-poc/worker-dependency-closure-validation-plan.md) / [进度](browser-native-dsh-poc/worker-dependency-closure-validation-progress.md) / [request graph](browser-native-dsh-poc/worker-dependency-closure-report.json) | 审计 `web` Worker packer roots 上的静态模块请求、Node proxy 分类和 unresolved builtin；以真实 Chrome DSH shell 与 LLM 文件工具 smoke 验证选定路径，并明确静态闭包不等于实际插件执行图。 |
| [multi-instance-backend-authority-validation-plan.md](browser-native-dsh-poc/multi-instance-backend-authority-validation-plan.md) / [进度](browser-native-dsh-poc/multi-instance-backend-authority-validation-progress.md) | 两个 backend 经 round-robin 共享 Session、Workspace、operation 和 LLM owner authority；Chrome scripted E2E 覆盖重启、response loss 和唯一 operation，真实 LLM 未触发工具；不证明生产 HA。 |
| [timed-hitl-lifecycle-validation-plan.md](browser-native-dsh-poc/timed-hitl-lifecycle-validation-plan.md) / [进度](browser-native-dsh-poc/timed-hitl-lifecycle-validation-progress.md) | 临时 timed schema 的截止前答案、迟答、刷新恢复、迟答去重和关闭恢复；显式 Stop 由活动 HITL 专项验证。 |
| [active-hitl-stop-validation-plan.md](browser-native-dsh-poc/active-hitl-stop-validation-plan.md) / [进度](browser-native-dsh-poc/active-hitl-stop-validation-progress.md) | 官方问答 composer 注入 Session-scoped cancel；Chrome scripted E2E 覆盖 legacy/timed 活动问答、continued 负例、Session aborted 与无 Workspace 副作用；真实 LLM smoke 单独记录。 |
| [browser-runtime-integrity-validation-plan.md](browser-native-dsh-poc/browser-runtime-integrity-validation-plan.md) / [进度](browser-native-dsh-poc/browser-runtime-integrity-validation-progress.md) | 默认交互工具闭环、本地缓存清除后的 backend outage fail-closed、双标签 Worker 写权交接及既有恢复路径回归；脚本使用 scripted LLM，真实模型和生产级故障仍未验证。 |
| [next-integrity-and-lifecycle-plan.md](browser-native-dsh-poc/next-integrity-and-lifecycle-plan.md) / [进度](browser-native-dsh-poc/next-integrity-and-lifecycle-progress.md) | 冷 hydrate 分块与增量 hash、OPFS orphan 回收、pagehide 本地 durable barrier、Session/Workspace/lease 组合恢复；包含真实 Chrome 命令和未覆盖边界。 |
| [tests/default-interaction-tools.e2e.mjs](browser-native-dsh-poc/tests/default-interaction-tools.e2e.mjs) | Chrome 中验证用户问答、工作目录切换和相对路径文件写入进入同一 DSH turn 与 Workspace。 |
| [tests/timed-hitl-lifecycle.e2e.mjs](browser-native-dsh-poc/tests/timed-hitl-lifecycle.e2e.mjs) | Chrome 中验证 timed HITL 的同轮/迟答、两类刷新恢复、隐藏面板恢复，以及 timed/legacy 活动 Stop 和 continued-question 隔离。 |
| [tests/workspace-cache-backend-unavailable.e2e.mjs](browser-native-dsh-poc/tests/workspace-cache-backend-unavailable.e2e.mjs) | 清除 OPFS/IndexedDB 后注入 manifest 503，验证页面与 Worker 不把空 Workspace 标成已同步。 |
| [tests/workspace-worker-handoff.e2e.mjs](browser-native-dsh-poc/tests/workspace-worker-handoff.e2e.mjs) | 两个真实 preview Worker 交接 Workspace lease，验证 fencing token 递增、旧 token 被拒和同 Session 文件工具续接。 |
| [tests/shared-workspace-observer.e2e.mjs](browser-native-dsh-poc/tests/shared-workspace-observer.e2e.mjs) | Chrome 双标签启动不同 Session，共享 Workspace 的只读 observer、dirty retry 隔离、stale read、显式 refresh、旧 fencing 拒绝和 Session receipt 对账。 |
| [tests/session-projection-authority.e2e.mjs](browser-native-dsh-poc/tests/session-projection-authority.e2e.mjs) | Chrome Worker 验证 Session projection 的 baseline/过滤/reseed/detach，以及 Session observer 读取与 writer claim/append authority 的分离。 |
| [tests/workspace-lease-edit-race.e2e.mjs](browser-native-dsh-poc/tests/workspace-lease-edit-race.e2e.mjs) | Chrome 双 Worker 在 OPFS 长 edit 中转移 Workspace writer lease，核对旧 edit 不发布、新 owner receipt/revision 与最终远端内容。 |
| [tests/first-claim-race.e2e.mjs](browser-native-dsh-poc/tests/first-claim-race.e2e.mjs)、[tests/page-freeze-lease-fencing.e2e.mjs](browser-native-dsh-poc/tests/page-freeze-lease-fencing.e2e.mjs)、[tests/identity-cookie-loss.e2e.mjs](browser-native-dsh-poc/tests/identity-cookie-loss.e2e.mjs)、[tests/real-bfcache-lifecycle.e2e.mjs](browser-native-dsh-poc/tests/real-bfcache-lifecycle.e2e.mjs)、[tests/browser-worker-placement-capacity.e2e.mjs](browser-native-dsh-poc/tests/browser-worker-placement-capacity.e2e.mjs) | Chrome 生命周期与写权 E2E：首次 claim 单胜者、冻结页面期间 Worker 续租、身份丢失 fail-closed 与恢复导出、真实 BFCache 拒绝原因和 1/4/8 Worker scripted 容量。 |
| [tests/cold-hydrate-integrity.e2e.mjs](browser-native-dsh-poc/tests/cold-hydrate-integrity.e2e.mjs) | 真实 Chrome 验证远端 Workspace 文件冷启动按 1 MiB chunk 写入 OPFS、range backing、hash 错误 fail-closed 和低 VFS 驻留。 |
| [tests/orphan-blob-reconciliation.e2e.mjs](browser-native-dsh-poc/tests/orphan-blob-reconciliation.e2e.mjs) | 真实 Chrome 验证 metadata transaction abort 后只回收无引用 OPFS blob，metadata 缺失时保留并报告 corruption。 |
| [tests/pagehide-local-barrier.e2e.mjs](browser-native-dsh-poc/tests/pagehide-local-barrier.e2e.mjs) | 真实 Chrome 验证 durable pagehide 的 Worker 本地 flush、ack/终止和 BFCache 保留语义。 |
| [opfs-agent-file-tools-validation-plan.md](browser-native-dsh-poc/opfs-agent-file-tools-validation-plan.md) / [进度](browser-native-dsh-poc/opfs-agent-file-tools-validation-progress.md) | 冷 hydrate 的 OPFS 外置大文件经 DSH `read`/`grep`/`edit`、Workspace receipt 和刷新后同 Session 读取；明确 scripted 大文件场景、真实模型普通文件证据及 grep/超长行限制。 |
| [tests/opfs-agent-file-tools.e2e.mjs](browser-native-dsh-poc/tests/opfs-agent-file-tools.e2e.mjs) | 真实 Chrome Worker 的 12/64 MiB 单文件与 4×16 MiB 工作集验收；标准工具、有限载荷、单次 edit commit、Worker heap 采样和刷新恢复。 |
| [opfs-standard-tool-envelope-validation-plan.md](browser-native-dsh-poc/opfs-standard-tool-envelope-validation-plan.md) / [进度](browser-native-dsh-poc/opfs-standard-tool-envelope-validation-progress.md) | 标准工具资源包络、完整新 blob 上传代价、64 MiB unknown commit 恢复和独立真实模型烟测；明确测量范围与产品化限制。 |
| [chunk-reuse-upload-validation-plan.md](browser-native-dsh-poc/chunk-reuse-upload-validation-plan.md) / [进度](browser-native-dsh-poc/chunk-reuse-upload-validation-progress.md) | 同 Workspace 已提交来源的固定偏移分块复用、非顺序缺块、上传恢复和真实 Chrome 标准 edit 流量；区分上行节省与服务端完整文件成本。 |
| [content-defined-chunking-validation-plan.md](browser-native-dsh-poc/content-defined-chunking-validation-plan.md) / [进度](browser-native-dsh-poc/content-defined-chunking-validation-progress.md) | 实验性 gear CDC 与 1 MiB 固定偏移策略的 Chrome Worker/OPFS 对照；记录合成内容上的估算上行、实际块长分布、CPU/read 成本、协议准入结论与限制。 |
| [tests/content-defined-chunking.e2e.mjs](browser-native-dsh-poc/tests/content-defined-chunking.e2e.mjs) / [content-defined-chunking-chrome-results.json](browser-native-dsh-poc/content-defined-chunking-chrome-results.json) | 在临时 OPFS 文件运行的 18 项算法对照和原始结果；不执行上传、Session 或 LLM 请求。 |
| [content-upload-protocol-validation-plan.md](browser-native-dsh-poc/content-upload-protocol-validation-plan.md) / [进度](browser-native-dsh-poc/content-upload-protocol-validation-progress.md) | 内容分块从算法估算进入 Worker/HTTP 上传协议的规划、实现和实际验收；不等同块级对象存储。 |
| [operational-capacity-chrome-results.json](browser-native-dsh-poc/operational-capacity-chrome-results.json) | Chrome 155.0.8059.85、macOS 的九组单机容量原始样本；是可复跑基线，不是 SLA 或生产容量上限。 |
| [browser-file-tools-next-validation-plan.md](browser-native-dsh-poc/browser-file-tools-next-validation-plan.md) / [进度](browser-native-dsh-poc/browser-file-tools-next-validation-progress.md) | 文件工具资源边界与文本语义的本批计划、实现证据、真实 Chrome/LLM 范围和未验证的 Shell/WASI 边界。 |
| [browser-file-search-isolation-validation-plan.md](browser-native-dsh-poc/browser-file-search-isolation-validation-plan.md) / [进度](browser-native-dsh-poc/browser-file-search-isolation-validation-progress.md) | 模型可控内容/include/glob regex 的可终止 Worker、行与搜索预算、Chrome tool-loop 恢复证据及部署限制。 |
| [next-worker-tool-cancellation-validation-plan.md](browser-native-dsh-poc/next-worker-tool-cancellation-validation-plan.md) / [进度](browser-native-dsh-poc/next-worker-tool-cancellation-validation-progress.md) | 真实 DSH `grep`/OPFS copy-on-write `edit` 期间的 UI Stop、Worker 中断、Session unknown settlement 与同 Session 恢复；真实 LLM 普通文件 smoke 通过，但不覆盖模型自主取消或 Worker 故障。 |
| [tests/browser-native-tool-cancellation.e2e.mjs](browser-native-dsh-poc/tests/browser-native-tool-cancellation.e2e.mjs) | Chrome 验证文件工具执行中的 Stop、OPFS edit staging Worker 终止、刷新后 unknown 结算和同 Session continuation。 |
| [llm-stream-failure-validation-plan.md](browser-native-dsh-poc/llm-stream-failure-validation-plan.md) / [进度](browser-native-dsh-poc/llm-stream-failure-validation-progress.md) | 模型流半包、工具调用 fail-closed、Worker 流中止刷新、Stop 与 fake upstream 取消传播；明确 `assistant/attempt`、`turn/end` 和未覆盖的真实供应商/OS 边界。 |
| [chunk-backed-edit-validation-plan.md](browser-native-dsh-poc/chunk-backed-edit-validation-plan.md) / [进度](browser-native-dsh-poc/chunk-backed-edit-validation-progress.md) | 可写 chunk-backed 文件编辑原型、64 MiB OPFS bounded-memory 证据、故障注入和当前 DSH `edit` materialize 对照；明确尚未接入正式 VFS/Workspace。 |
| [reference-backed-edit-validation-plan.md](browser-native-dsh-poc/reference-backed-edit-validation-plan.md) / [进度](browser-native-dsh-poc/reference-backed-edit-validation-progress.md) | External reference mutation、range-based durable cache/upload、manifest CAS、compact edit receipt、刷新恢复和失败重试；明确 test action、experimental 类型和正式 `edit`/Session 能力仍未接入。 |
| [durable-metadata-and-blob-lifecycle-validation-plan.md](browser-native-dsh-poc/durable-metadata-and-blob-lifecycle-validation-plan.md) / [进度](browser-native-dsh-poc/durable-metadata-and-blob-lifecycle-validation-progress.md) | Workspace metadata 冷加载 fail-closed、全 Workspace manifest/pending 引用扫描、文件与 MinIO orphan GC、过期/损坏 staging 处置和 unknown-commit 回归；不证明跨主机 GC 或生产对象存储。 |
| [next-deep-runtime-validation-plan.md](browser-native-dsh-poc/next-deep-runtime-validation-plan.md) / [进度](browser-native-dsh-poc/next-deep-runtime-validation-progress.md) | 长 Session 冷 hydrate、同 turn 并行只读工具、`assistant/attempt` append 503 后重试与错误收束，以及标准大文件写入和 external/chunk backing 的真实 Chrome 证据；不证明 compaction、离线 outbox 或生产 HA。 |
| [next-session-sustainability-validation-plan.md](browser-native-dsh-poc/next-session-sustainability-validation-plan.md) / [进度](browser-native-dsh-poc/next-session-sustainability-validation-progress.md) | Browser profile compaction 组合、显式模型 context window、大工具结果裁剪、摘要/append 故障恢复、真实 LLM sentinel 回忆和 64 轮冷 hydrate；不证明分页、生产 SLA、自然 eviction 或 Safari。 |
| [session-transport-resilience-validation-plan.md](browser-native-dsh-poc/session-transport-resilience-validation-plan.md) / [进度](browser-native-dsh-poc/session-transport-resilience-validation-progress.md) | Browser Session append 限额切批、提交后响应丢失 seq reconciliation、连续 503 后恢复、Workspace receipt 去重和真实 LLM smoke；明确没有浏览器 durable Session outbox 或 Worker 终止恢复。 |
| [session-outbox-recovery-validation-plan.md](browser-native-dsh-poc/session-outbox-recovery-validation-plan.md) / [进度](browser-native-dsh-poc/session-outbox-recovery-validation-progress.md) | IndexedDB journal、Worker 终止后的 Session watermark 对账、writer fencing、容量与 schema migration、Workspace receipt 协调；真实模型证明 Session 恢复，不证明普通内存 Workspace 文件刷新恢复。 |
| [runtime-capability-probe-validation-plan.md](browser-native-dsh-poc/runtime-capability-probe-validation-plan.md) / [进度](browser-native-dsh-poc/runtime-capability-probe-validation-progress.md) | Worker Host 启动前检查 outbox IndexedDB transaction、同源 backend readiness 和 durable Workspace 的 Worker OPFS 能力；Chrome 故障矩阵与真实模型恢复证据，不代表自然 eviction、启动后依赖持续可用或生产 HA。 |
| [tests/runtime-capability-probes.e2e.mjs](browser-native-dsh-poc/tests/runtime-capability-probes.e2e.mjs) | Chrome 检查 backend 503/协议错误、IndexedDB abort、OPFS probe seam 故障、memory 模式跳过 OPFS、无敏感响应泄露及恢复后单轮执行。 |
| [next-control-channel-conformance-validation-plan.md](browser-native-dsh-poc/next-control-channel-conformance-validation-plan.md) / [进度](browser-native-dsh-poc/next-control-channel-conformance-validation-progress.md) | 页面与 Worker 控制帧的基线、连续 `channelId/seq`、重复去重、跳号/同序冲突 fail-closed 和刷新新通道；不替代 Session event log。 |
| [tests/control-channel-conformance.e2e.mjs](browser-native-dsh-poc/tests/control-channel-conformance.e2e.mjs) | 真实 Chrome 验证控制通道正常投影、故障帧注入、刷新恢复、页面/Worker 错误和跨源请求边界。 |
| [next-control-payload-bounds-validation-plan.md](browser-native-dsh-poc/next-control-payload-bounds-validation-plan.md) / [进度](browser-native-dsh-poc/next-control-payload-bounds-validation-progress.md) | 精确字段集、文本与 JSON frame byte 上限、unknown/cycle fail-closed、安全诊断和刷新恢复；不替代 Session/工具结果的独立载荷预算。 |
| [tests/control-payload-bounds.e2e.mjs](browser-native-dsh-poc/tests/control-payload-bounds.e2e.mjs) | 真实 Chrome Worker/MessagePort 验证最大文本接受、超限/未知/循环坏帧拒绝、页面状态不变、诊断无原始数据和刷新后恢复。 |
| [execution-owner-handoff-validation-plan.md](browser-native-dsh-poc/execution-owner-handoff-validation-plan.md) / [进度](browser-native-dsh-poc/execution-owner-handoff-validation-progress.md) | Session 与 Workspace 双写权有序交接、响应未知后的恢复、旧 owner fencing；Chrome scripted 故障矩阵和真实 LLM 同 Session 双 Worker 文件续接。 |
| [tests/execution-owner-handoff.e2e.mjs](browser-native-dsh-poc/tests/execution-owner-handoff.e2e.mjs) | Chrome 验证正常双 Worker handoff、Session handoff response loss、Workspace release response loss、旧 token fencing 和身份 cookie 不发送给 LLM route。 |
| [principal-scoped-session-isolation-plan.md](browser-native-dsh-poc/principal-scoped-session-isolation-plan.md) / [进度](browser-native-dsh-poc/principal-scoped-session-isolation-progress.md) | PoC principal 授权、Session durable owner、同源身份切换时 OPFS/IndexedDB 隔离；Chrome A→B→A 刷新恢复、handoff 回归与真实 LLM smoke，明确不是生产认证或多租户安全证明。 |
| [tests/principal-scoped-session-isolation.e2e.mjs](browser-native-dsh-poc/tests/principal-scoped-session-isolation.e2e.mjs) | 同一 Chrome context 在保留 OPFS/IndexedDB 时切换两个 PoC principal，验证 Session/Workspace 交叉拒绝及双方各自刷新恢复。 |

### v2 实现和测试入口

| 文件 | 用途 |
|---|---|
| [browser-native-worker.ts](browser-native-dsh-poc/browser-native-worker.ts) | 在 Dedicated Worker 中启动真实 DSH Host。 |
| [browser-native-page-control.ts](../../apps/web/src/browser-native-page-control.ts) | preview 主线程保存 Worker Session owner token、刷新续租，并在 pagehide 请求关闭 Session。 |
| [browser-native-control-channel.ts](../../apps/web/src/browser-native-control-channel.ts) | 定义页面/Worker 控制帧、`control-ready` 基线、连续序列验证和重复去重。 |
| [browser-native-recovery.ts](../../apps/web/src/browser-native-recovery.ts) | 校验 tab-scoped Session/Workspace 恢复记录，并通过 Web Locks 协调同源页面的 writer 恢复。 |
| [browser-native-providers.ts](browser-native-dsh-poc/browser-native-providers.ts) | Worker 侧远程 `SessionPersistence` 和 `LlmAdapter` provider。 |
| [backend-v2.mjs](browser-native-dsh-poc/backend-v2.mjs) | 当前 v2 的实际 Session/LLM 字段、durability、进程内 owner token 校验和 30 秒 lease 过期；没有请求去重账本或跨进程 owner epoch。 |
| [run-v2.mjs](browser-native-dsh-poc/run-v2.mjs) | 构建产物上的 v2 launcher。 |
| [tests/backend-v2.test.mjs](browser-native-dsh-poc/tests/backend-v2.test.mjs) | backend contract tests。 |
| [tests/browser-native-v2.e2e.mjs](browser-native-dsh-poc/tests/browser-native-v2.e2e.mjs) | 真实 DSH Web UI + Chromium + backend 的组合 E2E。 |
| [tests/runtime-validation.e2e.mjs](browser-native-dsh-poc/tests/runtime-validation.e2e.mjs) | Browser-specific roster、真实 LLM VFS 闭环、Session 记忆、刷新易失性、流式 DOM 与凭据流向检查。 |
| [tests/durable-workspace-recovery.e2e.mjs](browser-native-dsh-poc/tests/durable-workspace-recovery.e2e.mjs) | 模型无关的真实 Chrome Worker/OPFS/IndexedDB 503 故障恢复和刷新重试。 |
| [tests/runtime-lifecycle.e2e.mjs](browser-native-dsh-poc/tests/runtime-lifecycle.e2e.mjs) | scripted Chrome 生命周期复测；历史 WebKit 结果仅作对照，覆盖刷新、Stop、失败恢复、backend 重启、lease 冲突和 Worker terminate。 |
| [tests/runtime-real-lifecycle.e2e.mjs](browser-native-dsh-poc/tests/runtime-real-lifecycle.e2e.mjs) | 真实模型 Chrome Stop、`aborted → completed` 恢复、durable Session 和密钥流向检查；历史 WebKit 结果不在本轮复测。 |
| [tests/session-outbox-recovery.e2e.mjs](browser-native-dsh-poc/tests/session-outbox-recovery.e2e.mjs) | Chrome Worker 终止、append/flush response 窗口、IDB abort、writer fencing、容量迁移及 Workspace receipt 恢复。 |
| [tests/browser-native-recovery.spec.ts](browser-native-dsh-poc/tests/browser-native-recovery.spec.ts) | 恢复记录校验、Web Lock 冲突、部分获取回滚和不支持 API 的单测。 |
| [tests/tab-recovery-duplication.e2e.mjs](browser-native-dsh-poc/tests/tab-recovery-duplication.e2e.mjs) | 真实 Chrome opener popup 复制 Session/Workspace 凭据、无 Web Locks fail-closed、刷新接管、旧 fencing 拒绝和同 Session 续聊。 |
| [tests/runtime-streaming.e2e.mjs](browser-native-dsh-poc/tests/runtime-streaming.e2e.mjs) | 真实 Chrome 长回复的逐步 DOM、输入草稿、Stop、滚动和主线程 long-task 观测。 |

### assistant-ui 增量 PoC 入口

| 文件 | 用途 |
|---|---|
| [assistant-ui-browser-native-dsh-poc/README.md](assistant-ui-browser-native-dsh-poc/README.md) | 运行方式、职责分界、事实归属、验证范围和明确限制。 |
| [assistant-ui-browser-native-dsh-poc/src/dsh-client.ts](assistant-ui-browser-native-dsh-poc/src/dsh-client.ts) | 在不挂载原生 DSH UI 的情况下启动 Worker、正式 Client composition 和 Session retain。 |
| [assistant-ui-browser-native-dsh-poc/src/dsh-session-adapter.ts](assistant-ui-browser-native-dsh-poc/src/dsh-session-adapter.ts) | 将 DSH Session event source 适配为 assistant-ui External Store，并将输入回调到 `Session.prompt()`。 |
| [assistant-ui-browser-native-dsh-poc/tests/browser-native-assistant-ui.e2e.mjs](assistant-ui-browser-native-dsh-poc/tests/browser-native-assistant-ui.e2e.mjs) | assistant-ui 页面、真实 DSH Worker、backend Session durability 和刷新恢复的组合验证。 |
| [assistant-ui-browser-native-dsh-poc/tests/browser-native-assistant-ui.safari.e2e.mjs](assistant-ui-browser-native-dsh-poc/tests/browser-native-assistant-ui.safari.e2e.mjs) | Safari.app WebDriver、真实 LLM、工具调用、失败恢复、流式 DOM 轨迹和刷新续接验证。 |

### CopilotKit 增量 PoC 入口

| 文件 | 用途 |
|---|---|
| [copilotkit-browser-native-dsh-poc/README.md](copilotkit-browser-native-dsh-poc/README.md) | 唯一可见 CopilotKit 聊天层、运行命令、手动验收步骤和当前生产限制。 |
| [copilotkit-browser-native-dsh-poc/design.md](copilotkit-browser-native-dsh-poc/design.md) | SaaS 业务 UI、页面工具、DSH Session 与模型凭据的数据归属。 |
| [copilotkit-browser-native-dsh-poc/lessons-learned.md](copilotkit-browser-native-dsh-poc/lessons-learned.md) | CopilotKit/DSH 时序、停止、工具身份、消息排版和真实浏览器测试陷阱。 |
| [copilotkit-browser-native-dsh-poc/progress.md](copilotkit-browser-native-dsh-poc/progress.md) | 当前实现阶段、验证状态和未覆盖范围。 |
| [copilotkit-browser-native-dsh-poc/test-record.md](copilotkit-browser-native-dsh-poc/test-record.md) | scripted/真实模型 E2E、Chrome/WebKit、backend restart 和安全检查证据。 |
| [copilotkit-browser-native-dsh-poc/src/dsh-agui-agent.ts](copilotkit-browser-native-dsh-poc/src/dsh-agui-agent.ts) | DSH Session 到 AG-UI 的 adapter；不创建第二个模型循环。 |
| [copilotkit-browser-native-dsh-poc/src/main.tsx](copilotkit-browser-native-dsh-poc/src/main.tsx) | SaaS 工作台、CopilotKit chat 和可编辑业务操作卡片。 |
| [copilotkit-browser-native-dsh-poc/tests/copilotkit-browser-native.e2e.mjs](copilotkit-browser-native-dsh-poc/tests/copilotkit-browser-native.e2e.mjs) | 真实模型的多轮、Agentic UI、HITL、停止、恢复、排版、安全和双标签验收。 |

### 成熟 SaaS 对照与复杂实验入口

| 文件 | 用途 |
|---|---|
| [saas-agentic-ui-comparison-poc/README.md](saas-agentic-ui-comparison-poc/README.md) | 三条路线共用业务组件、mock API、Browser-Native DSH Loop 的基础对照入口。 |
| [saas-agentic-ui-comparison-poc/test-results.md](saas-agentic-ui-comparison-poc/test-results.md) | 基础三路线的 scripted/真实模型、Chrome/WebKit 和持久化证据。 |
| [saas-agentic-ui-comparison-poc/complex/README.md](saas-agentic-ui-comparison-poc/complex/README.md) | 复杂续约实验的安装、启动、限制和主验收范围。 |
| [saas-agentic-ui-comparison-poc/complex/design-and-assessment.md](saas-agentic-ui-comparison-poc/complex/design-and-assessment.md) | 跨页面上下文、共享组件、frontend tool、HITL 和分段 DSH turn 的设计判断。 |
| [saas-agentic-ui-comparison-poc/complex/test-results.md](saas-agentic-ui-comparison-poc/complex/test-results.md) | 复杂实验实际命令、浏览器证据、回归、失败修正和未验证范围。 |

### 历史实验和阅读注意事项

旧版 [implementation-plan.md](browser-native-dsh-poc/implementation-plan.md)、[progress.md](browser-native-dsh-poc/progress.md)、[protocol.md](browser-native-dsh-poc/protocol.md)、[protocol.mjs](browser-native-dsh-poc/protocol.mjs)、`public/` 和对应测试用于追溯独立协议实验。旧协议中的 renew、15 秒 lease 和 request-id replay 不适用于 v2；判断当前实现时以 v2 源码和测试为准，以 README 与进度记录辅助定位；v2 规划仍包含未实现的目标。

-----

## PoC 手动验收与经验

Browser-Native DSH、assistant-ui 和 CopilotKit 三套基础 PoC 共用同一个 DSH Agent Loop 思路，但验证范围不同。基础三路线的业务对照入口见[成熟 SaaS 三路线实验](saas-agentic-ui-comparison-poc/README.md)；CopilotKit 复杂路线的手动验收见[复杂续约实验手册](saas-agentic-ui-comparison-poc/complex/manual-acceptance.md)。旧 CopilotKit 增量 PoC 的实现陷阱和回归证据仍见[实施经验与陷阱](copilotkit-browser-native-dsh-poc/lessons-learned.md)与[验收测试记录](copilotkit-browser-native-dsh-poc/test-record.md)。

验收时应先区分三种事实：页面是否显示了 live read model，Session 是否记录了正式事件，turn 是否以完成或明确错误结束。基础对照只有在相同 v2 profile、backend、业务组件和任务矩阵下才可比较呈现层差异；复杂实验以 CopilotKit 的原生前端工具/HITL 作为主验收结论，同时保留另外两条的早期真实 WebKit、真实 Chrome 对照和最终 scripted 结果。不要把这些早期对照或 scripted 结果写成三路线已经完成等量最终真实复杂矩阵。

-----

## 证据层级与状态标记

### 证据优先级

阅读任一研究文档时，按下面顺序判断“这件事是否已经实现”：

1. 当前 checkout 的源代码和实际测试结果。
2. PoC README、progress 和 change ledger 中注明版本的验证记录；旧协议文档只说明旧实验。
3. DSH package README、subsystem 文档和架构文档。
4. 实施方案中的明确规格和验收标准。
5. 研究报告中的设计判断、外部项目文档和生态比较。

研究报告可以提出目标，但不能覆盖代码和测试对当前行为的事实约束。实施方案可以规定未来的 Definition of Done，但不能替代已经通过的 E2E。

### 三种状态

| 状态 | 含义 | 常见文档位置 |
|---|---|---|
| 已验证 | 当前代码或测试已经观察到的行为。 | PoC README、progress、实现和 tests。 |
| 设计中 | 具体协议、包边界或验收方案，尚未作为普通 DSH 能力发布。 | implementation plan、综合报告的建议章节。 |
| 历史/参考 | 旧实验、外部项目或被替代的方案，只用于理解演进。 | PoC 旧文件、生态调研和历史记录。 |

对外描述当前成果时，推荐使用：“Browser-Native DSH runtime substrate、三路线共同 mock 业务闭环，以及 CopilotKit 主验收路线和 assistant-ui 对照路线的复杂 Agentic UI 故事已通过 PoC 验证；mock API 已覆盖角色/版本检查、幂等 receipt 与持久化重启，但生产 typed business capability、授权、跨进程幂等、未知结果恢复及多租户安全仍需真实 SaaS API 验收。”

-----

## 当前统一结论

- Agentic UI 的正确目标是复用既有 SaaS 的业务能力和 GUI，而不是让模型生成任意 HTML、JavaScript 或第二套 CRM。
- Browser-Native 的严格含义是 Agent Loop 驻留 Dedicated Worker，并通过同源、受限的 LLM proxy 请求模型；Backend callback 不能被误写成 Browser-Native Loop。
- Main Thread 负责真实 UI、结构化 state adapter、用户手势和受控 action；Worker 负责 DSH Loop、Tool orchestration 和 Session projection；Backend 负责身份、租户、业务授权、权威副作用和 durable job。
- DSH 当前已有 Agent Loop、Tool lifecycle、Session persistence、Tool view、Conversation Node 和 Worker runtime 基座；它们需要通过新的 typed UI capability seam 组合，而不是复制一个 Browser Agent Loop。
- v2 PoC 已验证真实 DSH Worker Host、`ctx.agentLoop`、远程 Session persistence、同源 LLM proxy、flush durability 和当前 backend instance 内的 owner fencing。三路线基础实验在相同 mock SaaS 组件/API 上验证了业务 UI state read、受控 action 和结果回到原 DSH turn 的最小闭环；复杂实验又让 assistant-ui 与 CopilotKit 在同一跨客户批量续约真实模型故事上通过 Chrome 与 Playwright WebKit，验证 frontend tool、HITL、版本冲突、取消、刷新和写权恢复。它们尚未验证真实业务 API 授权、生产幂等/receipt、多租户安全或 Browser-Native handoff。DSH 已有问答和审批等具体 UI continuation，复杂 CopilotKit E2E 也验证了这些工具的审批、拒绝、取消和停止恢复。
- assistant-ui 增量 PoC 已验证聊天层可以通过 `ExternalStoreRuntime` 消费 DSH Session 投影并把文本 prompt 送入同一个 DSH Agent Loop；它没有把 assistant-ui history、AG-UI state 或 frontend tool callback 提升为 DSH 的权威事实。
- CopilotKit 增量 PoC 和复杂实验已在真实 Chrome 与 Playwright WebKit/真实 LLM 下验证页面业务交互闭环：DSH tool call 触发 CopilotKit 表单或前端工具，用户编辑、确认或回答，模拟 SaaS 数据更新，最终结果按原 DSH 调用身份写入 Session，原 Agent Loop 继续生成回复。CopilotKit 只作为聊天和应用交互层，未并行挂载 DSH 原生聊天，也未引入第二个 Agent Loop。
- DSH Web UI 的内部扩展性强于外部嵌入性：它适合 DSH-native 工作台和愿意采用 DSH Client composition 的产品；一般既有 SaaS 不应因为 DSH 有 Slot/Conversation/Tool 扩展点，就默认迁移到 DSH Web boot graph。
- 对题设成熟 React SaaS，基础业务闭环三者均可实现；在 DSH Loop 必须是唯一执行者的前提下，复杂 Agentic UI 也先评估 assistant-ui，CopilotKit 作为需要高复用应用交互设施时的条件性升级路线，DSH-native 产品再优先考虑 DSH 原生 UI。复杂真实模型证据已覆盖 CopilotKit 与 assistant-ui，但 DSH 原生入口尚未完成等量真实模型复杂矩阵，三者都未生产定案。
- 模型可见的 UI state 必须能从 Session event/projection 重建；业务提交必须以 SaaS backend 的 receipt 为准；连接丢失时必须区分 rejected、committed 和 unknown。
- 浏览器适合主持当前交互，不适合成为 provider secret、业务授权、长期运行或多租户隔离的最终权威；长期任务需要显式 handoff，且 handoff 后只能有一个 active owner。
- 最小下一步应是一个真实垂直闭环，例如 `customer.create` 或 release approval：既有 surface + typed state + user approval + SaaS API + idempotency/receipt + Session replay。

### 研究成果的意义

两类研究结合后，DSH 获得的不是一个孤立的浏览器 Demo，而是一种可渐进落地的执行模式：既有 SaaS 保留业务规则和 UI 投资，DSH 提供 Agent Loop、Tool 生命周期、Session 回放和插件组合，Browser Native 提供当前页面中的低延迟交互，Backend/Durable Worker 提供授权、持久化和长期任务连续性。

这使 Chat UI 成为既有 SaaS 的自然语言任务编排层，而不是替代既有 GUI 的第二个产品；也使 Browser-Native 不必把 DSH 重定位为 Browser Harness，而可以成为 DSH 的一个显式、可审计、可恢复的执行 profile。

-----

## 维护规则

- 新增研究草稿时，先判断它属于哪条研究轴，再在本文对应表格和阅读路径中加入入口。
- 新增 `docs/drafts/*.md` 时，把文件登记到 `scripts/translation-pairing.manifest.json` 的 `excluded` 清单；本目录是中文研究草稿集合，不自动要求英文 counterpart。
- 改动上游已有文件（而非新增研究目录）前，先读[上游合并冲突最小化规范](upstream-merge-conflict-policy.md)：独立目录优先、最小增量、生成文件用生成器重建、测试用稳定锚点。
- 新增 PoC 文件时，先更新 [PoC README](browser-native-dsh-poc/README.md) 的目录边界和验证入口；当前 v2 字段与行为引用 backend/providers 和对应测试，未来要求放在 v2 规划中；[protocol.md](browser-native-dsh-poc/protocol.md)只保留旧版独立实验协议。
- 研究文档中的“已验证”和“建议”必须显式区分；运行时行为以源码和测试为准，设计目标以实施方案为准。
- `docs/drafts/` 当前不在 VitePress 网站的公开页面清单中；不要把这里的研究草稿误当作已发布用户文档。需要正式发布时，应先迁移到合适的 `docs/` owner，并按双语和网站 manifest 规则处理。
- 不在本文复制专题文档的完整协议、代码或历史；本文只维护目录关系、阅读顺序、证据边界和跨主题综述。

## Dev Note

本文是 `docs/drafts/` 的目录级 scratch 入口，不是稳定架构决策、包 README 或发布文档。它只索引当前研究成果并总结跨文档关系；具体事实仍由链接到的专题文档、源码、测试和 PoC 协议各自拥有。
