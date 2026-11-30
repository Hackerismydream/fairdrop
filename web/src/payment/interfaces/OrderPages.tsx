import { useState } from 'react';
import { Alert, Button, Modal, Pagination, Tag } from 'antd';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { Link, useLocation, useNavigate, useParams } from 'react-router';
import { ApiError, errorMessage } from '../../api/client';
import { getSessionVersion } from '../../api/session';
import { EmptyState, ErrorState, LoadingCards } from '../../components/PageStates';
import { LinkButton } from '../../components/LinkButton';
import { serverNow, useServerNow } from '../../lib/serverClock';
import { formatCountdown } from '../../lib/time';
import { useDocumentTitle } from '../../lib/useDocumentTitle';
import { useSkin } from '../../theme/SkinContext';
import { pendingForDisplay } from '../application/orders';
import { forfeit, startPayment, succeed, paymentKeys, useOrder, useOrders, usePaymentScope } from '../queries';
import { orderPath, payable, paymentTime, yuan, type OrderView } from '../domain/order';
import { OrderStatusTag } from './OrderStatusTag';
import './orders.css';

function Amount({ cents }: { cents: number }) {
  const { skin } = useSkin();
  return <strong className="fd-order-amount">{cents === 0 ? skin.copy.payment.free : yuan(cents)}</strong>;
}
function Remaining({ order, now }: { order: OrderView; now: number }) {
  const c = useSkin().skin.copy.payment;
  if (order.status !== 'PENDING_PAYMENT') return null;
  const ms = Date.parse(order.expireAt) - now;
  return <span className="fd-order-clock">{ms > 0 ? c.remaining + ' ' + formatCountdown(Math.ceil(ms / 1000) * 1000) : c.expired}</span>;
}
export function OrdersPage() {
  const c = useSkin().skin.copy.payment;
  useDocumentTitle(c.orders);
  const [page, setPage] = useState(1);
  const query = useOrders(page);
  const now = useServerNow();
  const data = query.data;
  const pending = data ? pendingForDisplay(data) : [];
  return <div className="fd-page fd-narrow"><h1 className="fd-page-title">{c.orders}</h1>
    {query.isError ? <ErrorState error={query.error} onRetry={() => void query.refetch()} /> : !data ? <LoadingCards /> : <>
      {pending.map(p => <article className="fd-card fd-order-card" key={p.orderNo}>
        <div><Tag color="processing">{c.pending}</Tag><h2>{p.dropTitle}</h2><p>{p.skuName}</p><small>{c.number} {p.orderNo}</small></div>
        <span className="fd-muted">{c.accepted} {paymentTime(p.acceptedAt)}</span>
      </article>)}
      {data.page.items.map(o => <article className="fd-card fd-order-card" key={o.orderNo}>
        <div><OrderStatusTag order={o} /><h2><Link to={orderPath(o.orderNo)}>{o.dropTitle}</Link></h2>
        <p>{o.skuName} · {c.source[o.source]}</p><small>{c.number} {o.orderNo}</small></div>
        <div className="fd-order-side"><Amount cents={o.amountCents} /><Remaining order={o} now={now} />
          <LinkButton to={orderPath(o.orderNo)}>{import.meta.env.DEV && payable(o, now) ? c.go : c.view}</LinkButton>
        </div></article>)}
      {!pending.length && !data.page.total && <EmptyState title={c.empty} />}
      <Pagination current={page} pageSize={data.page.size} total={data.page.total} hideOnSinglePage showSizeChanger={false} onChange={setPage} />
    </>}
  </div>;
}

