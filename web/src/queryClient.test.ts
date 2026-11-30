import { describe, expect, it } from 'vitest';
import { ApiError, api } from './api/client';
import { createQueryClient, queryRetryDelay, shouldRetryQuery } from './queryClient';
import { busy, mockFetch, problem } from './test/fetchMock';

const e = (status: number, retryAfterSeconds?: number, code?: string) =>
  new ApiError({ status, code, message: 'x', retryAfterSeconds });

describe('查询的自动重试', () => {
  it('只重试 503 加 Retry-After 和网络错误，最多两次', () => {
    expect(shouldRetryQuery(0, e(503, 1, 'SERVICE_BUSY'))).toBe(true);
    expect(shouldRetryQuery(1, e(503, 1, 'ASYNC_TIMEOUT'))).toBe(true);
    expect(shouldRetryQuery(2, e(503, 1, 'SERVICE_BUSY'))).toBe(false);
    expect(shouldRetryQuery(0, e(0, undefined, 'NETWORK_ERROR'))).toBe(true);
    expect(shouldRetryQuery(2, e(0, undefined, 'NETWORK_ERROR'))).toBe(false);
  });

  it('500、不带 Retry-After 的 503、4xx、不是接口错误的都不重试', () => {
    expect(shouldRetryQuery(0, e(500, undefined, 'INTERNAL_ERROR'))).toBe(false);
    expect(shouldRetryQuery(0, e(503, undefined, 'SMS_NOT_CONFIGURED'))).toBe(false);
    expect(shouldRetryQuery(0, e(404))).toBe(false);
    expect(shouldRetryQuery(0, e(429, 37, 'CODE_SEND_TOO_FREQUENT'))).toBe(false);
    expect(shouldRetryQuery(0, new Error('x'))).toBe(false);
  });

  it('间隔：503 按 Retry-After，最多 10 秒；网络错误照默认的指数退避', () => {
    expect(queryRetryDelay(0, e(503, 1))).toBe(1000);
    expect(queryRetryDelay(1, e(503, 2))).toBe(2000);
    expect(queryRetryDelay(0, e(503, 30))).toBe(10_000);
    expect(queryRetryDelay(0, e(0, undefined, 'NETWORK_ERROR'))).toBe(1000);
    expect(queryRetryDelay(1, e(0, undefined, 'NETWORK_ERROR'))).toBe(2000);
  });

  it('接到 QueryClient 上：503 加 Retry-After 等过再查，第三次成功就拿到结果', async () => {
    const { calls } = mockFetch({ 'GET /api/drops': [busy('1'), busy('1'), { body: { drops: [] } }] });
    const client = createQueryClient();
    const startedAt = Date.now();
    const data = await client.query({ queryKey: ['t'], queryFn: () => api.get('/api/drops') });
    expect(data).toEqual({ drops: [] });
    expect(calls).toHaveLength(3);
    // 两次都按 Retry-After 等了 1 秒
    expect(Date.now() - startedAt).toBeGreaterThanOrEqual(1900);
  });

  it('接到 QueryClient 上：不带 Retry-After 的 503 和 500 只查一次', async () => {
    const { calls } = mockFetch({
      'GET /api/a': problem(503, 'SMS_NOT_CONFIGURED', '短信通道没配'),
      'GET /api/b': problem(500, 'INTERNAL_ERROR', '服务器内部错误'),
    });
    const client = createQueryClient();
    await expect(client.query({ queryKey: ['a'], queryFn: () => api.get('/api/a') })).rejects.toMatchObject({ status: 503 });
    await expect(client.query({ queryKey: ['b'], queryFn: () => api.get('/api/b') })).rejects.toMatchObject({ status: 500 });
    expect(calls.map((c) => c.url)).toEqual(['/api/a', '/api/b']);
  });
});
