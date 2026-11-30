// 登录 token 只放 sessionStorage：关掉标签页就没了，不跨标签页共享。
// 隐私模式、禁用存储时读写会抛异常，这里吞掉，当作没登录。

const TOKEN_KEY = 'fairdrop.token';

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
  try {
    window.sessionStorage.setItem(TOKEN_KEY, token);
  } catch {
    // 存不进去也照样能用到刷新页面为止
  }
  emit();
}

export function clearToken(): void {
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
