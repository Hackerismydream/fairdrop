import '../fcfs.css';
import { useState, type SubmitEvent } from 'react';
import { useQuery, useMutation } from '@tanstack/react-query';
import { Button, Popconfirm } from 'antd';
import { Link, useParams } from 'react-router';
import { api } from '../../api/client';
import type { Dashboard, AdminSale } from '../../api/fcfs';
import { fcfsCopy } from '../../skins/copy/fcfs';
import { parseBusinessTime } from '../../lib/time';
import { ErrorState } from '../../components/PageStates';

const time = (value: string) =>
  new Date(value).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false });

export function FcfsSalesPage() {
  const id = Number(useParams().dropId);
  const dashboard = useQuery({
    queryKey: ['admin-fcfs', id],
    queryFn: ({ signal }) => api.get<Dashboard>(`/api/admin/drops/${id}/fcfs`, signal),
    refetchInterval: 5000,
  });
  const [notice, setNotice] = useState('');
  const change = useMutation({
    mutationFn: ({ url, body }: { url: string; body?: unknown }) => api.post(url, body),
    onSuccess: async () => {
      setNotice('已完成');
      await dashboard.refetch();
    },
    onError: (e) => setNotice(e.message),
  });
  const data = dashboard.data;
  if (dashboard.isError) return <ErrorState error={dashboard.error} onRetry={() => void dashboard.refetch()} />;
  if (!data) return <p>正在加载场次…</p>;
  function create(e: SubmitEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    const date = (key: string) => {
      const value = form.get(key);
      if (typeof value !== 'string') throw new Error('缺少场次时间');
      return new Date(parseBusinessTime(value)).toISOString();
    };
    change.mutate({
      url: `/api/admin/drops/${id}/fcfs-sales`,
      body: {
        opensAt: date('open'),
        closesAt: date('close'),
        stockBuckets: Number(form.get('buckets')),
        poolPercent: Number(form.get('pool')),
        restocks: data!.sellable.map((s) => ({ skuId: s.skuId, quantity: Number(form.get('sku' + s.skuId)) })),
      },
    });
  }
  function detail(s: AdminSale) {
    return (
      <section key={s.saleId} className="fd-card fd-section fd-fcfs-box">
        <h2 className="fd-section-title">
          场次 #{s.saleId} · {s.status === 'SETTLED' ? '已结算' : fcfsCopy.phase[s.phase]}
        </h2>
        <p>
          {time(s.opensAt)} 至 {time(s.closesAt)}
        </p>
        {s.skus.map((k) => (
          <details key={k.skuId}>
            <summary>
              {data!.sellable.find((x) => x.skuId === k.skuId)?.skuName} · {k.quantity} 件 · 有效订单{' '}
              {k.liveOrders}
            </summary>
            <p>
              {k.reservations.reserved === undefined ? '预留状态暂不可读' :
                `预留 ${k.reservations.reserved} 已确认 ${k.reservations.confirmed} 已认领 ${k.reservations.persisting}`}
            </p>
            <table>
              <thead>
                <tr>
                  <th>库存桶</th>
                  <th>初始</th>
                  <th>剩余</th>
                </tr>
              </thead>
              <tbody>
                {k.buckets.map((b) => (
                  <tr key={b.stockBucket}>
                    <td>{b.stockBucket === 'pool' ? '总池' : b.stockBucket}</td>
                    <td>{b.initial}</td>
                    <td>{b.remaining ?? (s.warmedAt ? '暂不可读' : '待预热')}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </details>
        ))}
        <p>
          调拨完成 {s.transfers.done} 进行中 {s.transfers.started} 死信 {s.deadLetters ?? '暂不可读'}
        </p>
        {s.settleBlockedBy && <p>结算卡住 · {s.settleBlockedBy}</p>}
        {s.manualItems?.length > 0 && (
          <details>
            <summary>人工核对（{s.manualItems.length} 项）</summary>
            {s.manualItems.map((item) => (
              <div key={item.skuId + ':' + item.reason}>
                <p>款式 {item.skuId} · {item.reason} · 期望 {item.expected}，实际 {item.actual}</p>
                <ul>{item.orderNos.map(no => <li key={no}>{no} {item.losses[no]}</li>)}</ul>
              </div>
            ))}
          </details>
        )}
        {s.reconcileRuns.map((r, i) => (
          <p key={i}>
            {time(r.createdAt)} · 款式 {r.skuId} · {r.action} {r.reason} · 差额 {r.diff}
          </p>
        ))}
        {s.status === 'ACTIVE' && (
          <>
            <Button
              disabled={change.isPending}
              onClick={() => change.mutate({ url: `/api/admin/fcfs-sales/${s.saleId}/reconcile` })}
            >
              立即对账
            </Button>
            <Popconfirm
              title="取消这个场次？"
              onConfirm={() => change.mutate({ url: `/api/admin/fcfs-sales/${s.saleId}/cancel` })}
            >
              <Button danger disabled={s.phase === 'CANCELLED' || change.isPending}>
                取消场次
              </Button>
            </Popconfirm>
          </>
        )}
      </section>
    );
  }
  return (
    <main className="fd-page fd-narrow fd-fcfs-admin">
      <Link to="/admin/drops">返回发售列表</Link>
      <h1>{fcfsCopy.title}</h1>
      <p>
        {data.backfillFinished ? '递补已结束' : '递补尚未结束'}{' '}
        {data.backfillDeadline && ` · 递补截止时间 ${time(data.backfillDeadline)}`}
      </p>
      {data.creationBlockedBy === 'DROP_HAS_NO_PRICE' && <p>这场发售的发布快照缺少价格，无法创建抢购场次。</p>}
      <form className="fd-card fd-section fd-fcfs-box" onSubmit={create}>
        <h2 className="fd-section-title">新建场次</h2>
        <label>
          开售时间（北京时间） <input type="datetime-local" name="open" required />
        </label>

        <label>
          停售时间（北京时间） <input type="datetime-local" name="close" required />
        </label>
        {data.sellable.map((s) => (
          <p key={s.skuId}>
            <label>
              {s.skuName} · 可售 {s.sellable} 件（释放 {s.released}，历史补货 {s.restocked}，有效订单{' '}
              {s.liveOrders}） 本次补货{' '}
              <input type="number" min="0" max="1000000" name={'sku' + s.skuId} defaultValue="0" required />
            </label>
          </p>
        ))}
        <details>
          <summary>高级</summary>
          <label>
            库存桶数 <input type="number" name="buckets" min="1" max="32" defaultValue="8" required />
          </label>

          <label>
            总池占比 (%) <input type="number" name="pool" min="0" max="50" defaultValue="20" required />
          </label>
        </details>
        <Button
          type="primary"
          htmlType="submit"
          disabled={!!data.creationBlockedBy || !data.backfillFinished || data.sales.some((s) => s.status === 'ACTIVE') || change.isPending}
        >
          创建场次
        </Button>
      </form>
      <p role="status">{notice}</p>
      {data.sales.map(detail)}
    </main>
  );
}
