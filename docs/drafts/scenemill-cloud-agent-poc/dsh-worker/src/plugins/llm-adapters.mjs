/**
 * LLM Adapters for the SceneMill Cloud Agent PoC:
 *
 * 1. `scenemill-demo` (ScriptedDemoLlmAdapter):
 *    Zero-key deterministic streaming adapter for offline E2E & CI verification.
 *    Supports `[delay:<ms>]` in user prompts for deterministic cancel / wall-clock /
 *    lease-renewal testing while honoring `options.signal`.
 *
 * 2. `scenemill-proxy` (OpenAiCompatibleProxyLlmAdapter):
 *    Streams OpenAI-compatible SSE from SceneMill Java's `/internal/agent/llm`
 *    proxy so upstream API keys never live inside the Node DSH worker container.
 */

import { LlmAdapter, LlmError } from '@deepseek-ai/dsh-llm'
import { randomUUID } from 'node:crypto'

async function sleepAbortable(ms, signal) {
  if (ms <= 0) return
  signal?.throwIfAborted()
  await new Promise((resolve, reject) => {
    const onAbort = () => {
      clearTimeout(timer)
      reject(signal.reason ?? new DOMException('Aborted', 'AbortError'))
    }
    const timer = setTimeout(() => {
      signal?.removeEventListener('abort', onAbort)
      resolve()
    }, ms)
    timer.unref?.()
    signal?.addEventListener('abort', onAbort, { once: true })
  })
}

export class ScriptedDemoLlmAdapter extends LlmAdapter {
  providerInfo(provider) {
    return { id: provider, name: 'SceneMill Scripted Demo LLM (Offline)' }
  }

  async resolveModel(provider, model) {
    return {
      provider,
      id: model,
      name: model,
      context: { contextWindow: 128000 },
      defaultMaxTokens: 4096,
      inputModalities: ['text'],
    }
  }

  async *stream(options) {
    options.signal?.throwIfAborted()
    const messages = options.messages ?? []
    const lastMsg = messages[messages.length - 1]
    const lastUserText = extractLastUserText(messages)
    const hasToolResult = lastMsg?.role === 'tool'

    // Deterministic slow-turn hook for cancel / wall-clock / lease-renew tests
    const delayMatch = lastUserText.match(/\[delay:(\d+)\]/)
    if (delayMatch) {
      const delayMs = Math.min(Number(delayMatch[1]), 60_000)
      await sleepAbortable(delayMs, options.signal)
    }

    if (!hasToolResult && /角色|对白|剧本|分镜|视频|生成|script|character|video/i.test(lastUserText)) {
      const wantsVideo = /生成视频|提交视频|video/i.test(lastUserText)
      const toolName = wantsVideo
        ? 'propose_video_generation'
        : 'mcp__scenemill__character_list'
      const toolArgs = wantsVideo
        ? JSON.stringify({
            storyboardPanelId: 'panel-ep03-s01',
            publicModelId: 'seedance-2.0-pro',
            durationSeconds: 5,
            visualPrompt: '特写镜头，咖啡馆暖光，林小婉微笑点头并说出对白。',
            estimatedCredits: 35,
          })
        : JSON.stringify({ projectId: 'proj-demo-001' })

      const callId = `call_${randomUUID().slice(0, 8)}`
      yield { type: 'block-start', index: 0, blockType: 'tool-call' }
      yield { type: 'tool-call-delta', index: 0, id: callId, name: toolName, argumentsDelta: toolArgs }
      yield {
        type: 'block-end',
        index: 0,
        block: { type: 'tool-call', id: callId, name: toolName, arguments: toolArgs },
      }
      yield { type: 'usage', usage: { inputTokens: 420, outputTokens: 64, totalTokens: 484 } }
      yield { type: 'finish', reason: { kind: 'tool-calls' } }
      return
    }

    const summary = hasToolResult
      ? `已完成 SceneMill 项目数据核查。工具返回结果：${extractToolText(lastMsg)}。如需继续修改分镜提示词或发起视频生成提案，请告诉我具体镜头编号。`
      : `收到你的指令：「${lastUserText}」。我可以帮你查询当前项目的剧本、角色参考图、分镜列表，或在人工确认前起草视频生成提案。`

    yield { type: 'block-start', index: 0, blockType: 'text' }
    const chunks = summary.match(/.{1,12}/g) ?? [summary]
    for (const part of chunks) {
      options.signal?.throwIfAborted()
      await sleepAbortable(5, options.signal)
      yield { type: 'text-delta', index: 0, text: part }
    }
    yield { type: 'block-end', index: 0, block: { type: 'text', text: summary } }
    yield { type: 'usage', usage: { inputTokens: 680, outputTokens: 120, totalTokens: 800 } }
    yield { type: 'finish', reason: { kind: 'stop' } }
  }
}

