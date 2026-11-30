import { LinkButton } from '../../components/LinkButton';
import { ErrorState } from '../../components/PageStates';
import { useServerNow } from '../../lib/serverClock';
import { useSkin } from '../../theme/SkinContext';
import { useOrders } from '../queries';
import { orderPath, payable } from '../domain/order';
import { OrderStatusTag } from './OrderStatusTag';
import './orders.css';

/** The draw card owns the original outcome. Show only an issued DRAW/BACKFILL order here. */
export function DrawOrder({ dropId, outcome }: { dropId: number; outcome: 'WON' | 'WAITLIST' | 'LOST' | 'EXCLUDED' }) {
  if (outcome !== 'WON' && outcome !== 'WAITLIST') return null;
  return <IssuedOrder dropId={dropId} waitlist={outcome === 'WAITLIST'} />;
}

function IssuedOrder({ dropId, waitlist }: { dropId: number; waitlist: boolean }) {
  const q = useOrders(1, dropId, waitlist);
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
