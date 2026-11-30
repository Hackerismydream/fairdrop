import { useState } from 'react';
import { Pagination, Select, Tag } from 'antd';
import { Link, useParams } from 'react-router';
import { ApiError } from '../../api/client';
import { EmptyState, ErrorState, LoadingCards } from '../../components/PageStates';
import { useDocumentTitle } from '../../lib/useDocumentTitle';
import { useSkin } from '../../theme/SkinContext';
import { useAdminOrders, useBackfill } from '../queries';
import { paymentTime, slotRange, yuan, type AdminOrder, type OrderStatus } from '../domain/order';
import { OrderStatusTag } from './OrderStatusTag';
import './orders.css';

function Ledger({ order }: { order: AdminOrder }) {
  const c = useSkin().skin.copy.payment;
  return <details className="fd-order-ledger"><summary>{c.payments} ({order.payments.length}) · {c.refunds} ({order.refunds.length})</summary>
    <h3>{c.payments}</h3>{order.payments.length ? <ul>{order.payments.map(p => <li key={p.paymentNo}>{p.paymentNo} · {p.status === 'CREATED' ? c.created : c.succeeded} {p.notifiedAt && paymentTime(p.notifiedAt)}</li>)}</ul> : c.noTransactions}
    <h3>{c.refunds}</h3>{order.refunds.length ? <ul>{order.refunds.map(r => <li key={r.refundNo}>{r.refundNo} · {r.status === 'PENDING' ? c.refundPending : c.refunded} · {c.refundReason[r.reason] ?? r.reason} · {c.attempts} {r.attempts}</li>)}</ul> : c.noTransactions}
  </details>;
}
export function AdminOrdersPage() {
  const id = Number(useParams().dropId);
  const c = useSkin().skin.copy.payment;
  useDocumentTitle(c.adminOrders);
  const [status, setStatus] = useState<OrderStatus | ''>('');
  const [page, setPage] = useState(1);
  const q = useAdminOrders(id, status, page);
  const d = q.data;
  return <div className="fd-page"><div className="fd-page-head"><h1 className="fd-page-title">{c.adminOrders} · #{id}</h1>
    <Link to={`/admin/drops/${id}/backfill`}>{c.backfill}</Link></div>
    {q.isError ? <ErrorState error={q.error} onRetry={() => void q.refetch()} /> : !d ? <LoadingCards /> : <>
      <p>{(Object.keys(d.counts) as OrderStatus[]).map(s => <Tag key={s}>{c.status[s]} {d.counts[s]}</Tag>)}</p>
      <p>{c.refundPending} {d.refunds.pending} · {c.refunded} {d.refunds.succeeded} · {c.stuck} {d.refunds.stuck}</p>
      <Select aria-label={c.all} value={status} onChange={value => { setStatus(value); setPage(1); }}
        options={[{value:'',label:c.all},...(['PENDING_PAYMENT','PAID','CLOSED'] as const).map(value => ({value,label:c.status[value]}))]} />
      {!d.page.items.length && <EmptyState title={c.noMatch} />}
      {d.page.items.map(o => <section className="fd-card fd-section fd-order-ledger" key={o.orderNo}>
        <OrderStatusTag order={o} /><h2>{o.skuName} · {o.amountCents ? yuan(o.amountCents) : c.free}</h2>
        <p>{c.number} {o.orderNo} · {c.user} #{o.userId} · {c.source[o.source]}</p>
        {o.slotNo != null && <p>{c.slot} {o.slotNo} · {c.round} {o.slotRound} · {c.rank} {o.bucketRank}</p>}
        <p>{c.expire} {paymentTime(o.expireAt)}{o.closeReason && ' · ' + c.closeReason[o.closeReason]}</p>
        <Ledger order={o} />
      </section>)}
      <Pagination current={page} pageSize={d.page.size} total={d.page.total} onChange={setPage} showSizeChanger={false} hideOnSinglePage />
    </>}
  </div>;
}
export function AdminBackfillPage() {
  const id = Number(useParams().dropId);
  const c = useSkin().skin.copy.payment;
  useDocumentTitle(c.backfill);
  const q = useBackfill(id);
  const d = q.data;
  return <div className="fd-page"><div className="fd-page-head"><h1 className="fd-page-title">{c.backfill} · #{id}</h1>
    <Link to={`/admin/drops/${id}/orders`}>{c.adminOrders}</Link></div>
    {q.isError ? q.error instanceof ApiError && q.error.code === 'ORDERS_NOT_ISSUED' ? <EmptyState title={c.noIssue} /> :
      <ErrorState error={q.error} onRetry={() => void q.refetch()} /> : !d ? <LoadingCards /> : <>
      <dl className="fd-order-facts"><dt>{c.issued}</dt><dd>{paymentTime(d.issuedAt)}</dd>
        <dt>{c.deadline}</dt><dd>{paymentTime(d.backfillDeadline)}</dd><dt>{c.dead}</dt><dd>{d.deadLetters}</dd></dl>
      {d.buckets.map(b => <section className="fd-card fd-section" key={b.bucketKey}><h2>{b.skuName ?? b.bucketKey}</h2>
        <Tag>{b.exhaustedReason ? c.exhausted[b.exhaustedReason] : c.openBucket}</Tag> {b.exhaustedAt && paymentTime(b.exhaustedAt)}
        <p>{c.quota} {b.quota} · {c.released} {b.released}</p>
        <p>{c.lastRank} {b.lastRank} · {c.nextRank} {b.nextRank}</p>
        {b.slots.length ? <table className="fd-slot-table"><thead><tr><th>{c.slot}</th><th>{c.round}</th><th>{c.state}</th></tr></thead>
          <tbody>{b.slots.map(s => <tr key={s.slotNo}><td>{slotRange(s.slotNo, s.slotCount)}</td><td>{s.round}</td><td>{c.status[s.status]}</td></tr>)}</tbody></table> : c.noSlots}
      </section>)}</>}
  </div>;
}
