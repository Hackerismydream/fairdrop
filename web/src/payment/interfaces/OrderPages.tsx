import { OrderPickup } from "../../pickup/PickupPages";
import { useEffect, useState } from 'react';
import { Alert, Button, Modal, Pagination, Tag } from 'antd';
import { useQueryClient } from '@tanstack/react-query';
import { Link, useLocation, useNavigate, useParams } from 'react-router';
import { ApiError, errorMessage } from '../../api/client';
import { useSession } from '../../auth/useSession';
import { usePaymentWrite } from './usePaymentWrite';
import { EmptyState, ErrorState, LoadingCards } from '../../components/PageStates';
import { LinkButton } from '../../components/LinkButton';
import { serverNow, useServerNow } from '../../lib/serverClock';
import { formatCountdown } from '../../lib/time';
import { useDocumentTitle } from '../../lib/useDocumentTitle';
import { useSkin } from '../../theme/SkinContext';
import { pendingForDisplay } from '../application/orders';
import { forfeit, startPayment, succeed, forgetSettledOrder, rememberPayment, useChannelReceipts, paymentKeys, useOrder, useOrders, usePaymentScope } from '../queries';
import { orderPath, payable, paymentTime, yuan, type OrderView, type PaymentView } from '../domain/order';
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
  const receipts = useChannelReceipts(useSession().me?.id);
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
          <LinkButton to={orderPath(o.orderNo)}>{import.meta.env.DEV && payable(o, now) &&
            !receipts.some(r => r.orderNo === o.orderNo && r.accepted) ? c.go : c.view}</LinkButton>
        </div></article>)}
      {!pending.length && !data.page.total && <EmptyState title={c.empty} />}
      <Pagination current={page} pageSize={data.page.size} total={data.page.total} hideOnSinglePage showSizeChanger={false} onChange={setPage} />
    </>}
  </div>;
}

function useForgetSettledReceipt(userId: number | undefined, order?: OrderView) {
  useEffect(() => {
    if (userId !== undefined && order && order.status !== 'PENDING_PAYMENT') {
      forgetSettledOrder(userId, order.orderNo);
    }
  }, [userId, order]);
}

