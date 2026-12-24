import './verified-database.mjs';
import { beforeEach, afterAll } from 'vitest';
import { Context } from '@deepseek-ai/cordis';
import SessionStore from '@deepseek-ai/dsh-session';
import { runPersistenceContract } from './upstream/contract.ts';
import { runLiveWritePathContract } from './upstream/live-write-contract.ts';
import * as plugin from '../dist/mysql-persistence.mjs';
import { pool } from '../dist/db.mjs';

beforeEach(async () => {
  if (!/^fd_cs_contract_[0-9]+$/.test(process.env.FAIRDROP_CS_DB_NAME ?? ''))
    throw new Error('专用测试库未配置');
  await pool.query('DELETE FROM fd_cs_dsh_event');
  await pool.query('DELETE FROM fd_cs_dsh_session');
});
afterAll(() => pool.end());
async function mount() {
  const ctx = new Context();
  await ctx.plugin(SessionStore);
  await ctx.plugin(plugin);
  return ctx;
}
async function instance() {
  const ctx = await mount();
  return { persistence: ctx.sessionPersistence, dispose: () => ctx.fiber.dispose() };
}
runPersistenceContract('MySQL', async () => ({ ...(await instance()), reopen: instance }));
runLiveWritePathContract('MySQL', plugin.batchDelay, async () => ({ ctx: await mount(), remount: mount }));
