import './verified-database.mjs';
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { apply as position } from '../dist/position.mjs';
import { apply as budget } from '../dist/budget.mjs';
import { apply as audit } from '../dist/audit.mjs';
import { pool } from '../dist/db.mjs';
import { randomUUID } from 'node:crypto';

test.after(() => pool.end());
function harness() {
  const hooks = new Map(),
    ctx = { on: (event, fn) => hooks.set(event, fn), logger: { error: () => {} } };
  return { ctx, emit: (event, ...args) => hooks.get(event)(...args) };
}
test('position remains stable on a retry and omits auxiliary requests', async () => {
  const { ctx, emit } = harness();
  let provider;
  ctx.deepseekLlmApiExtensions = {
    register: (name, ext) => {
      assert.equal(name, 'fairdrop_position');
      provider = ext;
    },
  };
  process.env.FAIRDROP_CS_PROMPT_VERSION = 'v1';
  position(ctx);
  const request = { agent: { session: { id: 'one' } }, turn: 3, step: 2 };
  await emit('agent/request', request, () => {});
  const pos = { turn: 3, step: 2, promptVersion: 'v1' };
  assert.deepEqual(provider.prepare({ sessionId: 'one' }), { value: pos });
  assert.deepEqual(provider.prepare({ sessionId: 'one' }), { value: pos });
  assert.equal(provider.prepare({ sessionId: 'one', purpose: 'title' }), undefined);
  emit('session/event', { id: 'one' }, { type: 'turn/end' });
  assert.equal(provider.prepare({ sessionId: 'one' }), undefined);
});
test('weighted cache reads, projected context and the step cap determine admission', async () => {
  Object.assign(process.env, {
    FAIRDROP_CS_MAX_SESSION_TOKENS: '40',
    FAIRDROP_CS_CACHE_READ_WEIGHT: '0.1',
    FAIRDROP_CS_MAX_STEPS_PER_TURN: '6',
  });
  const { ctx, emit } = harness(),
    id = randomUUID();
  let projected = 5;
  ctx.tokenMeter = { measure: () => ({ totalTokens: projected }) };
  ctx.sessionProjections = {
    snapshot: () => ({
      values: {
        tokenUsage: { uncachedInputTokens: 10, cacheReadTokens: 100, cacheWriteTokens: 5, outputTokens: 5 },
      },
    }),
  };
  budget(ctx);
  const step = (n) =>
    emit('agent/pre-step', { agent: { session: { id } }, turn: 1, step: n }, () => 'allowed');
  assert.equal(await step(6), 'allowed');
  assert.deepEqual(await step(7), { kind: 'reject' });
  projected = 11;
  assert.deepEqual(await step(1), { kind: 'reject' });
  const [rows] = await pool.query(
    'SELECT blocked_reason,input_tokens FROM fd_cs_turn_stat WHERE dsh_session_id=? ORDER BY id',
    [id],
  );
  assert.deepEqual(
    rows.map((r) => [r.blocked_reason, r.input_tokens]),
    [
      ['STEP_LIMIT', null],
      ['SESSION_TOKENS', null],
    ],
  );
});
test('a failed BLOCK write still refuses the model step', async (t) => {
  Object.assign(process.env, {
    FAIRDROP_CS_MAX_STEPS_PER_TURN: '2',
    FAIRDROP_CS_MAX_SESSION_TOKENS: '999',
    FAIRDROP_CS_CACHE_READ_WEIGHT: '0.1',
  });
  const { ctx, emit } = harness();
  ctx.tokenMeter = { measure: () => ({ totalTokens: 3 }) };
  ctx.sessionProjections = { snapshot: () => ({ values: {} }) };
  t.mock.method(pool, 'execute', async () => {
    throw new Error('temporary datastore failure');
  });
  budget(ctx);
  assert.deepEqual(
    await emit('agent/pre-step', { agent: { session: { id: randomUUID() } }, turn: 1, step: 3 }, () =>
      assert.fail('refused step reached the model'),
    ),
    { kind: 'reject' },
  );
});

test('turn audit stores four independent buckets and retains null on a blocked turn', async () => {
  const { ctx, emit } = harness(),
    session = { id: randomUUID() };
  let llmMs = 5,
    toolMs = 1;
  ctx.sessionProjections = { snapshot: () => ({ values: { sessionStats: { llmMs, toolMs } } }) };
  audit(ctx);
  const event = (type, data = {}) => emit('session/event', session, { type, data });
  event('turn/start');
  event('step/start');
  event('assistant/message', { usage: { inputTokens: 4, cacheReadTokens: 2, outputTokens: 1 } });
  llmMs += 15;
  toolMs += 9;
  event('turn/end', { turn: 1 });
  await emit('session/flush', session);
  event('turn/start');
  event('turn/end', { turn: 2 });
  await emit('session/flush', session);
  const [rows] = await pool.query(
    'SELECT steps,llm_ms,tool_ms,input_tokens,cache_read_tokens,cache_creation_tokens,output_tokens FROM fd_cs_turn_stat WHERE dsh_session_id=? ORDER BY id',
    [session.id],
  );
  assert.deepEqual(rows.map(Object.values), [
    [1, 15, 9, 4, 2, null, 1],
    [0, 0, 0, null, null, null, null],
  ]);
});
