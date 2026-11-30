import { SessionOwnershipLostError } from '@deepseek-ai/dsh-session-persistence'
import mysql from 'mysql2/promise'

export const database = 'fairdrop_spike'
export const leaseMs = 3000
export const settings = () => ({
  host: '127.0.0.1', port: Number(process.env.SPIKE_DB_PORT), user: 'root',
  password: process.env.SPIKE_DB_PASSWORD, connectTimeout: 5000,
  supportBigNumbers: true, bigNumberStrings: true
})
const lockName = session => `${database}/${session}`

// One ordered IPC command stream per process. Named locks and their writes always
// use the same physical connection, including when this process owns several sessions.
export async function serve(mode) {
  if (!['named', 'lease'].includes(mode)) throw new Error('unknown mode')
  const db = await mysql.createConnection({ ...settings(), database })
  const handles = new Map()
  let disconnected = false
  db.on('error', err => { if (err.fatal) disconnected = true })
  db.on('end', () => { disconnected = true })
  const one = async (sql, args) => (await db.execute(sql, args))[0][0]
  async function transaction(session, action) {
    try {
      await db.beginTransaction()
      const result = await action()
      await db.commit()
      return result
    } catch (error) {
      if (!error.fatal && !disconnected) await db.rollback().catch(() => {})
      if (disconnected || error.fatal) {
        disconnected = true
        throw new SessionOwnershipLostError(session)
      }
      throw error
    }
  }
  const commands = {
    async acquire(session) {
      if (disconnected || handles.has(session)) throw new Error('open a fresh handle')
      let token
      if (mode === 'named') {
        if (Number((await one('SELECT GET_LOCK(?, 0) AS held', [lockName(session)])).held) !== 1) return false
        token = '0'
      } else {
        token = await transaction(session, async () => {
          const [update] = await db.execute(`UPDATE spike_session
            SET fence = fence + 1, expires_at = TIMESTAMPADD(MICROSECOND, ?, NOW(6))
            WHERE session_id = ? AND (expires_at IS NULL OR expires_at <= NOW(6))`, [leaseMs * 1000, session])
          return update.affectedRows === 1 ? (await one(
            'SELECT fence FROM spike_session WHERE session_id = ?', [session])).fence : null
        })
        if (token === null) return false
      }
      handles.set(session, { token, lost: false })
      return token
    },
    async append(session, seq) {
      const handle = handles.get(session)
      if (!handle || handle.lost || disconnected) throw new SessionOwnershipLostError(session)
      try {
        return await transaction(session, async () => {
          // Take the row before evaluating NOW(6), so time spent waiting on the row
          // cannot make a stale acquisition timestamp look like a valid lease.
          const row = await one('SELECT next_seq FROM spike_session WHERE session_id = ? FOR UPDATE', [session])
          const guard = mode === 'lease' ? 'fence = ? AND expires_at > NOW(6)' : 'IS_USED_LOCK(?) = CONNECTION_ID()'
          const renew = mode === 'lease' ? ', expires_at = TIMESTAMPADD(MICROSECOND, ?, NOW(6))' : ''
          const args = mode === 'lease' ? [leaseMs * 1000, session, handle.token] : [session, lockName(session)]
          const [updated] = await db.execute(
            `UPDATE spike_session SET next_seq = next_seq + 1 ${renew} WHERE session_id = ? AND ${guard}`, args)
          if (updated.affectedRows !== 1) throw new SessionOwnershipLostError(session)
          if (Number(row.next_seq) !== seq) throw new RangeError('sequence does not continue the log')
          await db.execute('INSERT INTO spike_event(session_id,seq,fence,writer) VALUES (?, ?, ?, ?)',
            [session, seq, handle.token, process.pid])
          return seq
        })
      } catch (error) {
        if (error instanceof SessionOwnershipLostError) handle.lost = true
        throw error
      }
    }
  }
  process.send({ ready: true, connection: db.threadId, pid: process.pid })
  let pending = Promise.resolve()
  process.on('message', ({ id, command, session, seq }) => {
    pending = pending.then(async () => {
      try { process.send({ id, result: await commands[command](session, seq) }) }
      catch (error) { process.send({ id, error: error.name, message: error.message }) }
    })
  })
  process.on('disconnect', () => db.destroy())
}

if (import.meta.main) await serve(process.argv[2])
