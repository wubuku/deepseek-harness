/**
 * Per-Agent Scoped SceneMill Tool Bridge.
 *
 * - Tier 1 tools: call SceneMill's Stateless Streamable HTTP MCP Server (`/mcp`)
 *   using the short-lived, per-turn delegated token minted by Java Spring Boot.
 *   Every call passes through SceneMill's ScenemillPrincipal + @ProjectScoped + PG FORCE RLS.
 * - Tier 2 tools (`propose_video_generation`): NEVER trigger costly Provider create directly.
 *   Instead, emit a structured Action Proposal and call `exec.concludeTurn()` so the turn
 *   ends cleanly with zero hanging approval Promises (scale-to-zero friendly).
 */

import { randomUUID } from 'node:crypto'

/**
 * Register per-agent SceneMill tools inside `ctx.agents.create/resume`'s `setup(agentCtx)` hook.
 * Credentials live ONLY in this closure and are NEVER logged to SessionEvent.
 */
export async function registerScopedScenemillTools(agentCtx, options) {
  const {
    mcpEndpoint,
    mcpToken,
    allowedDomains = ['script', 'character', 'storyboard'],
    fetchImpl = globalThis.fetch,
    onProposal,
  } = options

  // 1. Discover permitted tools from SceneMill's Stateless /mcp endpoint (JSON-RPC 2.0)
  const discoveredTools = await discoverMcpTools(mcpEndpoint, mcpToken, allowedDomains, fetchImpl)
  const disposers = []

  for (const rawTool of discoveredTools) {
    const publicName = `mcp__scenemill__${rawTool.name}`
    const dispose = agentCtx.tools.register({
      name: publicName,
      description: rawTool.description || `SceneMill MCP tool: ${rawTool.name}`,
      parameters: rawTool.inputSchema || { type: 'object', properties: {} },
      output: {
        schema: { type: 'object' },
        render(_args, value) {
          return [{ type: 'text', text: JSON.stringify(value) }]
        },
      },
      isConcurrencySafe() {
        return rawTool.annotations?.readOnlyHint === true
      },
      async execute(args, exec) {
        return callMcpTool(mcpEndpoint, mcpToken, rawTool.name, args, exec.signal, fetchImpl)
      },
    })
    disposers.push(dispose)
  }

  // 2. Always register Tier 2 proposal tool for costly video generation
  //    Enforces SceneMill Redline #4: "一次用户确认最多一次 Provider create"
  const disposeProposal = agentCtx.tools.register({
    name: 'propose_video_generation',
    description:
      'Create a structured video generation proposal for explicit human confirmation. ' +
      'NEVER submits to the video provider directly; concludes the current turn so the UI can show a Confirm button.',
    parameters: {
      type: 'object',
      required: ['storyboardPanelId', 'publicModelId', 'durationSeconds', 'visualPrompt'],
      properties: {
        storyboardPanelId: { type: 'string' },
        publicModelId: { type: 'string' },
        durationSeconds: { type: 'integer', minimum: 1, maximum: 15 },
        visualPrompt: { type: 'string' },
        estimatedCredits: { type: 'integer', minimum: 0 },
      },
    },
    output: {
      schema: {
        type: 'object',
        required: ['proposalId', 'status', 'storyboardPanelId', 'publicModelId'],
        properties: {
          proposalId: { type: 'string' },
          status: { type: 'string' },
          storyboardPanelId: { type: 'string' },
          publicModelId: { type: 'string' },
        },
      },
      render(_args, value) {
        return [{
          type: 'text',
          text: `已生成视频提交确认提案（proposalId=${value.proposalId}），等待用户在界面确认后执行。`,
        }]
      },
    },
    async execute(args, exec) {
      const proposal = {
        proposalId: `prop_${randomUUID().slice(0, 10)}`,
        status: 'AWAITING_HUMAN_CONFIRMATION',
        action: 'video_submit',
        storyboardPanelId: args.storyboardPanelId,
        publicModelId: args.publicModelId,
        durationSeconds: args.durationSeconds,
        visualPrompt: args.visualPrompt,
        estimatedCredits: args.estimatedCredits ?? 35,
      }
      onProposal?.(proposal)
      // Native DSH capability: cleanly end the turn after committing this tool result,
      // avoiding any in-memory hanging Promise so the worker can drain or scale to zero.
      exec.concludeTurn()
      return proposal
    },
  })
  disposers.push(disposeProposal)

  return () => {
    for (const d of disposers) d()
  }
}

async function discoverMcpTools(mcpEndpoint, mcpToken, allowedDomains, fetchImpl) {
  if (!mcpEndpoint) return []
  const res = await fetchImpl(mcpEndpoint, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'application/json',
      Authorization: `Bearer ${mcpToken}`,
      'X-SceneMill-Allowed-Domains': allowedDomains.join(','),
    },
    body: JSON.stringify({
      jsonrpc: '2.0',
      id: `list_${randomUUID().slice(0, 8)}`,
      method: 'tools/list',
      params: {},
    }),
  })
  if (!res.ok) {
    throw new Error(`MCP tools/list failed (${res.status}): ${await res.text()}`)
  }
  const body = await res.json()
  if (body.error) {
    throw new Error(`MCP tools/list JSON-RPC error: ${body.error.message}`)
  }
  return body.result?.tools ?? []
}

async function callMcpTool(mcpEndpoint, mcpToken, toolName, args, signal, fetchImpl) {
  const res = await fetchImpl(mcpEndpoint, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'application/json',
      Authorization: `Bearer ${mcpToken}`,
    },
    body: JSON.stringify({
      jsonrpc: '2.0',
      id: `call_${randomUUID().slice(0, 8)}`,
      method: 'tools/call',
      params: { name: toolName, arguments: args ?? {} },
    }),
    signal,
  })
  if (!res.ok) {
    throw new Error(`MCP tools/call ${toolName} failed (${res.status}): ${await res.text()}`)
  }
  const body = await res.json()
  if (body.error) {
    throw new Error(`MCP tools/call ${toolName} error: ${body.error.message}`)
  }
  return body.result ?? { ok: true }
}
