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
  isAdmin: boolean;
  logout: () => Promise<void>;
}

/** 当前登录状态。token 在 sessionStorage 里；用户信息走 GET /api/users/me。 */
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
    isAdmin: me?.role === 'ADMIN',
    logout,
  };
}
