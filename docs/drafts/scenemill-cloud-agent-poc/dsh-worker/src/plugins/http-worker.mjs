/**
 * Thin Internal HTTP + NDJSON Cordis Worker Plugin (`@scenemill/dsh-http-worker`).
 *
 * Replaces stdio `dsh-sdk-jsonrpc-server` for multi-user Java Spring Boot integration:
 * - POST /internal/v1/turns                  -> create or resume session, stream NDJSON frames
 * - POST /internal/v1/sessions/:id/cancel    -> cooperative `agent.cancel()` + flush
 * - GET  /internal/v1/health                 -> activeTurns, activeHandles, rssBytes, idleSinceMs
 *
 * Idle Session Eviction (Scale-to-Zero friendly):
 * After a turn finishes and flushes durably, idle AgentHandles are disposed after
 * `idleEvictMs` (default 60s), releasing V8 heap and PG write leases automatically.
 */

import http from 'node:http'
import { randomUUID } from 'node:crypto'
import { SessionId } from '@deepseek-ai/dsh-session'
import { MessageId } from '@deepseek-ai/dsh-llm'
import { installAgentBudgetGuard } from './budget-guard.mjs'
import { registerScopedScenemillTools } from './tool-bridge.mjs'

export const name = 'scenemill-http-worker'

export class SceneMillHttpWorker {
  #handles = new Map() // sessionId -> { handle, lastActiveAt, evictTimer, turnActive }
  #activeTurns = 0
  #idleSinceMs = Date.now()
  #draining = false
  #server

  constructor(ctx, config) {
    this.ctx = ctx
    this.port = config.port ?? 3100
    this.host = config.host ?? '0.0.0.0'
    this.internalSecret = config.internalSecret
    this.idleEvictMs = config.idleEvictMs ?? 60_000
    this.defaultProvider = config.defaultProvider ?? 'scenemill-demo'
    this.defaultModel = config.defaultModel ?? 'scenemill-scripted-v1'
    this.persistence = config.persistence
    this.turnCredentials = config.turnCredentials
    this.fetchImpl = config.fetchImpl ?? globalThis.fetch
  }

