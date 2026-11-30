import { FiberState, type Context } from '@deepseek-ai/cordis';
import type {} from '@deepseek-ai/cordis-plugin-loader';
import type {} from '@deepseek-ai/dsh-cmdline';
import {
    SessionLogOffset,
    type SessionId,
    type SessionEvent,
    type SessionHeader,
} from '@deepseek-ai/dsh-session';
import {
    SessionPersistence,
    SessionPersistenceRevision,
    SessionAlreadyExistsError,
    SessionAlreadyOwnedError,
    SessionPersistenceNotFoundError,
    SessionReadOnlyError,
    SessionHandleClosedError,
    SessionOwnershipLostError,
    assertContiguous,
    assertVersion,
    materializeCreateHeader,
    materializeAppendBatch,
    validateStoredEvents,
    type SessionHandle,
    type SessionAccess,
    type SessionPersistenceCreateOptions,
} from '@deepseek-ai/dsh-session-persistence';
import type { RowDataPacket, ResultSetHeader } from 'mysql2/promise';
import { setTimeout as delay } from 'node:timers/promises';
import { readFile, writeFile, rename } from 'node:fs/promises';
import { resolve } from 'node:path';
import { pool, setting, transaction } from './db.mjs';

const lease = Number(setting('LEASE_MS')),
    owner = setting('PROCESS_ID');
export const batchDelay = 40;
type Row = RowDataPacket & {
    session_id: SessionId;
    header: { meta: SessionHeader; cut: number; visible: boolean };
    fence: number;
    next_seq: number;
};
const leaseUntil = 'TIMESTAMPADD(MICROSECOND,?,NOW(6))';

