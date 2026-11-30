/**
 * Cooperative turn-budget guard for DSH AgentLoop.
 *
 * DSH's `agent-loop` intentionally has no built-in maxSteps / maxToolCalls cap.
 * This plugin hooks `agent/pre-step` and `tools/pre-execute` per agent scope to
 * enforce hard step and tool-call ceilings, returning `{ kind: 'reject' }` so
 * the loop records a clean `turn/end { kind: 'blocked' }` instead of spinning.
 */

export const name = 'scenemill-budget-guard'

export function installAgentBudgetGuard(agentCtx, budget = {}) {
  const maxSteps = Number.isInteger(budget.maxSteps) && budget.maxSteps > 0 ? budget.maxSteps : 12
  const maxToolCalls = Number.isInteger(budget.maxToolCalls) && budget.maxToolCalls > 0 ? budget.maxToolCalls : 24

  let activeTurn = -1
  let toolCallsInTurn = 0

  const offPreStep = agentCtx.on('agent/pre-step', async (payload, next) => {
    if (payload.turn !== activeTurn) {
      activeTurn = payload.turn
      toolCallsInTurn = 0
    }
    if (payload.step > maxSteps) {
      return { kind: 'reject' }
    }
    return next()
  })

  const offPreTool = agentCtx.on('tools/pre-execute', async (exec, next) => {
    toolCallsInTurn += 1
    if (toolCallsInTurn > maxToolCalls) {
      return {
        kind: 'deny',
        reason: `Turn tool-call budget exceeded (${maxToolCalls}). Summarize current findings for the user.`,
        info: { name: 'BudgetExceededError', code: 'BUDGET_EXCEEDED' },
      }
    }
    return next()
  })

  return () => {
    offPreStep()
    offPreTool()
  }
}

export function apply(ctx, config = {}) {
  const defaultMaxSteps = config.defaultMaxSteps ?? 12
  ctx.on('agent/pre-step', async (payload, next) => {
    if (payload.step > defaultMaxSteps * 2) {
      return { kind: 'reject' }
    }
    return next()
  })
}