export function OrderPage() {
  const { orderNo = '' } = useParams();
  const c = useSkin().skin.copy.payment;
  useDocumentTitle(c.detail);
  const query = useOrder(orderNo);
  const scope = usePaymentScope();
  const client = useQueryClient();
  const navigate = useNavigate();
  const now = useServerNow();
  const [confirm, setConfirm] = useState(false);
  const refresh = () => void client.invalidateQueries({ queryKey: paymentKeys(scope) });
  const pay = useMutation({ mutationFn: () => startPayment(orderNo), onError: refresh });
  const giveUp = useMutation({ mutationFn: () => forfeit(orderNo), onSettled: refresh });
  const o = query.data;
  if (query.isError) return <ErrorState error={query.error} title={query.error instanceof ApiError && query.error.status === 404 ? c.noOrder : undefined} onRetry={() => void query.refetch()} />;
  if (!o) return <LoadingCards />;
  const pending = o.status === 'PENDING_PAYMENT';
  const busy = giveUp.isPending || pay.isPending;
  return <div className="fd-page fd-narrow">
    <div className="fd-page-head"><h1 className="fd-page-title">{c.detail}</h1><Link to="/me/orders">{c.orders}</Link></div>
    <section className="fd-card fd-section fd-order-detail"><OrderStatusTag order={o} />
      <h2>{o.dropTitle}</h2><p>{o.skuName} · {c.source[o.source]}</p>
      {o.source === 'BACKFILL' && <p>{c.backfillRound(o.slotRound!)}</p>}
      <div><span className="fd-muted">{c.amount}</span><Amount cents={o.amountCents} /></div>
      <dl className="fd-order-facts"><dt>{c.number}</dt><dd>{o.orderNo}</dd>
        <dt>{c.expire}</dt><dd>{paymentTime(o.expireAt)}</dd>
        {o.paidAt && <><dt>{c.paidAt}</dt><dd>{paymentTime(o.paidAt)}</dd></>}
        {o.closedAt && <><dt>{c.closedAt}</dt><dd>{paymentTime(o.closedAt)} · {o.closeReason && c.closeReason[o.closeReason]}</dd></>}
        {o.backfillDeadline && <><dt>{c.deadline}</dt><dd>{paymentTime(o.backfillDeadline)}</dd></>}
      </dl>
      <Remaining order={o} now={now} />
      {pending && <div className="fd-order-actions">
        {import.meta.env.DEV ? <Button type="primary" disabled={!payable(o, now) || busy} loading={pay.isPending}
          onClick={() => {
            if (!payable(o, serverNow())) { refresh(); return; }
            pay.mutate(undefined, { onSuccess: p => {
              if (scope === getSessionVersion()) void navigate(p.cashierPath, { state: { orderNo } });
            } });
          }}>{c.go}</Button> : <span>{c.noCashier}</span>}
        <Button disabled={busy || !payable(o, now)} onClick={() => setConfirm(true)}>{c.forfeit}</Button>
      </div>}
      {(pay.error || giveUp.error) && <Alert type="error" showIcon title={errorMessage(pay.error || giveUp.error)} />}
    </section>
    <Modal open={confirm && pending} title={c.forfeit} okText={c.confirm} cancelText={c.cancel} confirmLoading={giveUp.isPending}
      okButtonProps={{ danger: true, disabled: !payable(o, now) }} onCancel={() => setConfirm(false)}
      onOk={() => {
        if (!payable(o, serverNow())) { setConfirm(false); refresh(); return; }
        giveUp.mutate(undefined, { onSuccess: updated => {
          client.setQueryData([...paymentKeys(scope), 'order', orderNo], updated);
          setConfirm(false);
        }, onError: () => setConfirm(false) });
      }}><p>{o.source === 'FCFS' ? c.fcfsWarning : c.forfeitWarning}</p></Modal>
  </div>;
}
export function CashierPage() {
  const { paymentNo = '' } = useParams();
  const c = useSkin().skin.copy.payment;
  useDocumentTitle(c.cashier);
  const state: unknown = useLocation().state;
  const no = state && typeof state === 'object' && 'orderNo' in state && typeof state.orderNo === 'string' ? state.orderNo : undefined;
  const query = useOrder(no);
  const now = useServerNow();
  const scope = usePaymentScope();
  const client = useQueryClient();
  const action = useMutation({ mutationFn: () => succeed(paymentNo), onSettled: () => {
    void client.invalidateQueries({ queryKey: paymentKeys(scope) });
  } });
  const order = query.data;
  let content;
  if (no && query.isError) {
    content = <ErrorState error={query.error} onRetry={() => void query.refetch()} />;
  } else if (no && !order) {
    content = <LoadingCards count={1} />;
  } else if (order && order.status !== 'PENDING_PAYMENT') {
    content = <OrderStatusTag order={order} />;
  } else if (order && !payable(order, now)) {
    content = <p>{c.expiredCashier}</p>;
  } else if (action.error instanceof ApiError && ['MOCK_EXPIRED', 'PAYMENT_NOT_FOUND'].includes(action.error.code ?? '')) {
    content = null; // The channel has rejected this payment number permanently.
  } else if (action.isSuccess) {
    content = <p role="status">{no ? c.sent : c.channelAccepted}</p>;
  } else {
    content = (
      <Button type="primary" loading={action.isPending} onClick={() => {
        if (!order || payable(order, serverNow())) action.mutate();
      }}>{c.success}</Button>
    );
  }
  return <div className="fd-page fd-narrow"><h1 className="fd-page-title">{c.cashier}</h1>
    <section className="fd-card fd-section fd-order-detail">
      <Alert type="info" showIcon title={c.demo} />
      <dl className="fd-order-facts"><dt>{c.paymentNo}</dt><dd>{paymentNo}</dd></dl>
      {order && !query.isError && <><h2>{order.dropTitle}</h2><p>{order.skuName}</p><Amount cents={order.amountCents} /></>}
      {content}
      {action.error && <Alert type="error" title={errorMessage(action.error)} />}
      <Link to={no ? orderPath(no) : '/me/orders'}>{no ? c.returnOrder : c.orders}</Link>
    </section></div>;
}