// Remove credentials only at the transport boundary. Ordinary tool content remains replayable.
export function storedJson(value: unknown): string {
    return JSON.stringify(value, (key, v: unknown) => {
        if (key.toLowerCase() === 'authorization') return undefined;
        if (key.toLowerCase() === 'headers' && Array.isArray(v))
            return v.filter((h) => String(h?.name).toLowerCase() !== 'authorization');
        return v;
    });
}
class Handle implements SessionHandle {
    readonly id: SessionId;
    readonly inheritedEventCount: SessionLogOffset;
    private lost = false;
    private closed = false;
    private tail = Promise.resolve();
    private buffer: SessionEvent[] = [];
    private timer?: NodeJS.Timeout;
    private heartbeat?: NodeJS.Timeout;
    private paused = false;
    private closing?: Promise<void>;
    constructor(
        private store: Backend,
        readonly header: SessionHeader,
        readonly access: SessionAccess,
        readonly fence: number,
        cut: number,
    ) {
        this.id = header.id;
        this.inheritedEventCount = SessionLogOffset(cut);
        if (access === 'write')
            this.heartbeat = setInterval(
                () => {
                    void this.renew();
                },
                Math.max(1, lease / 3),
            ).unref();
    }
    private async renew() {
        try {
            const [r] = await pool.execute<ResultSetHeader>(
                'UPDATE fd_cs_dsh_session SET lease_expires_at=' +
                    leaseUntil +
                    ' WHERE session_id=? AND fence=? AND lease_expires_at>NOW(6)',
                [lease * 1000, this.id, this.fence],
            );
            if (!r.affectedRows) this.lost = true;
        } catch {
            this.lost = true;
        }
        if (this.lost) clearInterval(this.heartbeat);
    }
    private check(op: string, write = false) {
        if (this.closed) throw new SessionHandleClosedError(this.id, op);
        if (this.lost) throw new SessionOwnershipLostError(this.id);
        if (write && this.access === 'read') throw new SessionReadOnlyError(this.id, op);
    }
    private serial<T>(op: () => Promise<T>) {
        const next = this.tail.then(op);
        this.tail = next.then(
            () => {},
            () => {},
        );
        return next;
    }
    enqueue(event: SessionEvent) {
        this.buffer.push(event);
        if (!this.timer && !this.paused)
            this.timer = setTimeout(() => {
                this.timer = undefined;
                void this.serial(() => this.drain(false)).catch(() => {
                    this.paused = true;
                    this.store.warn('background write', this.id);
                });
            }, batchDelay);
    }
    private async drain(force: boolean) {
        const batch = this.buffer.slice();
        if (batch.length || force) await this.store.persistBatch(this.header, this.fence, batch);
        this.buffer.splice(0, batch.length);
        this.paused = false;
    }
    async read(offset = 0, length = Number.MAX_SAFE_INTEGER, options?: { signal?: AbortSignal }) {
        this.check('read');
        options?.signal?.throwIfAborted();
        if (this.access === 'write') {
            const [owned] = await pool.query<RowDataPacket[]>(
                'SELECT session_id FROM fd_cs_dsh_session WHERE session_id=? AND fence=? AND lease_expires_at>NOW(6)',
                [this.id, this.fence],
            );
            if (!owned.length) {
                this.lost = true;
                throw new SessionOwnershipLostError(this.id);
            }
        }
        if (!Number.isSafeInteger(offset) || offset < 0 || !Number.isSafeInteger(length) || length < 0)
            throw new TypeError('offset and length must be a non-negative safe integer');
        const [rows] = await pool.query<RowDataPacket[]>(
            'SELECT event FROM fd_cs_dsh_event WHERE session_id=? AND seq>=? ORDER BY seq LIMIT ?',
            [this.id, offset, length],
        );
        return {
            eventState: 'detached' as const,
            events: validateStoredEvents(
                this.header,
                rows.map((r) => r.event),
            ),
        };
    }
    async append(events: readonly SessionEvent[], options?: { signal?: AbortSignal }) {
        this.check('append', true);
        options?.signal?.throwIfAborted();
        const snapshot = materializeAppendBatch(events);
        return this.serial(async () => {
            this.check('append', true);
            await this.store.persistBatch(this.header, this.fence, snapshot);
        });
    }
    async flush() {
        this.check('flush', true);
        return this.closing ?? this.serial(() => this.drain(true));
    }
    async close(): Promise<void> {
        if (this.closing) return this.closing;
        clearTimeout(this.timer);
        clearInterval(this.heartbeat);
        this.closing = this.serial(async () => {
            try {
                if (this.access === 'write' && !this.lost) await this.drain(false);
            } catch (e) {
                throw e instanceof Error ? e : new Error(String(e));
            } finally {
                this.closed = true;
                if (this.access === 'write') {
                    this.store.writers.delete(this.id);
                    await pool.execute(
                        "DELETE FROM fd_cs_dsh_session WHERE session_id=? AND fence=? AND JSON_EXTRACT(header,'$.visible')=false",
                        [this.id, this.fence],
                    );
                    await pool.execute(
                        'UPDATE fd_cs_dsh_session SET lease_expires_at=NOW(6),lease_owner=NULL WHERE session_id=? AND fence=?',
                        [this.id, this.fence],
                    );
                }
            }
        });
        return this.closing;
    }
    [Symbol.asyncDispose]() {
        return this.close();
    }
}
export class Backend extends SessionPersistence {
    readonly writers = new Map<SessionId, Handle>();
    constructor(ctx: Context) {
        super(ctx);
        ctx.on('session/event', (s, e) => this.writers.get(s.id)?.enqueue(e));
        ctx.on('session/flush', (s) => this.writers.get(s.id)?.flush());
        ctx.on('session/disposed', (s) =>
            this.writers
                .get(s.id)
                ?.close()
                .catch(() => this.warn('final drain', s.id)),
        );
        ctx.effect(() => () => this.release());
    }
    warn(operation: 'background write' | 'final drain', id: SessionId) {
        this.ctx.logger.warn(`${operation} for session "${id}" failed`);
    }
    async release() {
        await Promise.allSettled([...this.writers.values()].map((w) => w.close()));
    }
    async create(header: SessionHeader, options?: SessionPersistenceCreateOptions) {
        options?.signal?.throwIfAborted();
        const meta = materializeCreateHeader(header),
            cut = options?.inheritedEventCount ?? 0;
        if (!Number.isSafeInteger(cut) || cut < 0 || Boolean(meta.isSeeded) !== cut > 0)
            throw new TypeError('invalid inherited event count');
        try {
            await pool.execute(
                'INSERT INTO fd_cs_dsh_session(session_id,header,fence,lease_owner,lease_expires_at) VALUES(?,?,1,?,' +
                    leaseUntil +
                    ')',
                [meta.id, storedJson({ meta, cut, visible: false }), owner, lease * 1000],
            );
        } catch (e) {
            if ((e as { code?: string }).code === 'ER_DUP_ENTRY')
                throw new SessionAlreadyExistsError(meta.id);
            throw e;
        }
        const handle = new Handle(this, meta, 'write', 1, cut);
        this.writers.set(meta.id, handle);
        return handle;
    }
    async open(id: SessionId, access: SessionAccess, options?: { signal?: AbortSignal }) {
        const until = Date.now() + Number(setting('LEASE_WAIT_MS'));
        do {
            options?.signal?.throwIfAborted();
            if (access === 'write' && this.writers.has(id)) throw new SessionAlreadyOwnedError(id);
            const handle = await transaction(async (conn) => {
                const [rows] = await conn.query<Row[]>(
                    'SELECT * FROM fd_cs_dsh_session WHERE session_id=? FOR UPDATE',
                    [id],
                );
                const r = rows[0];
                if (!r || (!r.header.visible && !this.writers.has(id)))
                    throw new SessionPersistenceNotFoundError(id);
                assertVersion(r.header.meta);
                if (access === 'write') {
                    const [updated] = await conn.execute<ResultSetHeader>(
                        'UPDATE fd_cs_dsh_session SET fence=fence+1,lease_owner=?,lease_expires_at=' +
                            leaseUntil +
                            ' WHERE session_id=? AND (lease_owner IS NULL OR lease_expires_at<=NOW(6))',
                        [owner, lease * 1000, id],
                    );
                    if (!updated.affectedRows) return;
                    const [events] = await conn.query<RowDataPacket[]>(
                        'SELECT event FROM fd_cs_dsh_event WHERE session_id=? ORDER BY seq',
                        [id],
                    );
                    validateStoredEvents(
                        r.header.meta,
                        events.map((row) => row.event),
                    );
                }
                return {
                    meta: r.header.meta,
                    cut: r.header.cut,
                    fence: r.fence + (access === 'write' ? 1 : 0),
                };
            });
            if (handle) {
                const h = new Handle(this, handle.meta, access, handle.fence, handle.cut);
                if (access === 'write') this.writers.set(id, h);
                return h;
            }
            await delay(200);
        } while (Date.now() < until);
        throw new SessionOwnershipLostError(id);
    }
    async persistBatch(meta: SessionHeader, fence: number, events: readonly SessionEvent[]) {
        await transaction(async (conn) => {
            await conn.execute('SELECT session_id FROM fd_cs_dsh_session WHERE session_id=? FOR UPDATE', [
                meta.id,
            ]);
            const [rows] = await conn.query<Row[]>(
                'SELECT next_seq FROM fd_cs_dsh_session WHERE session_id=? AND fence=? AND lease_expires_at>NOW(6)',
                [meta.id, fence],
            );
            if (!rows[0]) throw new SessionOwnershipLostError(meta.id);
            assertContiguous(meta.id, events, rows[0].next_seq);
            if (events.length)
                await conn.query('INSERT INTO fd_cs_dsh_event(session_id,seq,event) VALUES ?', [
                    events.map((e) => [meta.id, e.seq, storedJson(e)]),
                ]);
            await conn.execute(
                "UPDATE fd_cs_dsh_session SET next_seq=next_seq+?,header=JSON_SET(header,'$.visible',CAST('true' AS JSON)),lease_expires_at=" +
                    leaseUntil +
                    ' WHERE session_id=? AND fence=?',
                [events.length, lease * 1000, meta.id, fence],
            );
        });
    }
    async flush() {
        const result = await Promise.allSettled([...this.writers.values()].map((h) => h.flush()));
        const errors = result.flatMap((r) => (r.status === 'rejected' ? [r.reason] : []));
        if (errors.length) throw new AggregateError(errors, 'Failed to flush cs sessions');
    }
    private snapshot(r: Row) {
        if (!r.header.visible && !this.writers.has(r.session_id)) return undefined;
        return {
            header: r.header.meta,
            revision: SessionPersistenceRevision(r.session_id + ':' + r.next_seq),
            eventCount: r.next_seq,
        };
    }
    async stat(id: SessionId) {
        const [rows] = await pool.query<Row[]>('SELECT * FROM fd_cs_dsh_session WHERE session_id=?', [id]);
        return rows[0] && this.snapshot(rows[0]);
    }
    async list() {
        const [rows] = await pool.query<Row[]>(
            'SELECT * FROM fd_cs_dsh_session ORDER BY created_at,session_id',
        );
        return rows.flatMap((r) => this.snapshot(r) ?? []);
    }
}
export function parentPresent(parent: number, currentParent: number, check: (pid: number) => void): boolean {
    if (currentParent !== parent) return false;
    try {
        check(parent);
        return true;
    } catch (error) {
        return (error as NodeJS.ErrnoException).code !== 'ESRCH';
    }
}

