// 管理端顶部导航：三个入口，以及当前页面算哪一个。

import { csText } from '../skins/copy/cs';
export const ADMIN_NAV = [
  { to: '/admin/cs', label: csText.admin },
  { to: '/admin/drops', label: '发售' },
  { to: '/admin/pickup', label: '核销' },
  { to: '/admin/stores', label: '门店' },
  { to: '/admin/readiness', label: '开抽检查' },
] as const;

/** 当前页面属于哪个导航项。某场发售的开抽检查（/admin/drops/7/readiness）算「开抽检查」，不算「发售」。 */
export function activeAdminNav(pathname: string): string | undefined {
  if (pathname === '/admin/readiness' || /^\/admin\/drops\/[^/]+\/readiness\/?$/.test(pathname)) {
    return '/admin/readiness';
  }
  return ADMIN_NAV.find((item) => pathname === item.to || pathname.startsWith(`${item.to}/`))?.to;
}
