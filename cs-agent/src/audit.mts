import type { Context } from '@deepseek-ai/cordis';
import { lastAssistantStreamChunk } from '@deepseek-ai/dsh-llm';
import type {} from '@deepseek-ai/dsh-session-stats';
import type {} from '@deepseek-ai/dsh-token-meter';
import { pool } from './db.mjs';

export const inject = ['sessionProjections'];
const buckets = ['inputTokens', 'cacheReadTokens', 'cacheWriteTokens', 'outputTokens'] as const;
export function apply(ctx: Context) {
    const start = new Map<
        string,
        { at: Date; steps: number; llm: number; tool: number; counts: (number | null)[] }
    >();
    const writes = new Map<string, Promise<void>>();
    ctx.on('session/event', (s, e) => {
        if (e.type === 'turn/start') {
            const stats = ctx.sessionProjections.snapshot(s, ['sessionStats']).values.sessionStats;
            start.set(s.id, {
                at: new Date(),
                steps: 0,
                llm: stats?.llmMs ?? 0,
                tool: stats?.toolMs ?? 0,
                counts: [null, null, null, null],
            });
        }
        const turn = start.get(s.id);
        if (!turn) return;
        if (e.type === 'step/start') turn.steps++;
        if (e.type === 'assistant/message') {
            const usage = e.data.usage ?? lastAssistantStreamChunk(e.data.stream, 'usage')?.usage;
            buckets.forEach((b, i) => {
                const n = usage?.[b];
                if (n !== undefined) turn.counts[i] = (turn.counts[i] ?? 0) + n;
            });
        }
        if (e.type === 'turn/end') {
            const stats = ctx.sessionProjections.snapshot(s, ['sessionStats']).values.sessionStats;
            const write = pool
                .execute(
                    "INSERT INTO fd_cs_turn_stat(dsh_session_id,kind,plugin_turn,steps,llm_ms,tool_ms,input_tokens,cache_read_tokens,cache_creation_tokens,output_tokens,started_at) VALUES(?,'TURN',?,?,?,?,?,?,?,?,?)",
                    [
                        s.id,
                        e.data.turn,
                        turn.steps,
                        (stats?.llmMs ?? 0) - turn.llm,
                        (stats?.toolMs ?? 0) - turn.tool,
                        ...turn.counts,
                        turn.at,
                    ],
                )
                .then(() => {});
            write.catch(() => ctx.logger.error('Could not record turn usage'));
            writes.set(s.id, write);
            start.delete(s.id);
        }
    });
    ctx.on('session/flush', async (s) => {
        const pending = writes.get(s.id);
        await pending;
        if (writes.get(s.id) === pending) writes.delete(s.id);
    });
}