function CheckingPayment({ refresh }: { refresh: () => void }) {
  const c = useSkin().skin.copy.payment;
  return <div className="fd-order-actions"><p role="status">{c.sent}</p><Button onClick={refresh}>{c.checkOrder}</Button></div>;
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
  const write = usePaymentWrite<PaymentView | OrderView>(refresh);
  const session = useSession();
  const userId = session.me?.id;
  const accepted = useChannelReceipts(userId).find(r => r.orderNo === orderNo && r.accepted);
  useForgetSettledReceipt(userId, query.data);
  const o = query.data;
  if (query.isError) return <>
    {accepted && <p role="status">{c.sent}</p>}
    <ErrorState error={query.error} title={query.error instanceof ApiError && query.error.status === 404 ? c.noOrder : undefined} onRetry={() => void query.refetch()} />
  </>;
  if (session.meError) return <ErrorState error={session.meError} onRetry={session.retryMe} />;
  if (!o || userId === undefined) return <LoadingCards />;
  const pending = o.status === 'PENDING_PAYMENT';
  const submit = (intent: 'pay' | 'forfeit') => {
    if (!payable(o, serverNow())) { refresh(); return; }
    write.run(async () => {
      if (intent === 'forfeit') return forfeit(orderNo);
      const payment = await startPayment(orderNo);
      rememberPayment(userId, { paymentNo: payment.paymentNo, orderNo, accepted: false });
      return payment;
    }, result => {
      if ('cashierPath' in result) {
        void navigate(result.cashierPath, { state: { orderNo, userId } });
      } else {
        client.setQueryData([...paymentKeys(scope), 'order', orderNo], result);
      }
    });
  };
  return <div className="fd-page fd-narrow">
    <div className="fd-page-head"><h1 className="fd-page-title">{c.detail}</h1><Link to="/me/orders">{c.orders}</Link></div>
    <section className="fd-card fd-section fd-order-detail"><OrderStatusTag order={o} />
      {o.status === 'PAID' && o.source !== 'FCFS' && <OrderPickup key={userId + ':' + o.orderNo} orderNo={o.orderNo} userId={userId} />}
      <h2>{o.dropTitle}</h2><p>{o.skuName} · {c.source[o.source]}</p>
      {o.source === 'BACKFILL' && <p>{c.backfillRound(o.slotRound!)}</p>}
      <div><span className="fd-muted">{c.amount}</span><Amount cents={o.amountCents} /></div>
      <dl className="fd-order-facts"><dt>{c.number}</dt><dd>{o.orderNo}</dd>
        <dt>{c.expire}</dt><dd>{paymentTime(o.expireAt)}</dd>
        {o.paidAt && <><dt>{c.paidAt}</dt><dd>{paymentTime(o.paidAt)}</dd></>}
        {o.closedAt && <><dt>{c.closedAt}</dt><dd>{paymentTime(o.closedAt)} · {o.closeReason && c.closeReason[o.closeReason]}</dd></>}
        {o.backfillDeadline && <><dt>{c.deadline}</dt><dd>{paymentTime(o.backfillDeadline)}</dd></>}
      </dl>
      {pending && accepted ? <>
        <CheckingPayment refresh={() => void query.refetch()} />
        {import.meta.env.DEV && <Link to={'/mock-cashier/' + encodeURIComponent(accepted.paymentNo)} state={{ orderNo, userId }}>{c.cashier}</Link>}
      </> : <Remaining order={o} now={now} />}
      {pending && !accepted && <div className="fd-order-actions">
        {import.meta.env.DEV ? <Button type="primary" disabled={!payable(o, now) || write.pending}
          onClick={() => submit('pay')}>{c.go}</Button> : <span>{c.noCashier}</span>}
        <Button disabled={write.pending || !payable(o, now)} onClick={() => { write.reset(); setConfirm(true); }}>{c.forfeit}</Button>
      </div>}
      {write.error && <Alert type="error" showIcon title={errorMessage(write.error)} />}
      {o.source !== 'FCFS' && <Link to={'/drops/' + o.dropId}>{c.drawResult}</Link>}
    </section>
    <Modal open={confirm && pending && !accepted} title={c.forfeit} okText={c.confirm} cancelText={c.cancel}
      okButtonProps={{ danger: true, disabled: !payable(o, now) }} onCancel={() => setConfirm(false)}
      onOk={() => {
        setConfirm(false);
        submit('forfeit');
      }}><p>{o.source === 'FCFS' ? c.fcfsWarning : c.forfeitWarning}</p></Modal>
  </div>;
}
export function CashierPage() {
  const { paymentNo = '' } = useParams();
  const c = useSkin().skin.copy.payment;
  useDocumentTitle(c.cashier);
  const location = useLocation();
  const navigate = useNavigate();
  const session = useSession();
  const userId = session.me?.id;
  const records = useChannelReceipts(userId);
  const receipt = records.find(r => r.paymentNo === paymentNo);
  const state: unknown = location.state;
  const stateOrder = state && typeof state === 'object' && 'orderNo' in state && typeof state.orderNo === 'string' &&
    (!('userId' in state) || state.userId === userId) ? state.orderNo : undefined;
  const no = receipt?.orderNo ?? stateOrder;
  const accepted = records.find(r => r.accepted && (r.paymentNo === paymentNo || (no && r.orderNo === no)));
  const query = useOrder(no);
  const now = useServerNow();
  const scope = usePaymentScope();
  const client = useQueryClient();
  const action = usePaymentWrite(() => void client.invalidateQueries({ queryKey: paymentKeys(scope) }));
  const order = query.data;
  // 从已受理的裸地址恢复订单后，终态清理回执仍须保留返回链接。
  useEffect(() => {
    if (userId !== undefined && no && !stateOrder) {
      void navigate(location.pathname, { replace: true, state: { orderNo: no, userId } });
    }
  }, [userId, no, stateOrder, navigate, location.pathname]);
  useForgetSettledReceipt(userId, order);
  let content;
  if (session.meError) {
    content = <ErrorState error={session.meError} onRetry={session.retryMe} />;
  } else if (no && query.isError) {
    content = <>{accepted && <p role="status">{c.sent}</p>}<ErrorState error={query.error} onRetry={() => void query.refetch()} /></>;
  } else if (userId === undefined || (no && !order)) {
    content = <LoadingCards count={1} />;
  } else if (order && order.status !== 'PENDING_PAYMENT') {
    content = <OrderStatusTag order={order} />;
  } else if (accepted) {
    content = no ? <CheckingPayment refresh={() => void query.refetch()} /> : <p role="status">{c.channelAccepted}</p>;
  } else if (order && !payable(order, now)) {
    content = <p>{c.expiredCashier}</p>;
  } else if (action.error instanceof ApiError && ['MOCK_EXPIRED', 'PAYMENT_NOT_FOUND'].includes(action.error.code ?? '')) {
    content = null;
  } else {
    content = (
      <Button type="primary" loading={action.pending} onClick={() => {
        if (order && !payable(order, serverNow())) return;
        action.run(async () => {
          await succeed(paymentNo);
          rememberPayment(userId, { paymentNo, orderNo: no, accepted: true });
        });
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
      <div className="fd-order-actions">
        {no && <Link to={orderPath(no)}>{c.returnOrder}</Link>}
        <Link to="/me/orders">{c.orders}</Link>
      </div>
    </section></div>;
}
