import { useEffect, useRef } from 'react';
import { useSession } from '../../auth/useSession';
import { LinkButton } from '../../components/LinkButton';
import { ErrorState } from '../../components/PageStates';
import { useServerNow } from '../../lib/serverClock';
import { useSkin } from '../../theme/SkinContext';
import { useChannelReceipts, useOrders } from '../queries';
import { orderPath, payable } from '../domain/order';
import { OrderStatusTag } from './OrderStatusTag';
import './orders.css';

interface DrawOrderProps {
  dropId: number;
  outcome: 'WON' | 'WAITLIST' | 'LOST' | 'EXCLUDED';
  schemaVersion: number;
  recheckWaitlist?: () => void;
}

/** 抽签卡保留原始结果，本组件只展示已经发出的中签或递补订单。 */
export function DrawOrder({ dropId, outcome, schemaVersion, recheckWaitlist }: DrawOrderProps) {
  if (schemaVersion !== 2 || (outcome !== 'WON' && outcome !== 'WAITLIST')) return null;
  // v1 永远不会发单；v2 公布和发单之间有一次扫描的间隔。
  const pollEmptyMs = outcome === 'WON' ? 3000 : 15000;
  return <IssuedOrder dropId={dropId} pollEmptyMs={pollEmptyMs} recheckWaitlist={outcome === 'WAITLIST' ? recheckWaitlist : undefined} />;
}

function IssuedOrder({ dropId, pollEmptyMs, recheckWaitlist }: {
  dropId: number; pollEmptyMs: number; recheckWaitlist?: () => void;
}) {
  const q = useOrders(1, dropId, pollEmptyMs);
  const receipts = useChannelReceipts(useSession().me?.id);
  const now = useServerNow();
  const c = useSkin().skin.copy.payment;
  const order = q.data?.page.items.find(o => o.source !== 'FCFS');
  const lastOrderRead = useRef(0);
  useEffect(() => {
    if (!recheckWaitlist || order || !q.isSuccess) return;
    // 首屏已读取本人结果。后续订单轮询仍未发现递补时，再查本人结果是否已转为 LOST。
    const previous = lastOrderRead.current;
    lastOrderRead.current = q.dataUpdatedAt;
    if (previous && previous !== q.dataUpdatedAt) recheckWaitlist();
  }, [order, q.dataUpdatedAt, q.isSuccess, recheckWaitlist]);
  if (q.isError) return <ErrorState error={q.error} onRetry={() => void q.refetch()} />;
  if (!order) return null;
  const accepted = receipts.some(r => r.orderNo === order.orderNo && r.accepted);
  return <div className="fd-order-actions"><OrderStatusTag order={order} />
    {order.source === 'BACKFILL' && <span>{c.backfillRound(order.slotRound!)}</span>}
    <LinkButton to={orderPath(order.orderNo)}>{import.meta.env.DEV && !accepted && payable(order, now) ? c.go : c.view}</LinkButton>
  </div>;
}