export class OpenAiCompatibleProxyLlmAdapter extends LlmAdapter {
  constructor(config) {
    super()
    this.defaultBaseUrl = config.proxyBaseUrl || ''
    this.fetchImpl = config.fetchImpl ?? globalThis.fetch
    this.turnCredentials = config.turnCredentials
  }

  providerInfo(provider) {
    return { id: provider, name: 'SceneMill Internal LLM Proxy' }
  }

  async resolveModel(provider, model) {
    return {
      provider,
      id: model,
      name: model,
      context: { contextWindow: 128000 },
      defaultMaxTokens: 4096,
      inputModalities: ['text'],
    }
  }

  async *stream(options) {
    const creds = this.turnCredentials.get(options.sessionId)
    const baseUrl = (creds?.llmProxyUrl || this.defaultBaseUrl).replace(/\/+$/, '')
    if (!baseUrl) {
      throw new LlmError('scenemill-proxy requires llmProxyUrl in turn delegatedAuth or LLM_PROXY_BASE_URL', 'INVALID_CREDENTIAL')
    }

    const openAiMessages = options.messages.map(toOpenAiMessage)
    const body = {
      model: options.model,
      messages: openAiMessages,
      stream: true,
      ...(options.maxTokens ? { max_tokens: options.maxTokens } : {}),
      ...(options.tools?.length
        ? {
            tools: options.tools.map((t) => ({
              type: 'function',
              function: { name: t.name, description: t.description, parameters: t.parameters },
            })),
          }
        : {}),
    }

    const res = await this.fetchImpl(`${baseUrl}/v1/chat/completions`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        ...(creds?.llmToken ? { Authorization: `Bearer ${creds.llmToken}` } : {}),
      },
      body: JSON.stringify(body),
      signal: options.signal,
    })

    if (!res.ok) {
      const errBody = await res.text().catch(() => '')
      throw new LlmError(`LLM proxy returned HTTP ${res.status}: ${errBody.slice(0, 200)}`, 'PROVIDER_ERROR', { status: res.status })
    }

    let fullText = ''
    let startedText = false
    const reader = res.body.getReader()
    const decoder = new TextDecoder()
    let buffer = ''

    while (true) {
      options.signal?.throwIfAborted()
      const { done, value } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true })
      const lines = buffer.split('\n')
      buffer = lines.pop() ?? ''

      for (const rawLine of lines) {
        const line = rawLine.trim()
        if (!line.startsWith('data:')) continue
        const payload = line.slice(5).trim()
        if (payload === '[DONE]') continue
        const parsed = JSON.parse(payload)
        const delta = parsed.choices?.[0]?.delta
        if (delta?.content) {
          if (!startedText) {
            startedText = true
            yield { type: 'block-start', index: 0, blockType: 'text' }
          }
          fullText += delta.content
          yield { type: 'text-delta', index: 0, text: delta.content }
        }
      }
    }

    if (startedText) {
      yield { type: 'block-end', index: 0, block: { type: 'text', text: fullText } }
    }
    yield { type: 'usage', usage: { inputTokens: 0, outputTokens: 0, totalTokens: 0 } }
    yield { type: 'finish', reason: { kind: 'stop' } }
  }
}

function extractLastUserText(messages) {
  for (let i = messages.length - 1; i >= 0; i -= 1) {
    if (messages[i]?.role !== 'user') continue
    const blocks = Array.isArray(messages[i].content) ? messages[i].content : []
    return blocks.filter((b) => b.type === 'text').map((b) => b.text).join('\n')
  }
  return ''
}

function extractToolText(msg) {
  const blocks = Array.isArray(msg?.content) ? msg.content : []
  return blocks.filter((b) => b.type === 'text').map((b) => b.text).join('\n').slice(0, 240)
}

function toOpenAiMessage(msg) {
  const text = (Array.isArray(msg.content) ? msg.content : [])
    .filter((b) => b.type === 'text')
    .map((b) => b.text)
    .join('\n')
  return { role: msg.role === 'developer' ? 'system' : msg.role, content: text }
}

export const name = 'scenemill-llm-adapters'

export function apply(ctx, config = {}) {
  const turnCredentials = new Map()
  const demo = new ScriptedDemoLlmAdapter()
  const proxy = new OpenAiCompatibleProxyLlmAdapter({
    proxyBaseUrl: config.proxyBaseUrl || process.env.LLM_PROXY_BASE_URL || '',
    fetchImpl: config.fetchImpl,
    turnCredentials,
  })
  ctx.llm.registerAdapter(['scenemill-demo'], demo)
  ctx.llm.registerAdapter(['scenemill-proxy'], proxy)
  return { turnCredentials }
}
