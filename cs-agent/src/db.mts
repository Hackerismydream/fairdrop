import mysql, { type PoolConnection } from 'mysql2/promise';

export function setting(key: string): string {
    const value = process.env['FAIRDROP_CS_' + key];
    if (value === undefined) throw new Error('Missing cs setting ' + key);
    return value;
}
export const pool = mysql.createPool({
    host: setting('DB_HOST'),
    port: Number(setting('DB_PORT')),
    database: setting('DB_NAME'),
    user: setting('DB_USER'),
    password: setting('DB_PASSWORD'),
    connectionLimit: 6,
    timezone: '+08:00',
});
export async function transaction<T>(work: (conn: PoolConnection) => Promise<T>): Promise<T> {
    const conn = await pool.getConnection();
    try {
        await conn.beginTransaction();
        const result = await work(conn);
        await conn.commit();
        return result;
    } catch (error) {
        await conn.rollback();
        throw error;
    } finally {
        conn.release();
    }
}
