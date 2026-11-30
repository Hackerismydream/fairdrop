import type { Context } from '@deepseek-ai/cordis';
import type {} from '@deepseek-ai/dsh-agent';
import type {} from '@deepseek-ai/dsh-token-meter';
import { pool, setting } from './db.mjs';

export const inject = ['tokenMeter', 'sessionProjections'];
export function apply(ctx: Context) {
    const steps = Number(setting('MAX_STEPS_PER_TURN')),
        limit = Number(setting('MAX_SESSION_TOKENS'));
    const weight = Number(setting('CACHE_READ_WEIGHT'));
    ctx.on('agent/pre-step', async ({ agent, turn, step }, next) => {
        const session = agent.session;
        const usage = ctx.sessionProjections.snapshot(session, ['tokenUsage']).values.tokenUsage;
        const projected = ctx.tokenMeter.measure(session).totalTokens;
        const used = usage
            ? usage.uncachedInputTokens +
              usage.cacheWriteTokens +
              usage.outputTokens +
              usage.cacheReadTokens * weight
            : 0;
        const reason = step > steps ? 'STEP_LIMIT' : used + projected > limit ? 'SESSION_TOKENS' : null;
        if (!reason) return next();
        try {
            await pool.execute(
                "INSERT INTO fd_cs_turn_stat(dsh_session_id,kind,plugin_turn,steps,blocked_reason,started_at) VALUES(?,'BLOCK',?,?,?,NOW(6))",
                [session.id, turn, step, reason],
            );
        } catch {
            ctx.logger.error('Could not record budget refusal');
        }
        return { kind: 'reject' };
    });
}
