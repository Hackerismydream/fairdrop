import { api } from '../../api/client';
import { recordServerTime } from '../../lib/serverClock';
import type { AdminOrders, Backfill, MyOrders, OrderStatus, OrderView, PaymentView } from '../domain/order';

export async function myOrders(page: number, dropId?: number, signal?: AbortSignal) {
  const sent = Date.now();
  const params = new URLSearchParams({ page: String(page), size: '10' });
  if (dropId !== undefined) params.set('dropId', String(dropId));
  const result = await api.get<MyOrders>('/api/orders/me?' + params.toString(), signal);
  const sample = result.page.items[0];
  if (sample && !signal?.aborted) recordServerTime(sample.serverTime, sent, Date.now());
  return result;
}
const base = (no: string) => '/api/orders/' + encodeURIComponent(no);
export async function myOrder(no: string, signal?: AbortSignal) {
  const sent = Date.now();
  const order = await api.get<OrderView>(base(no), signal);
  if (!signal?.aborted) recordServerTime(order.serverTime, sent, Date.now());
  return order;
}
export const startPayment = (no: string) => api.post<PaymentView>(base(no) + '/payments');
export const forfeit = (no: string) => api.post<OrderView>(base(no) + '/forfeit');
export const succeed = (no: string) => api.post<{channelTxnId: string}>('/api/mock-channel/payments/' + encodeURIComponent(no) + '/succeed');
export const adminOrders = (id: number, status: OrderStatus | '', page: number, signal?: AbortSignal) =>
  api.get<AdminOrders>(`/api/admin/drops/${id}/orders?page=${page}&size=10` + (status ? '&status=' + status : ''), signal);
export const backfill = (id: number, signal?: AbortSignal) => api.get<Backfill>(`/api/admin/drops/${id}/backfill`, signal);
