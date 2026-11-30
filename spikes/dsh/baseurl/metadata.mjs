import { appendFileSync } from 'node:fs'
import { join } from 'node:path'

export const inject = ['deepseekLlmApiExtensions']
export function apply(ctx) {
  const positions = new Map()
  ctx.on('agent/request', ({ agent, turn, step }, next) => {
    positions.set(agent.session.id, { turn, step })
    return next()
  })
  ctx.deepseekLlmApiExtensions.register('fairdrop_position', {
    prepare({ sessionId, purpose }) {
      const position = !purpose && positions.get(sessionId)
      if (position) return { value: position }
    }
  })
  ctx.on('session/event', (session, event) => {
    if (event.type === 'turn/end') {
      positions.delete(session.id)
      appendFileSync(join(process.env.DSH_HOME, 'turn.jsonl'), JSON.stringify(event.data.reason) + '\n')
    }
  })
}
