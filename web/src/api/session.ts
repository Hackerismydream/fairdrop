// 登录 token 只放 sessionStorage：关掉标签页就没了，不跨标签页共享。
// 隐私模式、禁用存储时读写会抛异常，这里吞掉，当作没登录。

const TOKEN_KEY = 'fairdrop.token';

// 路由守卫和 401 回调可能同时跳转，两者都需要知道这次退出的原因。
let expired = false;
export function sessionExpired(): boolean {
  return expired;
}

type Listener = () => void;
const listeners = new Set<Listener>();

export function getToken(): string | null {
  try {
    return window.sessionStorage.getItem(TOKEN_KEY);
  } catch {
    return null;
  }
}

export function setToken(token: string): void {
  expired = false;
  try {
    window.sessionStorage.setItem(TOKEN_KEY, token);
  } catch {
    // 存不进去也照样能用到刷新页面为止
  }
  emit();
}

export function clearToken(reason?: 'expired'): void {
  expired = reason === 'expired';
  try {
    window.sessionStorage.removeItem(TOKEN_KEY);
  } catch {
    // 同上
  }
  emit();
}

export function subscribeToken(listener: Listener): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

let version = 0;
export const getSessionVersion = () => version;

function emit() {
  version++;
  listeners.forEach((l) => l());
}
