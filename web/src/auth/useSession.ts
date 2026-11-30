import { useSyncExternalStore } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { fetchMe, logout as logoutApi, queryKeys } from '../api/endpoints';
import { clearToken, getToken, subscribeToken } from '../api/session';
import type { Me } from '../api/types';

export interface Session {
  token: string | null;
  loggedIn: boolean;
  me: Me | undefined;
  meLoading: boolean;
  /**
   * 取用户信息（/api/users/me）失败、手上也没有之前取到的：比如 Redis 超时回 503。这时不知道是不是管理员、
   * 有没有实名，页面要显示「服务繁忙」和重试，不能当成普通用户、没实名。401 不会到这里：token 已经清掉，算没登录。
   */
  meError: unknown;
  /** 重新取用户信息，给「重试」按钮用 */
  retryMe: () => void;
  /** 正在重新取用户信息 */
  meRetrying: boolean;
  isAdmin: boolean;
  logout: () => Promise<void>;
}

/**
 * 当前登录状态。token 在 sessionStorage 里；用户信息走 GET /api/users/me。
 * 登录态只看本地有没有 token，只有 401 才清 token：/me 回 503 之类的错误不算退出登录，见 meError。
 */
export function useSession(): Session {
  const token = useSyncExternalStore(subscribeToken, getToken, () => null);
  const queryClient = useQueryClient();
  const meQuery = useQuery({
    queryKey: queryKeys.me,
    queryFn: ({ signal }) => fetchMe(signal),
    enabled: token !== null,
    staleTime: 60_000,
  });
  const me = token ? meQuery.data : undefined;
  const meError = token && me === undefined && meQuery.isError ? meQuery.error : undefined;
  const { refetch } = meQuery;

  const logout = async () => {
    try {
      await logoutApi();
    } catch {
      // 登出失败（比如 token 已经过期）也照样清掉本地的
    }
    clearToken();
    queryClient.removeQueries({ queryKey: queryKeys.me });
    queryClient.removeQueries({ queryKey: queryKeys.myRegistrations });
    queryClient.removeQueries({ queryKey: ['eligibility'] });
    queryClient.removeQueries({ queryKey: ['admin'] });
  };

  return {
    token,
    loggedIn: token !== null,
    me,
    meLoading: token !== null && meQuery.isPending,
    meError,
    retryMe: () => void refetch(),
    meRetrying: meError !== undefined && meQuery.isFetching,
    isAdmin: me?.role === 'ADMIN',
    logout,
  };
}
