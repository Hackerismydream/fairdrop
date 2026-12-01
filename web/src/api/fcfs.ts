import { api, apiRequest } from './client';
export interface Sku {
  skuId: number;
  skuName: string;
  priceCents: number;
  quantity: number;
  soldOut: boolean;
}
export interface Sale {
  saleId: number;
  opensAt: string;
  closesAt: string;
  phase: 'UPCOMING' | 'OPEN' | 'CLOSED' | 'CANCELLED';
  skus: Sku[];
}
export interface Failure {
  orderNo: string;
  skuName: string;
  reason?: 'OVERSOLD' | 'HAS_ORDER' | 'RESERVATION_LOST';
}
export interface MyFcfs {
  rejected: Failure[];
  compensated: Failure[];
}
export interface Purchase {
  result: 'PURCHASED' | 'PROCESSING';
  skuId: number;
  orderNo: string;
}
export interface Order {
  orderNo: string;
  status: 'PENDING_PAYMENT' | 'PAID' | 'CLOSED';
}
export interface Orders {
  pending: { orderNo: string; status: 'CREATING' }[];
  page: { items: Order[] };
}
export interface AdminSku {
  skuId: number;
  restockQty: number;
  quantity: number;
  liveOrders: number;
  reservations: { reserved?: number; confirmed?: number; persisting?: number };
  buckets: { stockBucket: string; initial: number; remaining?: number }[];
}
export interface AdminSale extends Omit<Sale, 'skus'> {
  status: 'ACTIVE' | 'SETTLED';
  warmedAt?: string;
  skus: AdminSku[];
  deadLetters: number | null;
  manualItems: { skuId: number; reason: string; orderNos: string[]; losses: Record<string, string>; expected: number; actual: number }[];
  transfers: { done: number; started: number };
  reconcileRuns: { action: string; skuId: number; diff: number; createdAt: string; reason?: string }[];
  settleBlockedBy?: string;
}
export interface Dashboard {
  backfillFinished: boolean;
  creationBlockedBy?: 'DROP_HAS_NO_PRICE';
  backfillDeadline?: string;
  sellable: {
    skuId: number;
    skuName: string;
    released: number;
    restocked: number;
    liveOrders: number;
    sellable: number;
  }[];
  sales: AdminSale[];
}
export const fcfs = {
  sale: (id: number, signal: AbortSignal) =>
    api.get<{ sale?: Sale; serverTime: string }>(`/api/drops/${id}/fcfs`, signal),
  me: (id: number, signal: AbortSignal) => api.get<MyFcfs>(`/api/drops/${id}/fcfs/me`, signal),
  orders: (id: number, signal: AbortSignal) => api.get<Orders>(`/api/orders/me?dropId=${id}`, signal),
  async buy(id: number, skuId: number, signal: AbortSignal) {
    return (
      await apiRequest<Purchase>(`/api/drops/${id}/fcfs/purchases`, { method: 'POST', body: { skuId }, signal })
    ).data;
  },
};
