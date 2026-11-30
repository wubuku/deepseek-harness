import test from 'node:test'
import assert from 'node:assert/strict'
import { startSceneMillWorker } from '../index.mjs'

function createInMemoryJavaGateway() {
  const sessions = new Map()

  const mockFetch = async (url, init = {}) => {
    const u = new URL(url)
    const body = init.body ? JSON.parse(init.body) : undefined

    if (u.pathname === '/mcp') {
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
        if (!rec) return jsonResponse(404, { error: 'not found' })
        return jsonResponse(200, { header: rec.header, lastSeq: rec.events.length - 1, revision: rec.revision })
      }
      if (sub === '/open' && init.method === 'POST') {
        if (!rec) return jsonResponse(404, { error: 'not found' })
        if (body.access === 'write') {
          rec.generation += 1
          rec.ownerWorkerId = body.workerId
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
        if (!rec) return jsonResponse(404, { error: 'not found' })
        const offset = Number(u.searchParams.get('offset') ?? 0)
        const limit = Number(u.searchParams.get('limit') ?? 10000)
        return jsonResponse(200, { events: rec.events.slice(offset, offset + limit) })
      }
      if (sub === '/events' && init.method === 'POST') {
        if (!rec) return jsonResponse(404, { error: 'not found' })
        if (body.generation !== rec.generation) {
          return jsonResponse(409, { error: 'fencing generation mismatch' })
        }
        rec.events.push(...body.events)
        rec.revision += 1
        return jsonResponse(200, { lastSeq: rec.events.length - 1, revision: rec.revision })
      }
      if (sub === '/flush' && init.method === 'POST') {
        if (!rec) return jsonResponse(404, { error: 'not found' })
        if (body.generation !== rec.generation) return jsonResponse(409, { error: 'fencing mismatch' })
        return jsonResponse(200, { ok: true })
      }
      if (sub === '/release' && init.method === 'POST') {
        return jsonResponse(200, { released: true })
      }
    }

    return jsonResponse(404, { error: `unhandled mock route: ${init.method} ${u.pathname}` })
  }

  return { sessions, mockFetch }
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

test('stripped headless DSH worker executes MCP tool call, Tier 2 proposal, and cold resume', async () => {
  const gateway = createInMemoryJavaGateway()
  const authHeaderValue = 'local-test-auth'
  const { ctx, worker, address } = await startSceneMillWorker({
    port: 0,
    host: 'localhost',
    internalSecret: authHeaderValue,
    idleEvictMs: 100,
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
          mcpToken: 'delegated-demo-value',
          allowedDomains: ['character'],
        },
      }),
    })
    assert.equal(turn1Res.status, 200)
    const frames1 = await readNdjson(turn1Res)
    if (process.env.SCENEMILL_DEBUG_FRAMES) console.error(JSON.stringify(frames1, null, 2))
    assert.ok(frames1.some((f) => f.type === 'tool_call' && f.name === 'mcp__scenemill__character_list'))
    assert.ok(frames1.some((f) => f.type === 'text_delta'))
    const end1 = frames1.find((f) => f.type === 'turn_ended')
    assert.ok(end1)
    assert.ok(gateway.sessions.get('sess-smoke-1').events.length > 0)

    await new Promise((r) => setTimeout(r, 250))
    const health = await (await fetch(`${baseUrl}/internal/v1/health`)).json()
    assert.equal(health.activeHandles, 0)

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
          mcpToken: 'delegated-demo-value',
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

    // A third Turn reuses the live AgentHandle from Turn 2. Its proposal frame must
    // go to this Turn's response, not to the response that already closed.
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
          mcpToken: 'delegated-demo-value',
          allowedDomains: ['storyboard'],
        },
      }),
    })
    assert.equal(turn3Res.status, 200)
    const frames3 = await readNdjson(turn3Res)
    if (process.env.SCENEMILL_DEBUG_FRAMES) console.error(JSON.stringify(frames3, null, 2))
    const approval3 = frames3.find((f) => f.type === 'approval_required')
    assert.ok(approval3, 'live AgentHandle must emit approval_required on the current Turn')
    const end3 = frames3.find((f) => f.type === 'turn_ended')
    assert.ok(end3)
    assert.ok(end3.lastDurableSeq >= 0, 'turn_ended must report a durable sequence')
  } finally {
    await worker.drainAndClose()
    await ctx.fiber.dispose()
  }
})
