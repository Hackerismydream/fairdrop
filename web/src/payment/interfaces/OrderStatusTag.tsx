import { Tag } from 'antd';
import { useSkin } from '../../theme/SkinContext';
import type { OrderView } from '../domain/order';

export function OrderStatusTag({ order }: { order: OrderView }) {
  const c = useSkin().skin.copy.payment;
  return <Tag color={{ PAID: 'success', CLOSED: 'default', PENDING_PAYMENT: 'gold' }[order.status]}>{c.status[order.status]}</Tag>;
}
