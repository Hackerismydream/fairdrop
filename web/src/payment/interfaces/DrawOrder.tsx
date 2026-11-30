import { LinkButton } from '../../components/LinkButton';
import { ErrorState } from '../../components/PageStates';
import { useServerNow } from '../../lib/serverClock';
import { useSkin } from '../../theme/SkinContext';
import { useOrders } from '../queries';
import { orderPath, payable } from '../domain/order';
import { OrderStatusTag } from './OrderStatusTag';
import './orders.css';

interface DrawOrderProps {
  dropId: number;
  outcome: 'WON' | 'WAITLIST' | 'LOST' | 'EXCLUDED';
  schemaVersion: number;
}

/** 抽签卡保留原始结果，本组件只展示已经发出的中签或递补订单。 */
export function DrawOrder({ dropId, outcome, schemaVersion }: DrawOrderProps) {
  if (outcome !== 'WON' && outcome !== 'WAITLIST') return null;
  // v1 永远不会发单；v2 公布和发单之间有一次扫描的间隔。
  const pollEmptyMs = schemaVersion === 1 ? false : outcome === 'WON' ? 3000 : 15000;
  return <IssuedOrder dropId={dropId} pollEmptyMs={pollEmptyMs} />;
}

function IssuedOrder({ dropId, pollEmptyMs }: { dropId: number; pollEmptyMs: number | false }) {
  const q = useOrders(1, dropId, pollEmptyMs);
  const now = useServerNow();
  const c = useSkin().skin.copy.payment;
  if (q.isError) return <ErrorState error={q.error} onRetry={() => void q.refetch()} />;
  const order = q.data?.page.items.find(o => o.source !== 'FCFS');
  if (!order) return null;
  return <div className="fd-order-actions"><OrderStatusTag order={order} />
    {order.source === 'BACKFILL' && <span>{c.backfillRound(order.slotRound!)}</span>}
    <LinkButton to={orderPath(order.orderNo)}>{import.meta.env.DEV && payable(order, now) ? c.go : c.view}</LinkButton>
  </div>;
}
