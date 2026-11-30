import assert from 'node:assert/strict'
import test from 'node:test'
import { apply } from './policy.mjs'

test('step admission uses the requesting session across turns and includes cached tokens', async () => {
  const handlers = new Map()
  const ctx = {
    on: (name, handler) => handlers.set(name, handler),
    sessionProjections: { snapshot: session => ({ values: session }) },
    tokenMeter: { measure: () => ({ totalTokens: 1_000 }) },
  }
  apply(ctx)
  const admit = session => handlers.get('agent/pre-step')({ agent: { session } }, async () => ({ kind: 'enter' }))
  const history = {
    sessionStats: { steps: 2 },
    tokenUsage: { uncachedInputTokens: 50_000, cacheReadTokens: 40_000, cacheWriteTokens: 0, outputTokens: 9_000 },
  }
  assert.equal((await admit(history)).kind, 'reject')
  const other = { ...history, tokenUsage: { ...history.tokenUsage, cacheReadTokens: 0 } }
  assert.equal((await admit(other)).kind, 'enter')
  assert.equal((await admit({ ...other, sessionStats: { steps: 3 } })).kind, 'reject')
  assert.equal((await admit({ sessionStats: { steps: 0 } })).kind, 'reject')
})
