import assert from 'node:assert/strict'
import { execFileSync, fork } from 'node:child_process'
import { once } from 'node:events'
import { setTimeout as delay } from 'node:timers/promises'
import mysql from 'mysql2/promise'
import { database, leaseMs, settings } from './writer.mjs'
import { checkPlugin } from './probe-test.mjs'

const children = new Set()

async function writer(mode) {
  const child = fork(new URL('./writer.mjs', import.meta.url), [mode], { stdio: ['ignore', 'ignore', 'inherit', 'ipc'] })
  children.add(child)
  const exited = once(child, 'exit').finally(() => children.delete(child))
  const read = async (timeoutMs = 30000) => {
    const signal = AbortSignal.timeout(timeoutMs)
    // Resolve on the actual IPC reply; reject immediately if the worker exited.
    return new Promise((resolve, reject) => {
      const finish = (err, value) => {
        signal.removeEventListener('abort', onTimeout)
        child.off('message', onMessage).off('exit', onExit).off('error', onError)
        if (err) reject(err)
        else resolve(value)
      }
      const onTimeout = () => finish(new Error('writer IPC timed out'))
      const onExit = () => finish(new Error('writer exited before reply'))
      const onError = err => finish(err)
      const onMessage = msg => finish(null, msg)
      signal.addEventListener('abort', onTimeout, { once: true })
      child.once('exit', onExit).once('error', onError).once('message', onMessage)
    })
  }
  const ready = await read()
  assert.ok(ready.ready && ready.pid === child.pid && Number.isSafeInteger(ready.connection))
  let nextId = 0
  const command = async (operation, session, seq) => {
    const id = ++nextId
    const response = read()
    child.send({ id, command: operation, session, seq })
    const message = await response
    assert.equal(message.id, id)
    if (message.error) throw Object.assign(new Error(message.message), { name: message.error })
    return message.result
  }
  return {
    ...ready, child, exited,
    acquire: session => command('acquire', session),
    append: (session, seq) => command('append', session, seq)
  }
}

async function takeover(actor, session, start) {
  for (;;) {
    const token = await actor.acquire(session)
    if (token !== false) return { token, ms: Math.round(performance.now() - start) }
    assert.ok(performance.now() - start < leaseMs + 15000, 'takeover exceeded deadline')
    await delay(25)
  }
}

