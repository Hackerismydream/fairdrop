import type { FieldError } from './types';
import { clearToken, getToken } from './session';

/**
 * 接口错误。后端的错误响应是 Problem Details，业务错误带 code（比如 REGISTRATION_SKU_LOCKED），
 * 参数校验失败带 errors。Spring 自己处理的错误（404 路径不存在、405 等）没有 code，只能看 status。
 * 409 换款式另带扩展字段 skuId、skuName（他登记的款式），原样放在这里；核对模式下库里还没有行时不带。
 */
export class ApiError extends Error {
  readonly status: number;
  readonly code: string | undefined;
  readonly reasons: string[];
  readonly fieldErrors: FieldError[];
  readonly retryAfterSeconds: number | undefined;
  readonly orderNo: string | undefined;
  readonly skuId: number | undefined;
  readonly skuName: string | undefined;

  constructor(init: {
    status: number;
    code?: string;
    message: string;
    reasons?: string[];
    fieldErrors?: FieldError[];
    retryAfterSeconds?: number;
    orderNo?: string;
    skuId?: number;
    skuName?: string;
  }) {
    super(init.message);
    this.name = 'ApiError';
    this.status = init.status;
    this.code = init.code;
    this.reasons = init.reasons ?? [];
    this.fieldErrors = init.fieldErrors ?? [];
    this.retryAfterSeconds = init.retryAfterSeconds;
    this.orderNo = init.orderNo;
    this.skuId = init.skuId;
    this.skuName = init.skuName;
  }
}

export interface ApiResult<T> {
  status: number;
  data: T;
}

type UnauthorizedHandler = () => void;
let unauthorizedHandler: UnauthorizedHandler | null = null;

/** 收到 401 时调用（token 已经清掉了）。路由层注册一个跳登录页的处理函数。 */
export function setUnauthorizedHandler(handler: UnauthorizedHandler | null): void {
  unauthorizedHandler = handler;
}

export function handleUnauthorized(requestToken: string | null) {
  if (getToken() !== requestToken) return;
  clearToken('expired');
  unauthorizedHandler?.();
}

interface RequestOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'DELETE';
  body?: unknown;
  signal?: AbortSignal;
  acceptText?: string;
}

export async function apiRequest<T>(path: string, options: RequestOptions = {}): Promise<ApiResult<T>> {
  const headers: Record<string, string> = { Accept: `${options.acceptText ?? 'application/json'}, application/problem+json` };
  const token = getToken();
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }
  if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json';
  }

  let response: Response;
  try {
    response = await fetch(path, {
      method: options.method ?? 'GET',
      headers,
      body: options.body === undefined ? undefined : JSON.stringify(options.body),
      signal: options.signal,
    });
  } catch (e) {
    if (e instanceof DOMException && e.name === 'AbortError') {
      throw e;
    }
    throw new ApiError({
      status: 0,
      code: 'NETWORK_ERROR',
      message: '连不上服务端。请确认后端已经启动（默认 8080 端口）。',
    });
  }

  const body = response.ok && options.acceptText ? await response.text() : await readBody(response);
  if (response.ok) {
    return { status: response.status, data: body as T };
  }

  const problem = asProblem(body);
  const error = new ApiError({
    status: response.status,
    code: problem?.code,
    message: problem?.detail ?? defaultMessage(response.status),
    fieldErrors: problem?.errors,
    reasons: problem?.reasons,
    retryAfterSeconds: parseRetryAfter(response.headers.get('Retry-After')),
    orderNo: problem?.orderNo,
    skuId: problem?.skuId,
    skuName: problem?.skuName,
  });
  if (response.status === 401) handleUnauthorized(token);
  throw error;
}

export const api = {
  async get<T>(path: string, signal?: AbortSignal): Promise<T> {
    return (await apiRequest<T>(path, { signal })).data;
  },
  async post<T>(path: string, body?: unknown): Promise<T> {
    return (await apiRequest<T>(path, { method: 'POST', body })).data;
  },
  async put<T>(path: string, body: unknown): Promise<T> {
    return (await apiRequest<T>(path, { method: 'PUT', body })).data;
  },
};

async function readBody(response: Response): Promise<unknown> {
  const text = await response.text();
  if (!text) {
    return undefined;
  }
  try {
    return JSON.parse(text) as unknown;
  } catch {
    return text;
  }
}

interface Problem {
  orderNo?: string;
  code?: string;
  detail?: string;
  errors?: FieldError[];
  reasons?: string[];
  skuId?: number;
  skuName?: string;
}

function asProblem(body: unknown): Problem | undefined {
  if (typeof body !== 'object' || body === null) {
    return undefined;
  }
  const b = body as Record<string, unknown>;
  return {
    orderNo: typeof b.orderNo === 'string' ? b.orderNo : undefined,
    code: typeof b.code === 'string' ? b.code : undefined,
    detail: typeof b.detail === 'string' ? b.detail : undefined,
    reasons: Array.isArray(b.reasons) ? b.reasons.filter((v): v is string => typeof v === 'string') : undefined,
    errors: Array.isArray(b.errors) ? (b.errors as FieldError[]) : undefined,
    skuId: typeof b.skuId === 'number' ? b.skuId : undefined,
    skuName: typeof b.skuName === 'string' ? b.skuName : undefined,
  };
}

export function parseRetryAfter(value: string | null): number | undefined {
  if (!value) {
    return undefined;
  }
  const seconds = Number(value);
  return Number.isFinite(seconds) && seconds > 0 ? seconds : undefined;
}

function defaultMessage(status: number): string {
  if (status === 401) return '请先登录';
  if (status === 403) return '没有权限';
  if (status === 404) return '找不到这个内容';
  if (status === 405) return '请求方式不对';
  if (status === 429) return '操作太频繁，请稍后再试';
  if (status >= 500) return '服务暂时不可用，请稍后再试';
  return `请求失败（HTTP ${status}）`;
}

/** Retry-After 再长，前端也最多等这么久再试。 */
export const MAX_RETRY_AFTER_SECONDS = 10;

/**
 * 「过一会儿可以再试」：503 带 Retry-After（docs/api.md）。依赖暂时不可用是 SERVICE_BUSY，
 * 异步请求超时是 ASYNC_TIMEOUT，前端都一样对待，只看状态码和响应头，不按 code 一个个列。
 * 不带 Retry-After 的 503（比如短信通道没配）当一般错误，不重试。
 *
 * 是这种错误就返回要等的秒数（不超过 10 秒），不是返回 undefined。
 */
export function retryLaterSeconds(error: unknown): number | undefined {
  if (!(error instanceof ApiError) || error.status !== 503 || error.retryAfterSeconds === undefined) {
    return undefined;
  }
  return Math.min(error.retryAfterSeconds, MAX_RETRY_AFTER_SECONDS);
}

/** 没收到响应（连不上、断网）。 */
export function isNetworkError(error: unknown): boolean {
  return error instanceof ApiError && error.status === 0;
}

/** 把 400 的 errors 里某个字段的提示找出来。 */
export function fieldMessage(error: unknown, field: string): string | undefined {
  if (!(error instanceof ApiError)) {
    return undefined;
  }
  return error.fieldErrors.find((e) => e.field === field)?.message;
}

export function errorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    return error.message;
  }
  if (error instanceof Error) {
    return error.message;
  }
  return '出错了，请稍后再试';
}
