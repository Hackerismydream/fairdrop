import { useSyncExternalStore } from 'react';

// 支付号与订单的对应关系属于本标签页的本人。201 建立关联，202 才阻止该单的后续写操作。
interface ChannelReceipt { paymentNo: string; orderNo?: string; accepted: boolean }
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
    if (!Array.isArray(parsed)) return [];
    const items: ChannelReceipt[] = [];
    for (const r of parsed as unknown[]) {
      if (!r || typeof r !== 'object' || !('paymentNo' in r) || typeof r.paymentNo !== 'string') continue;
      const orderNo = 'orderNo' in r ? r.orderNo : undefined;
      if (orderNo !== undefined && typeof orderNo !== 'string') continue;
      // 旧版本只在渠道已受理时写记录。
      const accepted = 'accepted' in r ? r.accepted : true;
      if (typeof accepted === 'boolean') items.push({ paymentNo: r.paymentNo, orderNo, accepted });
    }
    return items;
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
export function rememberPayment(userId: number, payment: ChannelReceipt) {
  const items = receipts(read(userId));
  const existing = items.find(r => r.paymentNo === payment.paymentNo);
  save(userId, [...items.filter(r => r.paymentNo !== payment.paymentNo), {
    paymentNo: payment.paymentNo,
    orderNo: existing?.orderNo ?? payment.orderNo,
    accepted: payment.accepted || existing?.accepted === true,
  }]);
}
export function forgetSettledOrder(userId: number, orderNo: string) {
  const items = receipts(read(userId));
  if (items.some(r => r.orderNo === orderNo)) save(userId, items.filter(r => r.orderNo !== orderNo));
}
