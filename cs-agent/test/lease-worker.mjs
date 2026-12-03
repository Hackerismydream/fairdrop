import './verified-database.mjs';
import { createInterface } from 'node:readline';
import { Context } from '@deepseek-ai/cordis';
import SessionStore, { SESSION_FORMAT_VERSION } from '@deepseek-ai/dsh-session';
import * as plugin from '../dist/mysql-persistence.mjs';
import { pool } from '../dist/db.mjs';

const ctx = new Context();
await ctx.plugin(SessionStore);
await ctx.plugin(plugin);
const lines = createInterface({ input: process.stdin });
const session = process.argv[2];
let handle;
console.log('ready');
for await (const line of lines) {
  const [op, n] = line.split(' ');
  try {
    if (op === 'create' || op === 'open') {
      handle =
        op === 'create'
          ? await ctx.sessionPersistence.create({
              id: session,
              createdAt: 1,
              version: SESSION_FORMAT_VERSION,
              isSeeded: false,
            })
          : await ctx.sessionPersistence.open(session, 'write');
      console.log('fence=' + handle.fence);
    } else if (op === 'append') {
      const seq = Number(n);
      await handle.append([
        {
          type: 'step/start',
          seq,
          time: seq + 1,
          data: { turn: process.env.FAIRDROP_CS_PROCESS_ID === 'A' ? 1 : 2, step: seq + 1 },
        },
      ]);
      console.log('ok');
    } else if (op === 'read') {
      const { events } = await handle.read();
      console.log(events.map((e) => e.seq + ':' + e.data.turn).join(','));
    } else if (op === 'close') {
      await handle.close();
      console.log('ok');
    }
  } catch (e) {
    console.log(e.constructor.name);
  }
}
await ctx.fiber.dispose();
await pool.end();