  async start() {
    this.#server = http.createServer((req, res) => {
      this.#handleHttp(req, res).catch((err) => {
        if (!res.headersSent) {
          res.writeHead(500, { 'Content-Type': 'application/json' })
          res.end(JSON.stringify({ error: err?.message ?? String(err) }))
        } else {
          res.end()
        }
      })
    })
    await new Promise((resolve) => this.#server.listen(this.port, this.host, resolve))
    return this.#server.address()
  }

  async drainAndClose() {
    this.#draining = true
    for (const [sessionId] of [...this.#handles]) {
      await this.#evictSession(sessionId)
    }
    await this.persistence?.flush?.().catch(() => {})
    if (this.#server) {
      await new Promise((resolve) => this.#server.close(() => resolve()))
    }
  }

  async #handleHttp(req, res) {
    const url = new URL(req.url, `http://${req.headers.host || 'localhost'}`)

    if (req.method === 'GET' && url.pathname === '/internal/v1/health') {
      res.writeHead(200, { 'Content-Type': 'application/json' })
      res.end(JSON.stringify({
        status: this.#draining ? 'DRAINING' : 'UP',
        activeTurns: this.#activeTurns,
        activeHandles: this.#handles.size,
        rssBytes: process.memoryUsage().rss,
        idleSinceMs: this.#activeTurns === 0 ? this.#idleSinceMs : null,
      }))
      return
    }

    // Internal shared-secret check (matches Java InternalSecretFilter)
    if (this.internalSecret && req.headers['x-internal-worker-secret'] !== this.internalSecret) {
      res.writeHead(401, { 'Content-Type': 'application/json' })
      res.end(JSON.stringify({ error: 'unauthorized internal worker call' }))
      return
    }

    if (req.method === 'POST' && url.pathname === '/internal/v1/turns') {
      if (this.#draining) {
        res.writeHead(503, { 'Content-Type': 'application/json' })
        res.end(JSON.stringify({ error: 'worker is draining' }))
        return
      }
      const payload = await readJsonBody(req)
      await this.#handleTurn(payload, res)
      return
    }

    const cancelMatch = url.pathname.match(/^\/internal\/v1\/sessions\/([^/]+)\/cancel$/)
    if (req.method === 'POST' && cancelMatch) {
      const sessionId = decodeURIComponent(cancelMatch[1])
      const entry = this.#handles.get(sessionId)
      if (!entry) {
        res.writeHead(404, { 'Content-Type': 'application/json' })
        res.end(JSON.stringify({ cancelled: false, reason: 'session not active on this worker' }))
        return
      }
      entry.handle.agent.cancel({ kind: 'user', reason: 'Cancelled by user via Java control plane' })
      await entry.handle.agent.whenIdle()
      await this.ctx.serial('session/flush', entry.handle.agent.session)
      res.writeHead(200, { 'Content-Type': 'application/json' })
      res.end(JSON.stringify({ cancelled: true, sessionId }))
      return
    }

    res.writeHead(404, { 'Content-Type': 'application/json' })
    res.end(JSON.stringify({ error: 'not found' }))
  }

  async #handleTurn(payload, res) {
    const rawSessionId = payload.sessionId || `sess_${randomUUID().slice(0, 12)}`
    const sessionId = SessionId(rawSessionId)
    const provider = payload.provider || this.defaultProvider
    const model = payload.model || this.defaultModel

    res.writeHead(200, {
      'Content-Type': 'application/x-ndjson; charset=utf-8',
      'Cache-Control': 'no-cache',
      Connection: 'keep-alive',
    })
    const writeFrame = (frame) => {
      if (!res.writableEnded) {
        res.write(`${JSON.stringify(frame)}\n`)
      }
    }

    this.#activeTurns += 1
    const proposals = []
    let entry

    try {
      // Bind per-turn tenant/project/lease metadata & LLM credentials in memory only
      this.persistence?.bindTurnScope?.(sessionId, {
        tenantId: payload.tenantId,
        projectId: payload.projectId,
        ownerUserId: payload.userId,
        preset: payload.preset,
        ownerGeneration: payload.ownerGeneration,
      })
      if (payload.delegatedAuth?.llmProxyUrl) {
        this.turnCredentials?.set(sessionId, {
          llmProxyUrl: payload.delegatedAuth.llmProxyUrl,
          llmToken: payload.delegatedAuth.llmToken,
        })
      }

      entry = await this.#ensureHandle(sessionId, {
        provider,
        model,
        preset: payload.preset,
        budget: payload.budget,
        delegatedAuth: payload.delegatedAuth,
      })

      // Tools are registered once per AgentHandle, but the response they report to
      // belongs to the current Turn. A live handle therefore keeps the callback
      // bound to this Turn's writer for as long as the Turn runs.
      entry.turnSink.current = (proposal) => {
        proposals.push(proposal)
        writeFrame({ type: 'approval_required', proposal })
      }

      clearTimeout(entry.evictTimer)
      entry.turnActive = true
      const agent = entry.handle.agent

      let turnEndReason = 'completed'
      const offStream = this.ctx.on('agent/assistant-stream', ({ agent: src, frame }) => {
        if (src.id !== sessionId) return
        if (frame.type === 'chunk' && frame.chunk.type === 'text-delta') {
          writeFrame({ type: 'text_delta', delta: frame.chunk.text })
        }
      })
      const offSessionEvent = this.ctx.on('session/event', (session, event) => {
        if (session.id !== sessionId) return
        if (event.type === 'turn/start') {
          writeFrame({ type: 'turn_started', sessionId, seq: event.seq })
        } else if (event.type === 'tool/call') {
          writeFrame({ type: 'tool_call', callId: event.data.callId, name: event.data.name, args: event.data.arguments })
        } else if (event.type === 'tool/result') {
          writeFrame({ type: 'tool_result', callId: event.data.callId, isError: event.data.isError })
        } else if (event.type === 'turn/end') {
          turnEndReason = event.data?.reason?.kind ?? 'completed'
        }
      })

      try {
        agent.followup({
          id: MessageId(randomUUID()),
          role: 'user',
          content: [{ type: 'text', text: payload.prompt?.text ?? '' }],
          source: { kind: 'user' },
        })
        await agent.whenIdle()
        await this.ctx.serial('session/flush', agent.session)
      } finally {
        offStream()
        offSessionEvent()
        if (entry) entry.turnSink.current = undefined
      }

      writeFrame({
        type: 'turn_ended',
        sessionId,
        reason: turnEndReason,
        lastDurableSeq: agent.session.seq - 1,
        proposals,
      })
    } catch (err) {
      writeFrame({
        type: 'turn_error',
        sessionId,
        code: err?.code ?? 'WORKER_ERROR',
        message: err?.message ?? String(err),
      })
    } finally {
      this.#activeTurns = Math.max(0, this.#activeTurns - 1)
      if (this.#activeTurns === 0) this.#idleSinceMs = Date.now()
      this.turnCredentials?.delete(sessionId)
      if (entry) {
        entry.turnActive = false
        entry.lastActiveAt = Date.now()
        this.#scheduleEviction(sessionId, entry)
      }
      res.end()
    }
  }

  async #ensureHandle(sessionId, opts) {
    const existing = this.#handles.get(sessionId)
    if (existing) return existing

    // The Turn response is bound after the handle exists; the tool closure reads
    // this holder at call time so each Turn reports to its own stream.
    const turnSink = { current: undefined }
    const setup = async (agentCtx) => {
      installAgentBudgetGuard(agentCtx, opts.budget)
      await registerScopedScenemillTools(agentCtx, {
        mcpEndpoint: opts.delegatedAuth?.mcpEndpoint,
        mcpToken: opts.delegatedAuth?.mcpToken,
        allowedDomains: opts.delegatedAuth?.allowedDomains,
        fetchImpl: this.fetchImpl,
        onProposal: (proposal) => turnSink.current?.(proposal),
      })
    }

    let handle
    const existingSnap = await this.ctx.sessionPersistence.stat(sessionId)
    if (existingSnap) {
      handle = await this.ctx.agents.resume({
        resumeSessionId: sessionId,
        agentOptions: { provider: opts.provider, model: opts.model },
        setup,
      })
    } else {
      handle = await this.ctx.agents.create({
        sessionId,
        meta: { agentPreset: opts.preset ?? 'script_copilot' },
        agentOptions: { provider: opts.provider, model: opts.model },
        setup,
      })
    }

    const entry = { handle, lastActiveAt: Date.now(), evictTimer: undefined, turnActive: false, turnSink }
    this.#handles.set(sessionId, entry)
    return entry
  }

  #scheduleEviction(sessionId, entry) {
    clearTimeout(entry.evictTimer)
    entry.evictTimer = setTimeout(() => {
      if (!entry.turnActive) {
        this.#evictSession(sessionId).catch(() => {})
      }
    }, this.idleEvictMs)
    entry.evictTimer.unref?.()
  }

  async #evictSession(sessionId) {
    const entry = this.#handles.get(sessionId)
    if (!entry) return
    clearTimeout(entry.evictTimer)
    this.#handles.delete(sessionId)
    await entry.handle.dispose()
    this.persistence?.clearTurnScope?.(sessionId)
  }
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = []
    req.on('data', (c) => chunks.push(c))
    req.on('end', () => {
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}'))
      } catch (err) {
        reject(err)
      }
    })
    req.on('error', reject)
  })
}
