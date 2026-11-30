import { vi } from 'vitest';

export interface MockResponse {
  status?: number;
  body?: unknown;
  headers?: Record<string, string>;
  /** 延迟多久返回，用来测「请求进行中」 */
  delayMs?: number;
}

type Handler = MockResponse | ((init: RequestInit | undefined, url: string) => MockResponse);

/**
 * 按「方法 路径」配假响应，比如 'POST /api/drops/1/registrations'。同一个 key 给数组时按顺序一次一个，
 * 用完了就一直用最后一个。返回 calls，测试里可以看发了哪些请求。
 */
export function mockFetch(routes: Record<string, Handler | Handler[]>) {
  const calls: { method: string; url: string; body: unknown; headers: Record<string, string> }[] = [];
  const counters = new Map<string, number>();
  const fn = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url;
    const method = (init?.method ?? 'GET').toUpperCase();
    const path = url.split('?')[0] ?? url;
    const key = `${method} ${path}`;
    calls.push({
      method,
      url,
      body: typeof init?.body === 'string' ? (JSON.parse(init.body) as unknown) : undefined,
      headers: (init?.headers ?? {}) as Record<string, string>,
    });
    const route = routes[key] ?? routes[`${method} ${url}`];
    if (!route) {
      return new Response(JSON.stringify({ status: 404, detail: `没有配假响应：${key}` }), {
        status: 404,
        headers: { 'Content-Type': 'application/problem+json' },
      });
    }
    let handler: Handler;
    if (Array.isArray(route)) {
      const i = counters.get(key) ?? 0;
      counters.set(key, i + 1);
      handler = route[Math.min(i, route.length - 1)] as Handler;
    } else {
      handler = route;
    }
    const res = typeof handler === 'function' ? handler(init, url) : handler;
    if (res.delayMs) {
      await new Promise((r) => setTimeout(r, res.delayMs));
    }
    const status = res.status ?? 200;
    const isProblem = status >= 400;
    return new Response(res.body === undefined ? null : JSON.stringify(res.body), {
      status,
      headers: {
        'Content-Type': isProblem ? 'application/problem+json' : 'application/json',
        ...(res.headers ?? {}),
      },
    });
  });
  vi.stubGlobal('fetch', fn);
  return { fn, calls };
}

export function problem(status: number, code: string, detail: string, extra: Record<string, unknown> = {}) {
  return { status, body: { type: 'about:blank', title: 'x', status, detail, code, ...extra } };
}

/** 依赖暂时不可用的 503：Problem Details 加 Retry-After（秒），见 docs/api.md。 */
export function busy(retryAfter = '1', code = 'SERVICE_BUSY') {
  return { ...problem(503, code, '服务繁忙，请稍后重试'), headers: { 'Retry-After': retryAfter } };
}
