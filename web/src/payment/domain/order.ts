import type { PageResult } from '../../api/types';

export type OrderStatus = 'PENDING_PAYMENT' | 'PAID' | 'CLOSED';
export type OrderSource = 'DRAW' | 'BACKFILL' | 'FCFS';

export interface OrderView {
  orderNo: string;
  dropId: number;
  dropTitle: string;
  skuId: number;
  skuName: string;
  source: OrderSource;
  slotRound?: number;
  amountCents: number;
  status: OrderStatus;
  expireAt: string;
  paidAt?: string;
  closedAt?: string;
  closeReason?: 'TIMEOUT' | 'FORFEIT';
  backfillDeadline?: string;
  serverTime: string;
}

export interface PendingOrder {
  orderNo: string;
  dropId: number;
  dropTitle: string;
  skuId: number;
  skuName: string;
  acceptedAt: string;
  status: 'CREATING';
}

export interface MyOrders { pending: PendingOrder[]; page: PageResult<OrderView> }
export interface PaymentView { paymentNo: string; amountCents: number; expireAt: string; cashierPath: string }
export interface AdminOrder extends OrderView {
  userId: number;
  slotNo?: number;
  bucketRank?: number;
  payments: { paymentNo: string; status: 'CREATED' | 'SUCCEEDED'; notifiedAt?: string }[];
  refunds: { refundNo: string; status: 'PENDING' | 'SUCCEEDED'; reason: string; attempts: number }[];
}
export interface AdminOrders {
  counts: Record<OrderStatus, number>;
  refunds: { pending: number; succeeded: number; stuck: number };
  page: PageResult<AdminOrder>;
}
export interface Bucket {
  bucketKey: string;
  skuName: string;
  quota: number;
  lastRank: number;
  nextRank: number;
  exhaustedAt?: string;
  exhaustedReason?: 'WAITLIST_EXHAUSTED' | 'DEADLINE_PASSED';
  released: number;
  slots: { slotNo: number; slotCount: number; round: number; status: OrderStatus | 'RELEASED' }[];
}
export interface Backfill { issuedAt: string; backfillDeadline: string; deadLetters: number; buckets: Bucket[] }

export const orderPath = (no: string) => '/orders/' + encodeURIComponent(no);
export const yuan = (cents: number) => '¥' + (cents / 100).toFixed(2);
export const slotRange = (start: number, count: number) => count === 1 ? String(start) : `${start}–${start + count - 1}`;
export const payable = (order: OrderView, now: number) =>
  order.status === 'PENDING_PAYMENT' && order.amountCents > 0 && Date.parse(order.expireAt) > now;
// Payment timestamps always include an offset. Display every deadline in the business timezone.
const clock = new Intl.DateTimeFormat('sv-SE', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
});
export const paymentTime = (stamp: string) => clock.format(new Date(stamp));
