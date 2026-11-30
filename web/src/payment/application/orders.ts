import type { MyOrders } from '../domain/order';

/** Pending acknowledgements can precede a persisted page. A persisted row always wins. */
export function pendingForDisplay({ pending, page }: MyOrders) {
  const seen = new Set(page.items.map(order => order.orderNo));
  return pending.filter(order => {
    if (seen.has(order.orderNo)) return false;
    seen.add(order.orderNo);
    return true;
  });
}
