import test from 'node:test'
import assert from 'node:assert/strict'
import { startSceneMillWorker } from '../index.mjs'

function createInMemoryJavaGateway(options = {}) {
  const leaseTtlMs = options.leaseTtlMs ?? 30_000
  const sessions = new Map()
  const mcpAuthTokensSeen = []
  let renewCalls = 0
  let releaseFailureStatus = undefined

  const mockFetch = async (url, init = {}) => {
    const u = new URL(url)
    const body = init.body ? JSON.parse(init.body) : undefined

    // Mock SceneMill Internal LLM Proxy (/internal/agent/llm/v1/chat/completions)
    if (u.pathname === '/internal/agent/llm/v1/chat/completions') {
      const auth = init.headers?.Authorization || ''
      if (!auth.startsWith('Bearer ')) {
        return jsonResponse(401, { error: 'missing delegated token' })
      }
      if (body?.model === 'force-502-model') {
        return jsonResponse(502, { error: 'upstream provider unavailable' })
      }
      const sse = [
        `data: ${JSON.stringify({ choices: [{ delta: { content: '代理流式响应：' } }] })}\n\n`,
        `data: ${JSON.stringify({ choices: [{ delta: { content: '已通过鉴权。' } }] })}\n\n`,
        'data: [DONE]\n\n',
      ].join('')
      return new Response(sse, {
        status: 200,
        headers: { 'Content-Type': 'text/event-stream' },
      })
    }

    // Mock SceneMill Stateless /mcp endpoint
    if (u.pathname === '/mcp') {
      if (init.headers?.Authorization) {
        mcpAuthTokensSeen.push(init.headers.Authorization)
      }
      if (body.method === 'tools/list') {
        return jsonResponse(200, {
          jsonrpc: '2.0',
          id: body.id,
          result: {
            tools: [
              {
                name: 'character_list',
                description: 'List characters and reference image coverage for a SceneMill project',
                inputSchema: {
                  type: 'object',
                  properties: { projectId: { type: 'string' } },
                },
                annotations: { readOnlyHint: true },
              },
            ],
          },
        })
      }
      if (body.method === 'tools/call' && body.params?.name === 'character_list') {
        return jsonResponse(200, {
          jsonrpc: '2.0',
          id: body.id,
          result: {
            projectId: body.params.arguments?.projectId ?? 'proj-demo-001',
            characters: [
              { id: 'char-01', name: '林小婉', hasReferenceImage: true },
              { id: 'char-02', name: '陈默', hasReferenceImage: false },
            ],
          },
        })
      }
      return jsonResponse(400, { jsonrpc: '2.0', id: body.id, error: { code: -32601, message: 'unknown method' } })
    }

    // Mock Java AgentPersistenceGateway (/internal/v1/persistence/...)
    if (u.pathname === '/internal/v1/persistence/sessions' && init.method === 'POST') {
      if (sessions.has(body.sessionId)) return jsonResponse(409, { error: 'already exists' })
      const rec = {
        tenantId: init.headers['X-Tenant-Id'],
        projectId: body.projectId,
        ownerUserId: body.ownerUserId,
        preset: body.preset,
        header: body.header,
        events: [],
        generation: 1,
        revision: 0,
        ownerWorkerId: body.workerId,
        leaseExpiresAt: Date.now() + leaseTtlMs,
      }
      sessions.set(body.sessionId, rec)
      return jsonResponse(200, { generation: rec.generation, lastSeq: -1 })
    }

    const sessionMatch = u.pathname.match(/^\/internal\/v1\/persistence\/sessions\/([^/]+)(\/.*)?$/)
    if (sessionMatch) {
      const id = decodeURIComponent(sessionMatch[1])
      const sub = sessionMatch[2] || ''
      const rec = sessions.get(id)

      if (sub === '' && init.method === 'GET') {
        if (!rec || rec.tenantId !== init.headers['X-Tenant-Id']) return jsonResponse(404, { error: 'not found' })
        return jsonResponse(200, { header: rec.header, lastSeq: rec.events.length - 1, revision: rec.revision })
      }
      if (sub === '/open' && init.method === 'POST') {
        if (!rec || rec.tenantId !== init.headers['X-Tenant-Id']) return jsonResponse(404, { error: 'not found' })
        if (body.access === 'write') {
          rec.generation += 1
          rec.ownerWorkerId = body.workerId
          rec.leaseExpiresAt = Date.now() + leaseTtlMs
        }
        return jsonResponse(200, {
          header: rec.header,
          lastSeq: rec.events.length - 1,
          generation: rec.generation,
          projectId: rec.projectId,
          ownerUserId: rec.ownerUserId,
          preset: rec.preset,
        })
      }
      if (sub === '/events' && init.method === 'GET') {
        if (!rec || rec.tenantId !== init.headers['X-Tenant-Id']) return jsonResponse(404, { error: 'not found' })
        const offset = Number(u.searchParams.get('offset') ?? 0)
        const limit = Number(u.searchParams.get('limit') ?? 10000)
        return jsonResponse(200, { events: rec.events.slice(offset, offset + limit) })
      }
      if (sub === '/events' && init.method === 'POST') {
        if (!rec) return jsonResponse(404, { error: 'not found' })
        if (body.generation !== rec.generation || Date.now() > rec.leaseExpiresAt) {
          return jsonResponse(409, { error: 'fencing generation mismatch or lease expired' })
        }
        rec.leaseExpiresAt = Date.now() + leaseTtlMs
        rec.events.push(...body.events)
        rec.revision += 1
        return jsonResponse(200, { lastSeq: rec.events.length - 1, revision: rec.revision })
      }
      if (sub === '/renew' && init.method === 'POST') {
        if (!rec) return jsonResponse(404, { error: 'not found' })
        if (body.generation !== rec.generation || Date.now() > rec.leaseExpiresAt) {
          return jsonResponse(409, { error: 'fencing mismatch or lease expired' })
        }
        renewCalls += 1
        rec.leaseExpiresAt = Date.now() + leaseTtlMs
        return jsonResponse(200, {
          renewed: true,
          generation: rec.generation,
          cancelRequested: Boolean(rec.cancelRequested),
        })
      }
      if (sub === '/flush' && init.method === 'POST') {
        if (!rec) return jsonResponse(404, { error: 'not found' })
        if (body.generation !== rec.generation || Date.now() > rec.leaseExpiresAt) {
          return jsonResponse(409, { error: 'fencing mismatch or lease expired' })
        }
        return jsonResponse(200, { ok: true })
      }
      if (sub === '/release' && init.method === 'POST') {
        if (releaseFailureStatus !== undefined) {
          return jsonResponse(releaseFailureStatus, { error: 'release rejected' })
        }
        if (rec && body.generation === rec.generation) {
          rec.leaseExpiresAt = 0
        }
        return jsonResponse(200, { released: true })
      }
    }

    if (u.pathname === '/internal/v1/persistence/proposals' && init.method === 'POST') {
      const delegated = init.headers?.['X-Delegated-Token']
      if (!delegated) return jsonResponse(401, { error: 'missing delegated token' })
      return jsonResponse(200, {
        proposalId: `prop_db_${Date.now().toString(36)}`,
        estimatedCredits: 40,
        status: 'PENDING',
      })
    }

    return jsonResponse(404, { error: `unhandled mock route: ${init.method} ${u.pathname}` })
  }

  return {
    sessions,
    mockFetch,
    mcpAuthTokensSeen,
    getRenewCalls: () => renewCalls,
    failNextRelease: (status) => { releaseFailureStatus = status },
    markCancelRequested: (sessionId) => {
      const rec = sessions.get(sessionId)
      if (rec) rec.cancelRequested = true
    },
    stealLease: (sessionId) => {
      const rec = sessions.get(sessionId)
      if (rec) rec.generation += 1
    },
  }
}

