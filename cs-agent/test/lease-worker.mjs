import { Context } from '@deepseek-ai/cordis';
import SessionStore, { SESSION_FORMAT_VERSION } from '@deepseek-ai/dsh-session';
import * as plugin from '../dist/mysql-persistence.mjs';
import { pool } from '../dist/db.mjs';

const ctx = new Context();
await ctx.plugin(SessionStore);
await ctx.plugin(plugin);
let handle;
process.on('message', async ({ op, seq, session }) => {
  try {
    if (op === 'create')
      handle = await ctx.sessionPersistence.create({
        id: session,
        createdAt: 1,
        version: SESSION_FORMAT_VERSION,
        isSeeded: false,
      });
    if (op === 'open') handle = await ctx.sessionPersistence.open(session, 'write');
    if (op === 'append')
      await handle.append([
        {
          type: 'step/start',
          seq,
          time: seq + 1,
          data: { turn: process.env.FAIRDROP_CS_PROCESS_ID === 'A' ? 1 : 2, step: seq + 1 },
        },
      ]);
    if (op === 'read') {
      const { events } = await handle.read();
      process.send({ events });
      return;
    }
    if (op === 'close') await handle.close();
    process.send({ ok: true });
  } catch (e) {
    process.send({ error: e.constructor.name });
  }
});
process.on('disconnect', async () => {
  await ctx.fiber.dispose();
  await pool.end();
  process.exit(0);
});
process.send({ ready: true });