async function scenario(db, mode, fault) {
  const session = mode + '-' + fault
  const second = session + '-second'
  await db.execute('INSERT INTO spike_session(session_id) VALUES (?),(?)', [session, second])
  const pair = await Promise.all([writer(mode), writer(mode)])
  try {
    // Both child processes are connected before the parent releases the start barrier.
    const tokens = await Promise.all(pair.map(w => w.acquire(session)))
    assert.equal(tokens.filter(t => t !== false).length, 1)
    const winner = tokens[0] !== false ? 0 : 1
    const old = pair[winner], next = pair[1 - winner]
    const oldToken = tokens[winner]
    const first = await Promise.allSettled(pair.map(w => w.append(session, 0)))
    assert.deepEqual(first[winner], { status: 'fulfilled', value: 0 })
    assert.equal(first[1 - winner].status, 'rejected')
    assert.equal(first[1 - winner].reason.name, 'SessionOwnershipLostError')
    await assert.rejects(old.append(session, 0), { name: 'RangeError' })
    await assert.rejects(old.append(session, 2), { name: 'RangeError' })
    assert.notEqual(await old.acquire(second), false)
    await old.append(second, 0)
    let finalWriter
    let successorToken = oldToken
    let elapsed
    const start = performance.now()
    if (fault === 'kill') {
      assert.ok(old.child.kill('SIGKILL'))
      assert.deepEqual(await old.exited, [null, 'SIGKILL'])
    } else if (fault === 'socket') {
      // Only kill the connection ID returned over IPC by this scenario's own live child.
      await db.query('KILL CONNECTION ' + old.connection)
      await assert.rejects(old.append(session, 1), { name: 'SessionOwnershipLostError' })
      await assert.rejects(old.append(second, 1), { name: 'SessionOwnershipLostError' })
    } else {
      assert.ok(old.child.kill('SIGSTOP'))
      while (!execFileSync('ps', ['-o', 'stat=', '-p', String(old.pid)], { encoding: 'utf8' }).trim().startsWith('T')) {
        assert.ok(performance.now() - start < 5000, 'child never entered stopped state')
        await delay(10)
      }
    }
    if (mode === 'named' && fault === 'pause') {
      // Allow the same interval that makes the other implementation eligible for takeover.
      await delay(leaseMs + 100)
      assert.equal(await next.acquire(session), false)
      elapsed = Math.round(performance.now() - start)
      assert.ok(old.child.kill('SIGCONT'))
      await old.append(session, 1)
      finalWriter = old.pid
    } else {
      const claimed = await takeover(next, session, start)
      elapsed = claimed.ms
      successorToken = claimed.token
      if (mode === 'lease') assert.ok(BigInt(successorToken) > BigInt(oldToken))
      if (mode === 'named') assert.notEqual(await next.acquire(second), false)
      await next.append(session, 1)
      if (fault === 'pause') assert.ok(old.child.kill('SIGCONT'))
      if (fault !== 'kill') {
        // Seq 2 is valid and vacant: rejection must come from ownership, not the primary key.
        await assert.rejects(old.append(session, 2), { name: 'SessionOwnershipLostError' })
      }
      await next.append(session, 2)
      finalWriter = next.pid
    }
    const [rows] = await db.execute('SELECT seq, writer, fence FROM spike_event WHERE session_id=? ORDER BY seq', [session])
    const expected = mode === 'named' && fault === 'pause' ? [0, 1] : [0, 1, 2]
    assert.deepEqual(rows.map(r => Number(r.seq)), expected)
    assert.equal(rows[0].writer, old.pid)
    assert.ok(rows.slice(1).every(r => r.writer === finalWriter && r.fence === successorToken))
    console.log(`${mode} ${fault} oneWinner=true observedMs=${elapsed} token=${oldToken}->${successorToken} seq=${expected} final=${finalWriter === old.pid ? 'original' : 'successor'}`)
  } finally {
    for (const actor of pair) if (children.has(actor.child)) actor.child.kill('SIGKILL')
    await Promise.all(pair.map(actor => actor.exited))
  }
}

async function run() {
  if (!process.env.FAIRDROP_COMPOSE_LOCK_HELD) throw new Error('Use the compose lock wrapper')
  await checkPlugin()
  const admin = await mysql.createConnection(settings())
  let created = false
  try {
    // CREATE without IF NOT EXISTS prevents claiming or deleting another run's database.
    await admin.query('CREATE DATABASE fairdrop_spike')
    created = true
    await admin.query('USE fairdrop_spike')
    await admin.query(`CREATE TABLE spike_session (
      session_id VARCHAR(64) PRIMARY KEY, next_seq BIGINT UNSIGNED NOT NULL DEFAULT 0,
      fence BIGINT UNSIGNED NOT NULL DEFAULT 0, expires_at DATETIME(6) NULL
    ) ENGINE=InnoDB`)
    await admin.query(`CREATE TABLE spike_event (
      session_id VARCHAR(64) NOT NULL, seq BIGINT UNSIGNED NOT NULL, fence BIGINT UNSIGNED NOT NULL,
      writer INT NOT NULL, PRIMARY KEY(session_id, seq),
      FOREIGN KEY(session_id) REFERENCES spike_session(session_id)
    ) ENGINE=InnoDB`)
    for (const mode of ['named', 'lease']) {
      for (const fault of ['kill', 'socket', 'pause']) await scenario(admin, mode, fault)
    }
  } finally {
    for (const child of children) child.kill('SIGKILL')
    try {
      if (created) {
        await admin.query('DROP DATABASE fairdrop_spike')
        const [rows] = await admin.query('SELECT SCHEMA_NAME FROM information_schema.SCHEMATA WHERE SCHEMA_NAME=?', [database])
        assert.equal(rows.length, 0)
        console.log('cleanup: fairdrop_spike absent')
      }
    } finally { await admin.end() }
  }
}

await run()