function jsonResponse(status, data) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

async function readNdjson(response) {
  const text = await response.text()
  return text.trim().split('\n').filter(Boolean).map((line) => JSON.parse(line))
}

test('stripped headless DSH worker executes MCP tool call, Tier 2 proposal, cold resume, and fresh token on live handle', async () => {
  const gateway = createInMemoryJavaGateway()
  const authHeaderValue = 'local-test-auth'
  const { ctx, worker, address } = await startSceneMillWorker({
    port: 0,
    host: 'localhost',
    internalSecret: authHeaderValue,
    idleEvictMs: 120,
    persistenceBaseUrl: 'http://mock-java.local/internal/v1/persistence',
    fetchImpl: gateway.mockFetch,
  })

  const baseUrl = `http://localhost:${address.port}`
  try {
    const turn1Res = await fetch(`${baseUrl}/internal/v1/turns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Internal-Worker-Secret': authHeaderValue },
      body: JSON.stringify({
        tenantId: 'tenant-1',
        userId: 'user-1',
        projectId: 'proj-demo-001',
        sessionId: 'sess-smoke-1',
        preset: 'script_copilot',
        prompt: { text: '请帮我检查当前项目的角色参考图缺失情况' },
        delegatedAuth: {
          mcpEndpoint: 'http://mock-java.local/mcp',
          mcpToken: 'delegated-token-turn-1',
          allowedDomains: ['character'],
        },
      }),
    })
    assert.equal(turn1Res.status, 200)
    const frames1 = await readNdjson(turn1Res)
    assert.ok(frames1.some((f) => f.type === 'tool_call' && f.name === 'mcp__scenemill__character_list'))
    assert.ok(frames1.some((f) => f.type === 'text_delta'))
    const end1 = frames1.find((f) => f.type === 'turn_ended')
    assert.ok(end1 && end1.lastDurableSeq >= 0)
    assert.ok(gateway.sessions.get('sess-smoke-1').events.length > 0)

    // Live handle reuse MUST send Turn 2's fresh delegated MCP token, not stale Turn 1 token
    const turn1bRes = await fetch(`${baseUrl}/internal/v1/turns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Internal-Worker-Secret': authHeaderValue },
      body: JSON.stringify({
        tenantId: 'tenant-1',
        userId: 'user-1',
        projectId: 'proj-demo-001',
        sessionId: 'sess-smoke-1',
        preset: 'script_copilot',
        prompt: { text: '再次检查角色参考图' },
        delegatedAuth: {
          mcpEndpoint: 'http://mock-java.local/mcp',
          mcpToken: 'delegated-token-turn-1b',
          allowedDomains: ['character'],
        },
      }),
    })
    assert.equal(turn1bRes.status, 200)
    await readNdjson(turn1bRes)
    assert.ok(
      gateway.mcpAuthTokensSeen.includes('Bearer delegated-token-turn-1b'),
      'live handle reuse must forward the current Turn delegated MCP token',
    )

    // Wait for idle eviction (scale-to-zero in-process memory release)
    await new Promise((r) => setTimeout(r, 250))
    const health = await (await fetch(`${baseUrl}/internal/v1/health`)).json()
    assert.equal(health.activeHandles, 0)

    // Cold resume + Tier 2 video generation proposal
    const turn2Res = await fetch(`${baseUrl}/internal/v1/turns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Internal-Worker-Secret': authHeaderValue },
      body: JSON.stringify({
        tenantId: 'tenant-1',
        userId: 'user-1',
        projectId: 'proj-demo-001',
        sessionId: 'sess-smoke-1',
        preset: 'storyboard_director',
        prompt: { text: '帮我生成视频，镜头 panel-ep03-s01' },
        delegatedAuth: {
          mcpEndpoint: 'http://mock-java.local/mcp',
          mcpToken: 'delegated-token-turn-2',
          allowedDomains: ['storyboard'],
        },
      }),
    })
    assert.equal(turn2Res.status, 200)
    const frames2 = await readNdjson(turn2Res)
    const approval = frames2.find((f) => f.type === 'approval_required')
    assert.ok(approval, 'expected approval_required proposal frame')
    assert.equal(approval.proposal.status, 'AWAITING_HUMAN_CONFIRMATION')
    assert.equal(gateway.sessions.get('sess-smoke-1').generation, 2, 'cold resume should advance fencing generation')

    // Third Turn reuses live handle from Turn 2
    const turn3Res = await fetch(`${baseUrl}/internal/v1/turns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Internal-Worker-Secret': authHeaderValue },
      body: JSON.stringify({
        tenantId: 'tenant-1',
        userId: 'user-1',
        projectId: 'proj-demo-001',
        sessionId: 'sess-smoke-1',
        preset: 'storyboard_director',
        prompt: { text: '帮我生成视频，镜头 panel-ep03-s02' },
        delegatedAuth: {
          mcpEndpoint: 'http://mock-java.local/mcp',
          mcpToken: 'delegated-token-turn-3',
          allowedDomains: ['storyboard'],
        },
      }),
    })
    assert.equal(turn3Res.status, 200)
    const frames3 = await readNdjson(turn3Res)
    assert.ok(frames3.find((f) => f.type === 'approval_required'))
    const end3 = frames3.find((f) => f.type === 'turn_ended')
    assert.ok(end3 && end3.lastDurableSeq >= 0)
  } finally {
    await worker.drainAndClose()
    await ctx.fiber.dispose()
  }
})

