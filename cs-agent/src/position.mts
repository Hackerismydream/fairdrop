import type { Context } from '@deepseek-ai/cordis';
import type {} from '@deepseek-ai/dsh-agent';
import type {} from '@deepseek-ai/dsh-deepseek-llm-api-extensions';
import { setting } from './db.mjs';

declare module '@deepseek-ai/dsh-deepseek-llm-api-extensions/types' {
    interface DeepSeekLlmApiExtensionMap {
        fairdrop_position: { turn: number; step: number; promptVersion: string };
    }
}
export const inject = ['deepseekLlmApiExtensions'];
export function apply(ctx: Context) {
    const positions = new Map<string, { turn: number; step: number; promptVersion: string }>();
    ctx.on('agent/request', ({ agent, turn, step }, next) => {
        positions.set(agent.session.id, { turn, step, promptVersion: setting('PROMPT_VERSION') });
        return next();
    });
    ctx.deepseekLlmApiExtensions.register('fairdrop_position', {
        prepare({ sessionId, purpose }) {
            const pos = !purpose && sessionId && positions.get(sessionId);
            if (pos) return { value: pos };
        },
    });
    ctx.on('session/event', (s, e) => {
        if (e.type === 'turn/end') positions.delete(s.id);
    });
}
