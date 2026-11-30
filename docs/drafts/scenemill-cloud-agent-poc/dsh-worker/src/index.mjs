/**
 * Entrypoint for the stripped headless SceneMill Cloud Agent DSH Worker.
 *
 * Mounts ONLY the minimal Cordis runtime kernel (~14 services, zero dsh-base,
 * zero local fs/shell/ripgrep/PTY/SQLite) plus SceneMill's HTTP persistence,
 * budget guard, LLM adapters, and HTTP/NDJSON worker gateway.
 */

import { Context } from '@deepseek-ai/cordis'
import * as timerPlugin from '@deepseek-ai/cordis-plugin-timer'
import * as llmPlugin from '@deepseek-ai/dsh-llm'
import * as llmRetryPlugin from '@deepseek-ai/dsh-llm-retry'
import * as sessionPlugin from '@deepseek-ai/dsh-session'
import * as sessionProjectionPlugin from '@deepseek-ai/dsh-session-projection'
import * as checkpointPolicyPlugin from '@deepseek-ai/dsh-session-checkpoint-policy'
import * as systemPromptPlugin from '@deepseek-ai/dsh-system-prompt'
import * as toolsPlugin from '@deepseek-ai/dsh-tools'
import * as tokenMeterPlugin from '@deepseek-ai/dsh-token-meter'
import * as compactionPlugin from '@deepseek-ai/dsh-compaction-basic'
import * as agentPlugin from '@deepseek-ai/dsh-agent'
import * as agentLoopPlugin from '@deepseek-ai/dsh-agent-loop'

import { apply as applySessionHttp } from './plugins/session-http.mjs'
import { apply as applyLlmAdapters } from './plugins/llm-adapters.mjs'
import { apply as applyBudgetGuard } from './plugins/budget-guard.mjs'
import { SceneMillHttpWorker } from './plugins/http-worker.mjs'

/**
 * Cordis accepts a plugin function or an `{ apply }` object. Packages that
 * export their plugin as a default function need the module namespace
 * unwrapped before it reaches `ctx.plugin()`.
 *
 * @param {Record<string, unknown>} moduleNamespace imported plugin module
 * @returns {unknown} the plugin value Cordis can resolve
 */
function asPlugin(moduleNamespace) {
  return moduleNamespace.default ?? moduleNamespace
}

export async function startSceneMillWorker(options = {}) {
  const ctx = new Context()

  await ctx.plugin(asPlugin(timerPlugin))
  await ctx.plugin(asPlugin(llmPlugin))
  await ctx.plugin(asPlugin(llmRetryPlugin))
  await ctx.plugin(asPlugin(sessionPlugin))
  await ctx.plugin(asPlugin(sessionProjectionPlugin))
  await ctx.plugin(asPlugin(systemPromptPlugin), {
    includeHarnessIdentity: false,
    includeRuntimeContext: false,
    personaPrefix:
      'You are SceneMill Creative Copilot for script refinement, character/asset checks, and storyboard production.',
  })
  await ctx.plugin(asPlugin(toolsPlugin))
  await ctx.plugin(asPlugin(tokenMeterPlugin))
  await ctx.plugin(asPlugin(compactionPlugin))
  await ctx.plugin(asPlugin(agentPlugin))
  await ctx.plugin(asPlugin(agentLoopPlugin), { maxParallelToolCalls: 6, agents: [] })

  let persistence
  let llmState
  await ctx.plugin({
    name: 'scenemill-session-http',
    apply(c) {
      persistence = applySessionHttp(c, {
        baseUrl: options.persistenceBaseUrl ?? process.env.PERSISTENCE_BASE_URL,
        internalSecret: options.internalSecret ?? process.env.WORKER_INTERNAL_SECRET,
        workerId: options.workerId ?? process.env.WORKER_ID,
        fetchImpl: options.fetchImpl,
      })
    },
  })
  await ctx.plugin(asPlugin(checkpointPolicyPlugin))
  await ctx.plugin({
    name: 'scenemill-llm-adapters',
    inject: ['llm'],
    apply(c) {
      llmState = applyLlmAdapters(c, {
        proxyBaseUrl: options.llmProxyBaseUrl ?? process.env.LLM_PROXY_BASE_URL,
        fetchImpl: options.fetchImpl,
      })
    },
  })
  await ctx.plugin({
    name: 'scenemill-budget-guard',
    apply(c) {
      applyBudgetGuard(c, { defaultMaxSteps: options.defaultMaxSteps ?? 12 })
    },
  })

  const worker = new SceneMillHttpWorker(ctx, {
    port: options.port ?? Number(process.env.WORKER_PORT ?? 3100),
    host: options.host ?? '0.0.0.0',
    internalSecret: options.internalSecret ?? process.env.WORKER_INTERNAL_SECRET ?? 'poc-internal-shared-secret-change-in-prod',
    idleEvictMs: options.idleEvictMs ?? Number(process.env.IDLE_EVICT_MS ?? 60_000),
    defaultProvider: options.defaultProvider ?? process.env.DEFAULT_LLM_PROVIDER ?? 'scenemill-demo',
    defaultModel: options.defaultModel ?? process.env.DEFAULT_LLM_MODEL ?? 'scenemill-scripted-v1',
    persistence,
    turnCredentials: llmState?.turnCredentials,
    fetchImpl: options.fetchImpl,
  })
  const address = await worker.start()
  return { ctx, worker, address }
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const { ctx, worker, address } = await startSceneMillWorker()
  console.error(`[scenemill-dsh-worker] listening on http://${address.address}:${address.port} (zero dsh-base)`)

  const shutdown = async (signal) => {
    console.error(`[scenemill-dsh-worker] received ${signal}, draining active sessions...`)
    await worker.drainAndClose()
    await ctx.fiber.dispose()
    process.exit(0)
  }
  process.on('SIGTERM', () => void shutdown('SIGTERM'))
  process.on('SIGINT', () => void shutdown('SIGINT'))
}
