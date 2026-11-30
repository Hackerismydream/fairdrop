import { appendFileSync } from 'node:fs'
import { join } from 'node:path'

export const name = 'spike-policy'
export const inject = ['tokenMeter', 'sessionProjections']

export function apply(ctx) {
  // The smoke runner discards this numeric audit with the isolated session directory.
  const audit = row => appendFileSync(join(process.env.DSH_HOME, 'spike-audit.jsonl'), JSON.stringify(row) + '\n')
  const snapshot = session => ctx.sessionProjections.snapshot(session, ['sessionStats', 'tokenUsage']).values
  ctx.on('agent/pre-step', async ({ agent }, next) => {
    const session = agent.session
    const { sessionStats, tokenUsage } = snapshot(session)
    if (!sessionStats || !tokenUsage) return { kind: 'reject' }
    const used = Object.values(tokenUsage).reduce((sum, n) => sum + n, 0)
    const projected = ctx.tokenMeter.measure(session).totalTokens
    if (sessionStats.steps >= 3 || used + projected >= 100_000) {
      return { kind: 'reject' }
    }
    return next()
  })
  ctx.on('tools/pre-execute', async (exec) => {
    if (exec.name === 'mcp__fairdrop__get_drop_status') return { kind: 'ask' }
    return { kind: 'deny', reason: 'Only the fixture lookup is available in this spike.' }
  })
  ctx.on('tools/result', (exec, result) => {
    audit({ tool: exec.name === 'mcp__fairdrop__get_drop_status' ? 'get_drop_status' : 'other', failed: result.isError })
  })
  ctx.on('session/event', (session, event) => {
    if (event.type !== 'step/end') return
    const { sessionStats, tokenUsage } = snapshot(session)
    audit({ steps: sessionStats.steps, modelMs: sessionStats.llmMs, toolMs: sessionStats.toolMs, tokenUsage })
  })
}