test('lease renewal heartbeat keeps long-running Turn alive past lease TTL', async () => {
  const gateway = createInMemoryJavaGateway({ leaseTtlMs: 90 })
  const auth = 'local-test-auth'
  const { ctx, worker, address } = await startSceneMillWorker({
    port: 0,
    host: 'localhost',
    internalSecret: auth,
    idleEvictMs: 500,
    leaseRenewIntervalMs: 30,
    persistenceBaseUrl: 'http://mock-java.local/internal/v1/persistence',
    fetchImpl: gateway.mockFetch,
  })

  const baseUrl = `http://localhost:${address.port}`
  try {
    const res = await fetch(`${baseUrl}/internal/v1/turns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Internal-Worker-Secret': auth },
      body: JSON.stringify({
        tenantId: 'tenant-1',
        userId: 'user-1',
        projectId: 'proj-1',
        sessionId: 'sess-renew-1',
        prompt: { text: '[delay:220] 慢速推理测试' },
        delegatedAuth: { mcpEndpoint: 'http://mock-java.local/mcp', mcpToken: 'tok', allowedDomains: ['character'] },
      }),
    })
    assert.equal(res.status, 200)
    const frames = await readNdjson(res)
    assert.ok(frames.some((f) => f.type === 'turn_ended' && f.reason === 'completed'))
    assert.ok(gateway.getRenewCalls() >= 2, `expected >= 2 lease renewals, got ${gateway.getRenewCalls()}`)
  } finally {
    await worker.drainAndClose()
    await ctx.fiber.dispose()
  }
})

test('drainAndClose completes when a handle already lost its lease', async () => {
  const gateway = createInMemoryJavaGateway()
  const auth = 'local-test-auth'
  const { ctx, worker, address } = await startSceneMillWorker({
    port: 0,
    host: 'localhost',
    internalSecret: auth,
    idleEvictMs: 10_000,
    persistenceBaseUrl: 'http://mock-java.local/internal/v1/persistence',
    fetchImpl: gateway.mockFetch,
  })

  const baseUrl = `http://localhost:${address.port}`
  const res = await fetch(`${baseUrl}/internal/v1/turns`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-Internal-Worker-Secret': auth },
    body: JSON.stringify({
      tenantId: 'tenant-1',
      userId: 'user-1',
      projectId: 'proj-1',
      sessionId: 'sess-drain-1',
      prompt: { text: '普通指令' },
      delegatedAuth: { mcpEndpoint: 'http://mock-java.local/mcp', mcpToken: 'tok', allowedDomains: ['character'] },
    }),
  })
  assert.equal(res.status, 200)
  await readNdjson(res)

  // Make the control plane reject this Worker's release, as it would once the
  // lease had been taken over or the gateway had already fenced this generation.
  gateway.failNextRelease(500)

  // Shutdown must still finish and stop accepting requests instead of hanging on
  // the failed release, which would keep the process alive after scale-in.
  let hangTimer
  const closed = await Promise.race([
    worker.drainAndClose().then(() => 'closed'),
    new Promise((resolve) => { hangTimer = setTimeout(() => resolve('hung'), 2000) }),
  ]).finally(() => clearTimeout(hangTimer))
  assert.equal(closed, 'closed', 'drainAndClose must not hang on a lost lease')
  await ctx.fiber.dispose()
})

test('maxWallClockMs aborts slow Turn cleanly and flushes durable events', async () => {
  const gateway = createInMemoryJavaGateway()
  const auth = 'local-test-auth'
  const { ctx, worker, address } = await startSceneMillWorker({
    port: 0,
    host: 'localhost',
    internalSecret: auth,
    idleEvictMs: 100,
    persistenceBaseUrl: 'http://mock-java.local/internal/v1/persistence',
    fetchImpl: gateway.mockFetch,
  })

  const baseUrl = `http://localhost:${address.port}`
  try {
    const start = Date.now()
    const res = await fetch(`${baseUrl}/internal/v1/turns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Internal-Worker-Secret': auth },
      body: JSON.stringify({
        tenantId: 'tenant-1',
        userId: 'user-1',
        projectId: 'proj-1',
        sessionId: 'sess-wallclock-1',
        prompt: { text: '[delay:3000] 超时测试' },
        budget: { maxSteps: 12, maxToolCalls: 24, maxWallClockMs: 80 },
        delegatedAuth: { mcpEndpoint: 'http://mock-java.local/mcp', mcpToken: 'tok', allowedDomains: ['character'] },
      }),
    })
    const frames = await readNdjson(res)
    const elapsed = Date.now() - start
    assert.ok(elapsed < 1500, `expected wall-clock cancel well under 1500ms, took ${elapsed}ms`)
    const end = frames.find((f) => f.type === 'turn_ended')
    assert.equal(end?.reason, 'wall_clock_timeout')
    assert.ok(gateway.sessions.get('sess-wallclock-1').events.length > 0)
  } finally {
    await worker.drainAndClose()
    await ctx.fiber.dispose()
  }
})

test('POST /cancel aborts in-flight Turn, flushes session, and evicts handle when idle', async () => {
  const gateway = createInMemoryJavaGateway()
  const auth = 'local-test-auth'
  const { ctx, worker, address } = await startSceneMillWorker({
    port: 0,
    host: 'localhost',
    internalSecret: auth,
    idleEvictMs: 100,
    persistenceBaseUrl: 'http://mock-java.local/internal/v1/persistence',
    fetchImpl: gateway.mockFetch,
  })

  const baseUrl = `http://localhost:${address.port}`
  try {
    const turnPromise = fetch(`${baseUrl}/internal/v1/turns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Internal-Worker-Secret': auth },
      body: JSON.stringify({
        tenantId: 'tenant-1',
        userId: 'user-1',
        projectId: 'proj-1',
        sessionId: 'sess-cancel-1',
        prompt: { text: '[delay:3000] 可取消的长任务' },
        delegatedAuth: { mcpEndpoint: 'http://mock-java.local/mcp', mcpToken: 'tok', allowedDomains: ['character'] },
      }),
    })

    await new Promise((r) => setTimeout(r, 80))
    const cancelRes = await fetch(`${baseUrl}/internal/v1/sessions/sess-cancel-1/cancel`, {
      method: 'POST',
      headers: { 'X-Internal-Worker-Secret': auth },
    })
    assert.equal(cancelRes.status, 200)
    const cancelBody = await cancelRes.json()
    assert.equal(cancelBody.cancelled, true)

    const turnRes = await turnPromise
    const frames = await readNdjson(turnRes)
    assert.ok(frames.some((f) => f.type === 'turn_ended'))
    assert.ok(gateway.sessions.get('sess-cancel-1').events.length > 0)

    await new Promise((r) => setTimeout(r, 220))
    const health = await (await fetch(`${baseUrl}/internal/v1/health`)).json()
    assert.equal(health.activeHandles, 0)
  } finally {
    await worker.drainAndClose()
    await ctx.fiber.dispose()
  }
})

test('fail-closed tenant isolation, concurrent Turn 409 SESSION_BUSY, and LLM proxy adapter', async () => {
  const gateway = createInMemoryJavaGateway()
  const auth = 'local-test-auth'
  const { ctx, worker, address, persistence } = await startSceneMillWorker({
    port: 0,
    host: 'localhost',
    internalSecret: auth,
    idleEvictMs: 500,
    persistenceBaseUrl: 'http://mock-java.local/internal/v1/persistence',
    fetchImpl: gateway.mockFetch,
  })

  const baseUrl = `http://localhost:${address.port}`
  try {
    // 1. Fail-closed persistence when no tenant scope is bound
    await assert.rejects(() => persistence.stat('unbound-session'), /fail-closed/)
    await assert.rejects(() => persistence.list(), /fail-closed/)

    // 2. Concurrent Turn on same session returns 409 SESSION_BUSY
    const firstTurn = fetch(`${baseUrl}/internal/v1/turns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Internal-Worker-Secret': auth },
      body: JSON.stringify({
        tenantId: 'tenant-A',
        userId: 'user-1',
        projectId: 'proj-1',
        sessionId: 'sess-concurrent-1',
        prompt: { text: '[delay:250] 第一个请求' },
        delegatedAuth: { mcpEndpoint: 'http://mock-java.local/mcp', mcpToken: 'tok', allowedDomains: ['character'] },
      }),
    })
    await new Promise((r) => setTimeout(r, 50))
    const secondTurn = await fetch(`${baseUrl}/internal/v1/turns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Internal-Worker-Secret': auth },
      body: JSON.stringify({
        tenantId: 'tenant-A',
        userId: 'user-1',
        projectId: 'proj-1',
        sessionId: 'sess-concurrent-1',
        prompt: { text: '并发冲突请求' },
        delegatedAuth: { mcpEndpoint: 'http://mock-java.local/mcp', mcpToken: 'tok', allowedDomains: ['character'] },
      }),
    })
    assert.equal(secondTurn.status, 409)
    const conflictBody = await secondTurn.json()
    assert.equal(conflictBody.code, 'SESSION_BUSY')
    await readNdjson(await firstTurn)

    // 3. Cross-tenant Turn on cached live handle returns 403 TENANT_MISMATCH
    const crossTenant = await fetch(`${baseUrl}/internal/v1/turns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Internal-Worker-Secret': auth },
      body: JSON.stringify({
        tenantId: 'tenant-B',
        userId: 'user-2',
        projectId: 'proj-1',
        sessionId: 'sess-concurrent-1',
        prompt: { text: '跨租户越权尝试' },
        delegatedAuth: { mcpEndpoint: 'http://mock-java.local/mcp', mcpToken: 'tok', allowedDomains: ['character'] },
      }),
    })
    assert.equal(crossTenant.status, 403)
    const mismatchBody = await crossTenant.json()
    assert.equal(mismatchBody.code, 'TENANT_MISMATCH')

    // 4. OpenAiCompatibleProxyLlmAdapter (scenemill-proxy) streams SSE via internal LLM proxy
    const proxyRes = await fetch(`${baseUrl}/internal/v1/turns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Internal-Worker-Secret': auth },
      body: JSON.stringify({
        tenantId: 'tenant-A',
        userId: 'user-1',
        projectId: 'proj-1',
        sessionId: 'sess-proxy-1',
        provider: 'scenemill-proxy',
        model: 'deepseek-chat',
        prompt: { text: '测试代理路径' },
        delegatedAuth: {
          mcpEndpoint: 'http://mock-java.local/mcp',
          mcpToken: 'tok',
          allowedDomains: ['character'],
          llmProxyUrl: 'http://mock-java.local/internal/agent/llm',
          llmToken: 'delegated-llm-token',
        },
      }),
    })
    assert.equal(proxyRes.status, 200)
    const proxyFrames = await readNdjson(proxyRes)
    const combinedText = proxyFrames.filter((f) => f.type === 'text_delta').map((f) => f.delta).join('')
    assert.ok(combinedText.includes('代理流式响应'), `expected proxied SSE text, got: ${combinedText}`)
  } finally {
    await worker.drainAndClose()
    await ctx.fiber.dispose()
  }
})

test('heartbeat lease loss, cooperative remote cancel, graceful drain, 413 body limit, and preset switch scope preservation', async () => {
  const gateway = createInMemoryJavaGateway({ leaseTtlMs: 5_000 })
  const auth = 'local-test-auth'
  const { ctx, worker, address } = await startSceneMillWorker({
    port: 0,
    host: 'localhost',
    internalSecret: auth,
    idleEvictMs: 10_000,
    leaseRenewIntervalMs: 30,
    maxBodyBytes: 2048,
    gracefulShutdownMs: 2000,
    persistenceBaseUrl: 'http://mock-java.local/internal/v1/persistence',
    fetchImpl: gateway.mockFetch,
  })

  const baseUrl = `http://localhost:${address.port}`
  try {
    // 1. Oversized request body returns 413 PAYLOAD_TOO_LARGE
    const hugeRes = await fetch(`${baseUrl}/internal/v1/turns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Internal-Worker-Secret': auth },
      body: JSON.stringify({ tenantId: 't-1', prompt: { text: 'x'.repeat(3000) } }),
    })
    assert.equal(hugeRes.status, 413)

    // 2. Lease stolen mid-turn triggers immediate self-abort with LEASE_LOST
    const stolenPromise = fetch(`${baseUrl}/internal/v1/turns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Internal-Worker-Secret': auth },
      body: JSON.stringify({
        tenantId: 'tenant-1',
        userId: 'user-1',
        projectId: 'proj-1',
        sessionId: 'sess-stolen-1',
        prompt: { text: '[delay:2000] 租约被抢占测试' },
        delegatedAuth: { mcpEndpoint: 'http://mock-java.local/mcp', mcpToken: 'tok', allowedDomains: ['character'] },
      }),
    })
    await new Promise((r) => setTimeout(r, 50))
    gateway.stealLease('sess-stolen-1')
    const stolenFrames = await readNdjson(await stolenPromise)
    assert.ok(stolenFrames.some((f) => f.type === 'turn_error' && f.code === 'LEASE_LOST'))

    // 3. Cooperative cancel flag returned by /renew aborts turn cleanly with cancelled_remotely
    const cancelPromise = fetch(`${baseUrl}/internal/v1/turns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Internal-Worker-Secret': auth },
      body: JSON.stringify({
        tenantId: 'tenant-1',
        userId: 'user-1',
        projectId: 'proj-1',
        sessionId: 'sess-remotecancel-1',
        prompt: { text: '[delay:2000] 远端协作取消测试' },
        delegatedAuth: { mcpEndpoint: 'http://mock-java.local/mcp', mcpToken: 'tok', allowedDomains: ['character'] },
      }),
    })
    await new Promise((r) => setTimeout(r, 50))
    gateway.markCancelRequested('sess-remotecancel-1')
    const cancelFrames = await readNdjson(await cancelPromise)
    assert.ok(cancelFrames.some((f) => f.type === 'turn_ended' && f.reason === 'cancelled_remotely'))

    // 4. Preset switch preserves projectId & ownerUserId on rebind
    const presetTurn1 = await fetch(`${baseUrl}/internal/v1/turns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Internal-Worker-Secret': auth },
      body: JSON.stringify({
        tenantId: 'tenant-1',
        userId: 'user-42',
        projectId: 'proj-42',
        sessionId: 'sess-preset-1',
        preset: 'script_copilot',
        prompt: { text: '初始会话' },
        delegatedAuth: { mcpEndpoint: 'http://mock-java.local/mcp', mcpToken: 'tok', allowedDomains: ['character'] },
      }),
    })
    await readNdjson(presetTurn1)
    const presetTurn2 = await fetch(`${baseUrl}/internal/v1/turns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Internal-Worker-Secret': auth },
      body: JSON.stringify({
        tenantId: 'tenant-1',
        userId: 'user-42',
        projectId: 'proj-42',
        sessionId: 'sess-preset-1',
        preset: 'storyboard_director',
        prompt: { text: '切换预设继续' },
        delegatedAuth: { mcpEndpoint: 'http://mock-java.local/mcp', mcpToken: 'tok', allowedDomains: ['storyboard'] },
      }),
    })
    assert.equal(presetTurn2.status, 200)
    await readNdjson(presetTurn2)
    assert.equal(gateway.sessions.get('sess-preset-1').projectId, 'proj-42')
    assert.equal(gateway.sessions.get('sess-preset-1').ownerUserId, 'user-42')

    // 5. Prometheus /internal/v1/metrics endpoint exposes worker gauges
    const metricsRes = await fetch(`${baseUrl}/internal/v1/metrics`)
    assert.equal(metricsRes.status, 200)
    const metricsText = await metricsRes.text()
    assert.ok(metricsText.includes('scenemill_worker_rss_bytes'))
  } finally {
    await worker.drainAndClose()
    await ctx.fiber.dispose()
  }
})
