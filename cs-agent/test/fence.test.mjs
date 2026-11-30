import { test } from 'node:test';
import assert from 'node:assert/strict';
import { fork } from 'node:child_process';
import { once } from 'node:events';
import { randomUUID } from 'node:crypto';
import { setTimeout as delay } from 'node:timers/promises';

test('an expired writer cannot append after another process took over', { timeout: 15000 }, async (t) => {
  const session = randomUUID();
  async function worker(id) {
    const child = fork(new URL('./lease-worker.mjs', import.meta.url), [], {
      env: {
        ...process.env,
        FAIRDROP_CS_PROCESS_ID: id,
        FAIRDROP_CS_LEASE_MS: '750',
        FAIRDROP_CS_LEASE_WAIT_MS: '4000',
      },
      stdio: ['ignore', 'ignore', 'ignore', 'ipc'],
    });
    t.after(() => {
      if (child.exitCode === null) child.kill('SIGKILL');
    });
    assert.deepEqual((await once(child, 'message'))[0], { ready: true });
    async function call(op, seq) {
      const reply = once(child, 'message');
      child.send({ op, session, seq });
      return (await reply)[0];
    }
    return { child, call };
  }
  const a = await worker('A'),
    b = await worker('B');
  assert.deepEqual(await a.call('create'), { ok: true });
  assert.deepEqual(await a.call('append', 0), { ok: true });
  await delay(1100);
  assert.deepEqual(
    (await a.call('read')).events.map((e) => e.seq),
    [0],
  );
  a.child.kill('SIGSTOP');
  assert.deepEqual(await b.call('open'), { ok: true });
  assert.deepEqual(await b.call('append', 1), { ok: true });
  a.child.kill('SIGCONT');
  assert.deepEqual(await a.call('append', 2), { error: 'SessionOwnershipLostError' });
  assert.deepEqual(await a.call('read'), { error: 'SessionOwnershipLostError' });
  await a.call('close');
  assert.deepEqual(await b.call('append', 2), { ok: true });
  const { events } = await b.call('read');
  assert.deepEqual(
    events.map((e) => [e.seq, e.data.turn]),
    [
      [0, 1],
      [1, 2],
      [2, 2],
    ],
  );
  assert.deepEqual(await b.call('close'), { ok: true });
});
