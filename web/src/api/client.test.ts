import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  ApiError,
  apiRequest,
  isNetworkError,
  MAX_RETRY_AFTER_SECONDS,
  retryLaterSeconds,
  setUnauthorizedHandler,
} from './client';
import { getToken, setToken } from './session';
import { busy, mockFetch, problem } from '../test/fetchMock';

afterEach(() => setUnauthorizedHandler(null));

describe('接口客户端', () => {
  it('带上 token，解析 JSON', async () => {
    setToken('t-123');
    const { calls } = mockFetch({ 'GET /api/users/me': { body: { id: 1 } } });
    const res = await apiRequest<{ id: number }>('/api/users/me');
    expect(res).toEqual({ status: 200, data: { id: 1 } });
    expect(calls[0]?.headers.Authorization).toBe('Bearer t-123');
  });

  it('202 也算成功，调用方拿得到状态码', async () => {
    mockFetch({ 'POST /api/drops/1/registrations': { status: 202, body: { status: 'PROCESSING' } } });
    const res = await apiRequest('/api/drops/1/registrations', { method: 'POST', body: { skuId: 1 } });
    expect(res.status).toBe(202);
  });

  it('Problem Details 变成 ApiError：code、detail、errors、Retry-After', async () => {
    mockFetch({
      'POST /api/auth/code': {
        ...problem(429, 'CODE_SEND_TOO_FREQUENT', '验证码发送太频繁，请 42 秒后再试'),
        headers: { 'Retry-After': '42' },
      },
      'POST /api/admin/stores': problem(400, 'INVALID_REQUEST', '请求参数不合法', {
        errors: [{ field: 'name', message: '门店名称不能为空' }],
      }),
    });
    const e1 = await apiRequest('/api/auth/code', { method: 'POST', body: {} }).catch((e: unknown) => e);
    expect(e1).toBeInstanceOf(ApiError);
    expect(e1).toMatchObject({ status: 429, code: 'CODE_SEND_TOO_FREQUENT', retryAfterSeconds: 42 });
    const e2 = await apiRequest('/api/admin/stores', { method: 'POST', body: {} }).catch((e: unknown) => e);
    expect((e2 as ApiError).fieldErrors).toEqual([{ field: 'name', message: '门店名称不能为空' }]);
  });

  it('409 换款式的扩展字段 skuId、skuName 放进 ApiError；没有就是 undefined', async () => {
    mockFetch({
      'POST /api/drops/1/registrations': [
        problem(409, 'REGISTRATION_SKU_LOCKED', '你在这场发售已经选了「晴空·常规款」', { skuId: 1, skuName: '晴空·常规款' }),
        problem(409, 'REGISTRATION_SKU_LOCKED', '你在这场发售已经提交过登记'),
      ],
    });
    const named = await apiRequest('/api/drops/1/registrations', { method: 'POST', body: { skuId: 2 } }).catch((e: unknown) => e);
    expect(named).toMatchObject({ status: 409, skuId: 1, skuName: '晴空·常规款' });
    const unnamed = await apiRequest('/api/drops/1/registrations', { method: 'POST', body: { skuId: 2 } }).catch((e: unknown) => e);
    expect(unnamed).toMatchObject({ status: 409, skuId: undefined, skuName: undefined });
  });

  it('401：清掉 token，通知路由层跳登录页', async () => {
    setToken('expired');
    const handler = vi.fn();
    setUnauthorizedHandler(handler);
    mockFetch({ 'GET /api/users/me': problem(401, 'UNAUTHENTICATED', '请先登录') });
    await expect(apiRequest('/api/users/me')).rejects.toMatchObject({ status: 401 });
    expect(getToken()).toBeNull();
    expect(handler).toHaveBeenCalledTimes(1);
  });

  it('上一次登录发出的请求迟到返回 401，当前会话仍然有效', async () => {
    setToken('first');
    const handler = vi.fn();
    setUnauthorizedHandler(handler);
    mockFetch({ 'GET /api/users/me': problem(401, 'UNAUTHENTICATED', '请先登录') });
    const pending = apiRequest('/api/users/me');
    setToken('second');
    await expect(pending).rejects.toMatchObject({ status: 401 });
    expect(getToken()).toBe('second');
    expect(handler).not.toHaveBeenCalled();
  });

  it('403 不清 token', async () => {
    setToken('user-token');
    const handler = vi.fn();
    setUnauthorizedHandler(handler);
    mockFetch({ 'GET /api/admin/drops': problem(403, 'FORBIDDEN', '需要管理员权限') });
    await expect(apiRequest('/api/admin/drops')).rejects.toMatchObject({ status: 403, code: 'FORBIDDEN' });
    expect(getToken()).toBe('user-token');
    expect(handler).not.toHaveBeenCalled();
  });

  it('503 带 Retry-After：不清 token、不跳登录页，ApiError 带等待秒数', async () => {
    setToken('user-token');
    const handler = vi.fn();
    setUnauthorizedHandler(handler);
    mockFetch({
      'GET /api/users/me': busy('1'),
    });
    const e = await apiRequest('/api/users/me').catch((err: unknown) => err);
    expect(e).toMatchObject({ status: 503, code: 'SERVICE_BUSY', retryAfterSeconds: 1, message: '服务繁忙，请稍后重试' });
    expect(retryLaterSeconds(e)).toBe(1);
    expect(getToken()).toBe('user-token');
    expect(handler).not.toHaveBeenCalled();
  });

  it('「过一会儿可以再试」只认 503 加 Retry-After，不看 code，等待最多 10 秒', () => {
    const e = (status: number, retryAfterSeconds?: number, code?: string) =>
      new ApiError({ status, code, message: 'x', retryAfterSeconds });
    expect(retryLaterSeconds(e(503, 1, 'SERVICE_BUSY'))).toBe(1);
    expect(retryLaterSeconds(e(503, 1, 'ASYNC_TIMEOUT'))).toBe(1);
    expect(retryLaterSeconds(e(503, 1))).toBe(1);
    expect(retryLaterSeconds(e(503, 30, 'SERVICE_BUSY'))).toBe(MAX_RETRY_AFTER_SECONDS);
    // 不带 Retry-After 的 503（比如短信没配）、429、500 都不算
    expect(retryLaterSeconds(e(503, undefined, 'SMS_NOT_CONFIGURED'))).toBeUndefined();
    expect(retryLaterSeconds(e(429, 37, 'CODE_SEND_TOO_FREQUENT'))).toBeUndefined();
    expect(retryLaterSeconds(e(500, undefined, 'INTERNAL_ERROR'))).toBeUndefined();
    expect(retryLaterSeconds(new Error('x'))).toBeUndefined();
    expect(isNetworkError(e(0, undefined, 'NETWORK_ERROR'))).toBe(true);
    expect(isNetworkError(e(503, 1))).toBe(false);
  });

  it('连不上：status 0，提示后端没启动', async () => {
    vi.stubGlobal('fetch', vi.fn(() => Promise.reject(new TypeError('Failed to fetch'))));
    await expect(apiRequest('/api/drops')).rejects.toMatchObject({ status: 0, code: 'NETWORK_ERROR' });
  });

  it('没有 code 的错误（Spring 自己的 404）按状态码给提示', async () => {
    vi.stubGlobal('fetch', vi.fn(() => Promise.resolve(new Response('', { status: 404 }))));
    await expect(apiRequest('/api/nope')).rejects.toMatchObject({ status: 404, code: undefined, message: '找不到这个内容' });
  });
});
