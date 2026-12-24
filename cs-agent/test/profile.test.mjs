import './verified-database.mjs';
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
import { once } from 'node:events';
import { mkdtemp, mkdir, readFile, realpath, rm, symlink, writeFile } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { createInterface } from 'node:readline';
import { setTimeout as delay } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';
import { pool } from '../dist/db.mjs';

test.after(() => pool.end());

async function until(read, timeout = 10000) {
  const end = Date.now() + timeout;
  do {
    const value = await read();
    if (value) return value;
    await delay(15);
  } while (Date.now() < end);
  throw new Error('等待测试同步点超时');
}

test('真实 ACP 入口只请求一次 500，关闭遥测，并在 Java 退出后释放写租约', { timeout: 65000 }, async () => {
  const project = resolve(dirname(fileURLToPath(import.meta.url)), '..');
  const root = await realpath(await mkdtemp(join(tmpdir(), 'fd-cs-profile-')));
  const home = join(root, 'slots/0/home');
  await mkdir(home, { recursive: true });
  await mkdir(join(root, 'pids'));
  for (const path of ['dist', 'node_modules']) await symlink(join(project, path), join(home, path));
  const persona = await readFile(join(project, 'prompts/cs-agent-v1.md'), 'utf8');
  const patch = (await readFile(join(project, 'cordis.patch.yml'), 'utf8')).replace(
    'FAIRDROP_PERSONA',
    JSON.stringify(persona),
  );
  await writeFile(join(home, 'cordis.patch.yml'), patch);

  let requests = 0,
    telemetry = 0,
    fail = true;
  let firstBody;
  const http = createServer(async (req, res) => {
    const parts = [];
    for await (const chunk of req) parts.push(chunk);
    if (req.url === '/v1/logs') {
      telemetry++;
      res.writeHead(200).end();
      return;
    }
    if (req.url?.split('?')[0] !== '/v1/messages') {
      res.writeHead(404).end();
      return;
    }
    requests++;
    firstBody ??= JSON.parse(Buffer.concat(parts).toString());
    if (fail) {
      res
        .writeHead(500, { 'Content-Type': 'application/json' })
        .end(JSON.stringify({ type: 'error', error: { type: 'api_error', message: 'synthetic 500' } }));
      return;
    }
    const frames = [
      {
        type: 'message_start',
        message: {
          id: 'msg_profile',
          type: 'message',
          role: 'assistant',
          model: 'deepseek-flash',
          content: [],
          stop_reason: null,
          usage: { input_tokens: 7, output_tokens: 0 },
        },
      },
      { type: 'content_block_start', index: 0, content_block: { type: 'text', text: '' } },
      { type: 'content_block_delta', index: 0, delta: { type: 'text_delta', text: '收到' } },
      { type: 'content_block_stop', index: 0 },
      {
        type: 'message_delta',
        delta: { stop_reason: 'end_turn', stop_sequence: null },
        usage: { output_tokens: 1 },
      },
      { type: 'message_stop' },
    ];
    res.writeHead(200, { 'Content-Type': 'text/event-stream' });
    for (const frame of frames)
      res.write('event: ' + frame.type + '\ndata: ' + JSON.stringify(frame) + '\n\n');
    res.end();
  });
  http.listen(0, '127.0.0.1');
  await once(http, 'listening');
  const url = 'http://127.0.0.1:' + http.address().port;
  const env = {
    ...Object.fromEntries(Object.entries(process.env).filter(([k]) => k.startsWith('FAIRDROP_CS_DB_'))),
    PATH: dirname(process.execPath),
    HOME: home,
    DSH_HOME: home,
    TZ: 'Asia/Shanghai',
    DSH_TELEMETRY_DISABLED: '1',
    DSH_TELEMETRY_OTLP_URL: url + '/v1/logs',
    DEEPSEEK_BASE_URL: url,
    DEEPSEEK_API_KEY: 'local-stub',
    FAIRDROP_CS_PROCESS_ID: '0-profile',
    FAIRDROP_CS_LEASE_MS: '6000',
    FAIRDROP_CS_LEASE_WAIT_MS: '7000',
    FAIRDROP_CS_MAX_STEPS_PER_TURN: '6',
    FAIRDROP_CS_MAX_SESSION_TOKENS: '200000',
    FAIRDROP_CS_CACHE_READ_WEIGHT: '0.1',
    FAIRDROP_CS_PROMPT_VERSION: 'v1',
  };
  const java = spawn(
    'java',
    [
      join(project, 'test/ProfileParent.java'),
      home,
      process.execPath,
      join(project, 'test/parent-clock.mjs'),
    ],
    {
      // Locate Java in the test driver's PATH. The parent drops that PATH before starting Node.
      env: { ...env, PATH: process.env.PATH },
      stdio: ['pipe', 'pipe', 'ignore'],
    },
  );
  java.stdin.on('error', () => {});
  const replies = new Map();
  const reader = createInterface({ input: java.stdout });
  reader.on('line', (line) => {
    const msg = JSON.parse(line);
    if (msg.id) replies.set(msg.id, msg);
  });
  let sequence = 0;
  async function rpc(method, params) {
    const id = ++sequence;
    java.stdin.write(JSON.stringify({ jsonrpc: '2.0', method, params, id }) + '\n');
    return until(() => {
      assert.equal(java.exitCode, null, '测试 Java 或 ACP 提前退出');
      return replies.get(id);
    }, 20000);
  }
  const newSession = async () => (await rpc('session/new', { cwd: root, mcpServers: [] })).result.sessionId;
  const prompt = (id) =>
    rpc('session/prompt', { sessionId: id, prompt: [{ type: 'text', text: '测试传输' }] });
  const expiry = async (id) => {
    const [rows] = await pool.query(
      'SELECT UNIX_TIMESTAMP(lease_expires_at) AS untilTime, lease_expires_at<=NOW(6) AS expired FROM fd_cs_dsh_session WHERE session_id=?',
      [id],
    );
    return rows[0];
  };
  const pidFile = join(root, 'pids/0.pid');
  let nodePid;
  try {
    const dump = spawnSync(
      process.execPath,
      [join(home, 'node_modules/@deepseek-ai/dsh/lib/bin.js'), '--profile', 'acp', '--dump-config'],
      { env, cwd: root, encoding: 'utf8', timeout: 10000 },
    );
    assert.equal(dump.status, 0, '无法读取组合后的 ACP 配置');
    assert.ok(
      ['mysql-persistence', 'position', 'budget', 'audit'].every((id) =>
        dump.stdout.split('\n').some((line) => line.trim() === '- id: ' + id || line.trim() === 'id: ' + id),
      ),
      '组合配置缺少客服插件',
    );
    console.log('composed ACP configuration contains the four configured business plugins');
    await fetch(url + '/v1/logs', { method: 'POST' });
    assert.equal(telemetry, 1);
    telemetry = 0;
    assert.ok((await rpc('initialize', { protocolVersion: 1, clientCapabilities: {} })).result);
    const failed = await newSession();
    await prompt(failed);
    assert.equal(requests, 1);
    assert.deepEqual(
      (firstBody.tools ?? []).map((t) => t.name),
      [],
    );
    assert.deepEqual(firstBody.fairdrop_position, { turn: 1, step: 1, promptVersion: 'v1' });
    assert.ok((await rpc('session/close', { sessionId: failed })).result);
    assert.equal((await expiry(failed)).expired, 1);
    console.log('upstream 500 requests', requests, 'closed writer lease expired', true);
    fail = false;
    const normal = await newSession();
    assert.equal((await prompt(normal)).result?.stopReason, 'end_turn');
    for (const snapshot of ['ready-plugins.json', 'active-plugins.json']) {
      const inventory = JSON.parse(await readFile(join(home, snapshot), 'utf8'));
      console.log(snapshot, JSON.stringify(inventory));
      const active = inventory.ids.map((id) => id.split(':').at(-1));
      for (const id of ['budget', 'position', 'audit', 'mysql-persistence'])
        assert.ok(active.includes(id), id + ' inactive');
      for (const id of [
        'llm-retry',
        'mcp-resources',
        'tool-bash',
        'tool-fs',
        'session-telemetry-otel',
        'deepseek-account',
        'llm-pi-ai',
        'remote-access',
      ])
        assert.ok(!active.includes(id), id + ' unexpectedly active');
      assert.equal(inventory.streamIdleTimeoutMs, 300000);
    }
    await rpc('session/close', { sessionId: normal });
    assert.equal((await expiry(normal)).expired, 1);
    const orphan = await newSession();
    const record = JSON.parse(await readFile(pidFile, 'utf8'));
    assert.deepEqual(JSON.parse(await readFile(join(root, 'pids/0.plugin.pid'), 'utf8')), record);
    assert.equal(record.home, home);
    nodePid = record.pid;
    const initial = (await expiry(orphan)).untilTime;
    await until(async () => Number((await expiry(orphan)).untilTime) > Number(initial));
    await writeFile(join(home, 'arm'), '');
    await until(() => existsSync(join(home, 'before-probe')));
    const killed = Date.now();
    java.kill('SIGKILL');
    await once(java, 'exit');
    await writeFile(join(home, 'release-probe'), '');
    await until(async () => (await expiry(orphan)).expired, 2000);
    const released = Date.now() - killed;
    await until(() => {
      try {
        process.kill(nodePid, 0);
        return false;
      } catch (e) {
        return e.code === 'ESRCH';
      }
    }, 2000);
    const stopped = Date.now() - killed;
    assert.ok(released <= 2000 && stopped <= 2000);
    assert.equal(telemetry, 0);
    console.log(
      'parent detection / release / exit (ms)',
      Number(await readFile(join(home, 'probe-at'), 'utf8')) - killed,
      released,
      stopped,
    );
  } finally {
    java.stdin.end();
    // A failed assertion can precede the deliberate Java crash. Reap this profile's
    // child before removing its home and parent monitor files.
    const entry = join(home, 'node_modules/@deepseek-ai/dsh/lib/bin.js');
    if (existsSync(pidFile)) {
      const recorded = JSON.parse(await readFile(pidFile, 'utf8'));
      const belongs = () =>
        recorded.home === home &&
        spawnSync('ps', ['-p', String(recorded.pid), '-o', 'command='], { encoding: 'utf8' })
          .stdout?.trim()
          .split(/\s+/)
          .includes(entry);
      for (const signal of ['SIGTERM', 'SIGKILL']) {
        if (!belongs()) break;
        try {
          process.kill(recorded.pid, signal);
        } catch (e) {
          if (e.code !== 'ESRCH') throw e;
        }
        const deadline = Date.now() + 2000;
        while (belongs() && Date.now() < deadline) await delay(25);
      }
      assert.ok(!belongs(), '测试启动的 dsh 仍在运行');
    }
    if (java.exitCode === null && java.signalCode === null) java.kill('SIGKILL');
    reader.close();
    http.closeAllConnections();
    await new Promise((resolve) => http.close(resolve));
    await rm(root, { recursive: true, force: true });
  }
});
