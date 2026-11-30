import type { ReactNode } from 'react';
import { Navigate, useLocation } from 'react-router';
import { Button, Result, Spin } from 'antd';
import { useSession } from './useSession';
import { sessionExpired } from '../api/session';
import { loginPath } from '../lib/redirect';
import { ErrorState } from '../components/PageStates';

/** 没登录就去登录页，登录后回到这里。 */
export function RequireLogin({ children }: { children: ReactNode }) {
  const { loggedIn } = useSession();
  const location = useLocation();
  if (!loggedIn) {
    return <Navigate to={loginPath(location.pathname + location.search, sessionExpired())} replace />;
  }
  return children;
}

/** 管理端：前端只是不展示，真正的权限检查在后端（/api/admin 一律要求 ADMIN）。 */
export function RequireAdmin({ children }: { children: ReactNode }) {
  const session = useSession();
  const location = useLocation();
  if (!session.loggedIn) {
    return <Navigate to={loginPath(location.pathname + location.search, sessionExpired())} replace />;
  }
  if (session.meLoading) {
    return (
      <div className="fd-center">
        <Spin size="large" description="正在确认账号权限" />
      </div>
    );
  }
  if (session.meError) {
    // 取用户信息失败（比如 503）：不知道是不是管理员，不能显示「需要管理员权限」
    return (
      <div className="fd-center">
        <ErrorState title="服务繁忙，稍后再试" error={session.meError} onRetry={session.retryMe} />
      </div>
    );
  }
  if (!session.isAdmin) {
    return (
      <Result
        status="403"
        title="需要管理员权限"
        subTitle="当前账号是普通用户。退出后用管理员账号登录（dev 种子数据里的管理员手机号是 13800000000）。"
        extra={
          <Button
            type="primary"
            onClick={() => {
              void session.logout();
            }}
          >
            退出登录
          </Button>
        }
      />
    );
  }
  return children;
}
