import assert from 'node:assert/strict';
import test from 'node:test';
import { readFile, readdir } from 'node:fs/promises';
import { parentPresent, storedJson } from '../dist/mysql-persistence.mjs';
import { pool } from '../dist/db.mjs';
test.after(() => pool.end());
test('a live PID with a different parent relationship cannot retain its writer', () => {
  assert.equal(
    parentPresent(103, 1, () => {}),
    false,
  );
  assert.equal(
    parentPresent(103, 103, () => {}),
    true,
  );
  assert.equal(
    parentPresent(103, 103, () => {
      throw Object.assign(new Error(), { code: 'ESRCH' });
    }),
    false,
  );
});
test('supplied MCP credentials stay out of persisted headers and nested events', () => {
  const fake = 'Bearer synthetic-session-only';
  const config = {
    name: 'fairdrop',
    headers: [
      { name: 'Authorization', value: fake },
      { name: 'Accept', value: 'application/json' },
    ],
  };
  const value = storedJson({ config, event: { payload: { mcpServers: [config] } }, text: '保留会话文字' });
  assert.equal(value.includes(fake), false);
  assert.equal(JSON.parse(value).event.payload.mcpServers[0].headers[0].name, 'Accept');
  assert.equal(JSON.parse(value).text, '保留会话文字');
});
test('plugin SQL is scoped to its three tables', async () => {
  const names = new Set();
  for (const file of await readdir(new URL('../src/', import.meta.url))) {
    const text = await readFile(new URL('../src/' + file, import.meta.url), 'utf8');
    for (const match of text.matchAll(/\bfd_[a-z_]+\b/g)) names.add(match[0]);
  }
  assert.deepEqual([...names].sort(), ['fd_cs_dsh_event', 'fd_cs_dsh_session', 'fd_cs_turn_stat']);
});
