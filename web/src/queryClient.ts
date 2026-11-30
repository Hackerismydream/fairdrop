import { QueryClient } from '@tanstack/react-query';
import { isNetworkError, retryLaterSeconds } from './api/client';

/** 查询最多自动重试几次。 */
const MAX_QUERY_RETRIES = 2;

/**
 * 查询失败要不要自动重试：只重试「503 带 Retry-After」（服务端说过一会儿可以再试）和网络错误（没收到响应）。
 * 4xx、500、不带 Retry-After 的 503 都不重试：重试也是同样的回答，或者服务端没说可以再试。
 */
export function shouldRetryQuery(failureCount: number, error: unknown): boolean {
  return failureCount < MAX_QUERY_RETRIES && (retryLaterSeconds(error) !== undefined || isNetworkError(error));
}

/** 重试前等多久：503 按 Retry-After（最多 10 秒）；网络错误照 TanStack Query 默认的指数退避。 */
export function queryRetryDelay(failureCount: number, error: unknown): number {
  const seconds = retryLaterSeconds(error);
  if (seconds !== undefined) {
    return seconds * 1000;
  }
  return Math.min(1000 * 2 ** failureCount, 30_000);
}

export function createQueryClient(): QueryClient {
  return new QueryClient({
    defaultOptions: {
      queries: {
        retry: shouldRetryQuery,
        retryDelay: queryRetryDelay,
        refetchOnWindowFocus: false,
        staleTime: 5_000,
      },
      // 写操作不自动重试：503 只说明这次可能没生效，同样的请求再发一遍不一定安全。
      // 登记是例外（重试安全），在登记面板里单独处理，见 RegisterPanel
      mutations: { retry: false },
    },
  });
}
