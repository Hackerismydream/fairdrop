/** 登录后跳回的地址只接受站内路径，防止 ?redirect=https://别的网站 或 //别的网站。 */
export function safeRedirect(value: string | null | undefined): string {
  if (!value || !value.startsWith('/') || value.startsWith('//') || value.startsWith('/\\')) {
    return '/';
  }
  return value;
}

/** 登录页地址，登录后回到 from。 */
export function loginPath(from: string, expired = false): string {
  return `/login?${expired ? 'expired=1&' : ''}redirect=${encodeURIComponent(from)}`;
}
