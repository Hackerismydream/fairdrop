import '../fcfs.css';
import { useEffect, useRef, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Button } from 'antd';
import { Link, useNavigate } from 'react-router';
import { loginPath } from '../../lib/redirect';
import { fcfs, type Purchase } from '../../api/fcfs';
import { ApiError } from '../../api/client';
import { useSession } from '../../auth/useSession';
import { fcfsCopy as copy } from '../../skins/copy/fcfs';

export function FcfsPanel({ id }: { id: number }) {
  const session = useSession();
  return <BuyerPanel key={`${id}:${session.me?.id ?? 'guest'}`} id={id} session={session} />;
}

function BuyerPanel({ id, session }: { id: number; session: ReturnType<typeof useSession> }) {
  const navigate = useNavigate();
  const [result, setResult] = useState<Purchase>();
  const [existing, setExisting] = useState<string>();
  const [message, setMessage] = useState('');
  const [expires, setExpires] = useState(0);
  const [retryAt, setRetryAt] = useState(0);
  const [busy, setBusy] = useState(false);
  const [now, setNow] = useState(() => Date.now());
  const controller = useRef<AbortController | null>(null);
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => {
      clearInterval(timer);
      controller.current?.abort();
    };
  }, []);
  const visible = useQuery({
    queryKey: ['fcfs', id],
    queryFn: ({ signal }) => fcfs.sale(id, signal),
    refetchInterval: 2000,
  });
  const sale = visible.data?.sale;
  const polling = !!result && now < expires;
  const orders = useQuery({
    queryKey: ['fcfs-orders', session.me?.id, id],
    enabled: session.loggedIn && session.me?.id !== undefined,
    queryFn: ({ signal }) => fcfs.orders(id, signal),
    refetchInterval: (q) => (polling || (!result && q.state.data?.pending.length) ? 2000 : false),
  });
  const mine = useQuery({
    queryKey: ['fcfs-me', session.me?.id, id],
    enabled: session.loggedIn && session.me?.id !== undefined,
    queryFn: ({ signal }) => fcfs.me(id, signal),
    refetchInterval: polling ? 2000 : false,
  });
  async function buy(sku: number) {
    if (!session.loggedIn) {
      await navigate(loginPath('/drops/' + id));
      return;
    }
    if (busy) return;
    setExisting(undefined);
    const abort = new AbortController();
    controller.current = abort;
    setBusy(true);
    setResult(undefined);
    setMessage('');
    try {
      for (let attempt = 0; attempt < 2; attempt++) {
        try {
          const next = await fcfs.buy(id, sku, abort.signal);
          setResult(next);
          setExpires(Date.now() + 90000);
          await Promise.all([orders.refetch(), mine.refetch(), visible.refetch()]);
          break;
        } catch (err) {
          if (abort.signal.aborted) return;
          if (err instanceof ApiError && err.status === 503 && attempt === 0) {
            const wait = (err.retryAfterSeconds ?? 1) * 1000;
            setMessage(copy.retry);
            setRetryAt(Date.now() + wait);
            await new Promise((resolve) => setTimeout(resolve, wait));
            if (abort.signal.aborted) return;
            setMessage('');
            setRetryAt(0);
            continue;
          }
          if (err instanceof ApiError && err.code === 'ALREADY_HAS_ORDER') setExisting(err.orderNo);
          setMessage(err instanceof Error ? err.message : copy.failed);
          await Promise.all([orders.refetch(), visible.refetch()]);
          break;
        }
      }
    } finally {
      if (!abort.signal.aborted) setBusy(false);
    }
  }
  const order = session.loggedIn ? orders.data?.page.items[0] : undefined,
    pending = session.loggedIn ? orders.data?.pending[0] : undefined;
  const compensated = !session.loggedIn || order || pending ? [] : (mine.data?.compensated ?? []);
  const rejected = session.loggedIn ? (mine.data?.rejected ?? []) : [];
  if (!sale && !rejected.length && !compensated.length && !result) {
    return visible.isError ? <Button onClick={() => void visible.refetch()}>{copy.reload}</Button> : null;
  }
  const serverNow = Date.parse(visible.data?.serverTime ?? '') + Math.max(0, now - visible.dataUpdatedAt);
  const countdown = sale ? Math.max(0, Math.ceil((Date.parse(sale.opensAt) - serverNow) / 1000)) : 0;
  const resolved =
    rejected.some((e) => e.orderNo === result?.orderNo) || compensated.some((e) => e.orderNo === result?.orderNo);
  return (
    <section className="fd-card fd-section fd-fcfs-box" aria-label={copy.title}>
      <h2 className="fd-section-title">{copy.title}</h2>
      {sale && (
        <>
          <p>
            {copy.phase[sale.phase]} {sale.phase === 'UPCOMING' && ` · 距开售 ${countdown} 秒`}
          </p>
          {sale.skus.map((s) => (
            <div className="fd-fcfs-sku" key={s.skuId}>
              <span>
                <strong>{s.skuName}</strong> · ¥{(s.priceCents / 100).toFixed(2)} · 共 {s.quantity} 件
              </span>
              <Button
                type="primary"
                disabled={busy || session.meLoading || s.soldOut || sale.phase !== 'OPEN' || !!order || !!pending}
                onClick={() => void buy(s.skuId)}
              >
                {s.soldOut ? copy.soldOut : session.loggedIn ? copy.buy : copy.login}
              </Button>
            </div>
          ))}
        </>
      )}
      <div aria-live="polite">
        {message} {retryAt > now && `${Math.ceil((retryAt - now) / 1000)} 秒`}
      </div>
      {existing && !order && <Link to={`/orders/${existing}`}>{copy.existingOrder}</Link>}
      {order && (
        <p>
          {result?.orderNo === order.orderNo ? copy.purchased : copy.existing} ·{' '}
          <Link to={`/orders/${order.orderNo}`}>
            {import.meta.env.DEV && order.status === 'PENDING_PAYMENT' ? copy.pay : copy.viewOrder}
          </Link>
        </p>
      )}
      {pending && (
        <p>
          {result?.result === 'PURCHASED' && copy.purchased + ' · '}
          {result && !polling ? copy.timeout : copy.pending} · <Link to="/me/orders">{copy.myOrders}</Link>
        </p>
      )}
      {result && !order && !pending && !resolved && (
        <p>
          {result.result === 'PURCHASED' && polling && copy.purchased + ' · '}
          {orders.isError || mine.isError ? copy.unavailable : polling ? copy.processing : copy.missed} ·{' '}
          <Link to="/me/orders">{copy.myOrders}</Link>
        </p>
      )}
      {rejected.map((f) => (
        <p key={f.orderNo}>
          {f.skuName} · {f.orderNo} · {copy.notCompleted}{f.reason && copy.rejected[f.reason]}
          {f.reason === 'HAS_ORDER' && order && (
            <>
              {' '}
              · <Link to={`/orders/${order.orderNo}`}>{copy.existingOrder}</Link>
            </>
          )}
        </p>
      ))}
      {compensated.map((f) => (
        <p key={f.orderNo}>
          {f.skuName} · {f.orderNo} · {copy.compensated}
          {sale?.phase === 'OPEN' && '，' + copy.again}
        </p>
      ))}
    </section>
  );
}
