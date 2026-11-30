import { useSyncExternalStore } from 'react';
import { useQuery } from '@tanstack/react-query';
import { getSessionVersion, subscribeToken } from '../api/session';
import type { MyOrders, OrderStatus, OrderView } from './domain/order';
import { adminOrders, backfill, myOrder, myOrders } from './infrastructure/orderApi';

export { useChannelReceipts, rememberPayment, forgetSettledOrder } from './infrastructure/channelReceipts';
export { forfeit, startPayment, succeed } from './infrastructure/orderApi';

export const usePaymentScope = () => useSyncExternalStore(subscribeToken, getSessionVersion);
export const paymentKeys = (scope: number) => ['payment', scope] as const;

export function useOrders(page = 1, dropId?: number, pollEmptyMs: number | false = false) {
  const scope = usePaymentScope();
  return useQuery<MyOrders>({
    queryKey: [...paymentKeys(scope), 'list', dropId ?? null, page],
    gcTime: 0,
    refetchOnReconnect: q => q.state.status !== 'error',
    refetchOnWindowFocus: q => q.state.status !== 'error',
    queryFn: ({ signal }) => myOrders(page, dropId, signal),
    refetchInterval: q => {
      const data = q.state.data;
      if (q.state.status === 'error' || !data) return false;
      if (pollEmptyMs && !data.page.items.some(o => o.source !== 'FCFS')) return pollEmptyMs;
      if (data.pending.length || data.page.items.some(o => o.status === 'PENDING_PAYMENT')) return 3000;
      return false;
    },
  });
}
export function useOrder(no?: string) {
  const scope = usePaymentScope();
  return useQuery<OrderView>({
    queryKey: [...paymentKeys(scope), 'order', no],
    gcTime: 0,
    refetchOnReconnect: q => q.state.status !== 'error',
    queryFn: ({ signal }) => myOrder(no!, signal), enabled: !!no,
    refetchInterval: q => q.state.status !== 'error' && q.state.data?.status === 'PENDING_PAYMENT' ? 3000 : false,
  });
}

export function useAdminOrders(id: number, status: OrderStatus | '', page: number) {
  const scope = usePaymentScope();
  return useQuery({
    queryKey: ['admin', 'payment', scope, id, 'orders', status, page],
    gcTime: 0,
    queryFn: ({ signal }) => adminOrders(id, status, page, signal),
  });
}

export function useBackfill(id: number) {
  const scope = usePaymentScope();
  return useQuery({
    queryKey: ['admin', 'payment', scope, id, 'backfill'],
    gcTime: 0,
    queryFn: ({ signal }) => backfill(id, signal),
  });
}
