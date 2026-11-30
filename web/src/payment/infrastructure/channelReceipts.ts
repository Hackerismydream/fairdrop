import { useSyncExternalStore } from 'react';

// 只在当前标签页保存已受理的支付。用本人 ID 分区，重新登录后仍能核对，不持久化登录凭据。
interface ChannelReceipt { paymentNo: string; orderNo?: string }
const listeners = new Set<() => void>();
const fallback = new Map<number, string>();
const key = (userId: number) => 'fairdrop.accepted-payments.' + userId;

function read(userId: number): string {
  try {
    return fallback.get(userId) ?? sessionStorage.getItem(key(userId)) ?? '[]';
  } catch {
    return fallback.get(userId) ?? '[]';
  }
}
function receipts(raw: string): ChannelReceipt[] {
  try {
    const parsed: unknown = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed.filter((r: unknown): r is ChannelReceipt =>
      typeof r === 'object' && r !== null && 'paymentNo' in r && typeof r.paymentNo === 'string' &&
      (!('orderNo' in r) || typeof r.orderNo === 'string')) : [];
  } catch {
    return [];
  }
}
function save(userId: number, entries: ChannelReceipt[]) {
  const json = JSON.stringify(entries);
  try {
    if (entries.length) sessionStorage.setItem(key(userId), json);
    else sessionStorage.removeItem(key(userId));
    fallback.delete(userId);
  } catch {
    fallback.set(userId, json);
  }
  for (const listener of listeners) listener();
}
function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}
export function useChannelReceipts(userId?: number) {
  const raw = useSyncExternalStore(subscribe, () => userId === undefined ? '[]' : read(userId));
  return receipts(raw);
}
export function rememberAcceptance(userId: number, paymentNo: string, orderNo?: string) {
  const items = receipts(read(userId)).filter(r => r.paymentNo !== paymentNo);
  save(userId, [...items, { paymentNo, orderNo }]);
}
export function forgetSettledOrder(userId: number, orderNo: string) {
  const items = receipts(read(userId));
  if (items.some(r => r.orderNo === orderNo)) save(userId, items.filter(r => r.orderNo !== orderNo));
}
