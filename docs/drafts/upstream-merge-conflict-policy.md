---
description: "research fork 与上游 release 合并时的冲突最小化规范：按 2026-12-01 合并 dsh-v0.2.3-alpha.3 的 41 个真实冲突归纳，说明独立目录、最小增量、生成文件与测试锚点的取舍。"
---

# research fork 的上游合并冲突最小化规范

## 适用范围

本仓库是 `deepseek-ai/deepseek-harness` 的追踪与研究 fork，`research` 分支需要持续合并上游 release。本文规定研究代码与文档的落位方式，使每次合并的冲突数量与解决成本最小。规范来自 2026-12-01 合并 `dsh-v0.2.3-alpha.3` 的实测：上游 7727 个提交对 research 339 个提交，产生 41 个冲突文件，其中约三分之二本可避免。

## 规则

### 1. 独立目录优先

研究产物优先放在 `docs/drafts/<topic>/` 或独立包内。这次合并中，所有完全位于 `docs/drafts/` 的研究内容零冲突；冲突全部集中在 research 改动过上游已有文件的地方。

### 2. 必须改上游文件时，只做最小增量

不重排上游段落，不改无关行，不重写整段。上游段落一旦被 research 整段改写，下一次上游修改同一段必然产生整段三方冲突，解决时要逐句判断哪边保留。优先用追加而不是替换。

### 3. 不复制上游段落再修改

需要在上游段落里补一句时，只追加那一句；不要复制整段到研究侧再改一个词。这次 `packages/core/tools/README.md`、`webworker-runtime/README.md`、`ui-sidebar-documentpreview/README.md` 的冲突都是「research 改写了上游也会改的整段」，解决时只能人工重建上游段落再回填研究句子。

### 4. 研究 feature 用新文件加一行注入点

`packages/subagent/subagent/src/stop-propagation.ts` 是正面案例：feature 主体在新文件，上游只多一行 `installSubagentStopPropagation(...)` 调用。上游重构 `manager.ts`/`activation.ts` 时，该文件零冲突，注入点只需把回调改到新作用域。反面案例是把研究字段直接加进上游接口（`stoppedByAncestor` 加在 `ActivationBase`），上游重设计该类型时必须人工重新落位。

### 5. 上游已有等价实现时，采用上游并删除研究版本

research 的 ui-chat transcript 窗口化（`chat-window.ts`、`windowFloorTurn`、`onShowEarlier`）与上游的 composable tool registries 解决同一问题。合并时整体采用上游并删除研究文件，比维护两套模型便宜得多。删除后要同步清理上游类型里为研究 feature 预留的字段，否则留下死 props。

### 6. 生成文件永远用生成器重建

`docs/config-catalog*.md`、各 `README.i18n.yaml`、`packages/workflow/workflow-ptc/src/guest-source.ts` 都有归属生成器。冲突时不手工合并，直接取一侧后运行 `gen-config-catalog`、`verify-translation-pairing --write <pairs>`、`gen-workflow-guest` 重建。手工合并生成文件几乎必然留下不一致。

### 7. 新增 locale key 一次补全全部语言字典

上游的 `LocaleDictOf` 要求每个语言字典键集完全一致。research 的 `nav.stop`、`error.stopFailed` 只落在 zh/en 两个字典，合并后其余 6 个字典类型报错。新增 key 时必须同时补全所有字典。

### 8. 测试断言用稳定锚点，不用精确 accessible name

上游经常调整 a11y 名称（这次 `Account menu` 变成 `Account menu: More`，`New session` 变成品牌复合标签）。测试优先用 `data-*` 属性或 `getByTestId` 定位；必须按名称断言时用正则匹配前缀。精确匹配 `getByRole('button', { name: 'New session' })` 在每次上游 a11y 调整时都会失败。

### 9. 合并流程

先 `git merge --no-commit --no-ff <tag>` 拿到冲突清单，按文件分类（上游已等价 / 需要保留研究特性 / 生成文件 / 双语记录），再逐类解决。解决后必跑：`pnpm typecheck`（Host 与 Client 两个 program）、受影响包的 vitest、以及 `verify-config-catalog`、`verify-translation-pairing`、`verify-workflow-guest`。冲突分类与解决方式记进合并提交信息，供下次合并参考。

### 10. 研究专有文档登记到双语排除清单

`docs/drafts/` 下的中文研究草稿新增时，同步登记到 `scripts/translation-pairing.manifest.json` 的 `excluded`，否则 `verify-translation-pairing` 会阻塞合并。