export async function apply(ctx: Context) {
    const backend = new Backend(ctx);
    const parent = Number(process.env.FAIRDROP_CS_JAVA_PID);
    if (!parent) return;
    const home = process.env.DSH_HOME!;
    const slot = owner.split('-')[0],
        pidFile = resolve(home, '../../../pids', slot + '.pid');
    const record = JSON.parse(await readFile(pidFile, 'utf8'));
    if (record.pid !== process.pid || record.home !== home || !record.start || process.ppid !== parent)
        throw new Error('Invalid cs process record');
    const pluginFile = pidFile.replace(/\.pid$/, '.plugin.pid');
    await writeFile(pluginFile + '.tmp', JSON.stringify(record));
    await rename(pluginFile + '.tmp', pluginFile);
    // Record only the effective plugin ids and the transport timeout, never plugin configuration.
    function inventory(filename: string) {
        const active = [...ctx.loader.entries()].filter((e) => e.fiber?.state === FiberState.ACTIVE);
        const provider = active.find((e) => e.options.id === 'llm-deepseek')?.fiber?.effectiveConfig as
            { streamIdleTimeoutMs?: number | { get(): number } } | undefined;
        const timeout = provider?.streamIdleTimeoutMs;
        void writeFile(
            resolve(home, filename),
            JSON.stringify({
                ids: [...new Set(active.map((e) => e.id))].sort(),
                streamIdleTimeoutMs: typeof timeout === 'number' ? timeout : timeout?.get(),
            }),
        ).catch(() => ctx.logger.warn('无法写入客服插件状态'));
    }
    ctx.appReady?.onReady(() => inventory('ready-plugins.json'));
    let recorded = false;
    ctx.on('session/created', () => {
        if (!recorded) inventory('active-plugins.json');
        recorded = true;
    });
    const parentCheck = setInterval(() => {
        if (parentPresent(parent, process.ppid, (pid) => process.kill(pid, 0))) return;
        clearInterval(parentCheck);
        setTimeout(() => process.exit(0), 1000).unref();
        void backend.release().finally(() => process.exit(0));
    }, 2000).unref();
    // ACP can dispose its plugins as stdin closes while MySQL still holds the event loop open.
    // Keep the unreferenced parent check until that process exits, even if Java dies during drain.
    ctx.effect(() => () => {
        if (!process.stdin.readableEnded && !process.stdin.destroyed) clearInterval(parentCheck);
    });
}
