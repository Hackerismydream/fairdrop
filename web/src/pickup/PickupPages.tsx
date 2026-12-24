import { useState } from 'react';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { Link } from 'react-router';
import { Button, Input, InputNumber, Select, Space } from 'antd';
import { api, apiRequest, errorMessage } from '../api/client';
import type { Store } from '../api/types';

interface Ticket { storeId: number; code: string | null; status: string }
interface Receipt { orderNo: string; storeId: number; terminalId: number; redeemedAt: string }

function useStores() {
  return useQuery({ queryKey: ['stores', 'enabled'], queryFn: ({ signal }) => api.get<Store[]>('/api/stores', signal) });
}

export function OrderPickup({ orderNo, userId }: { orderNo: string; userId: number }) {
  const path = '/api/orders/' + encodeURIComponent(orderNo) + '/pickup';
  const queryKey = ['pickup', userId, orderNo];
  const query = useQuery({ queryKey, queryFn: async ({ signal }) => (await api.get<Ticket | undefined>(path, signal)) ?? null });
  const stores = useStores();
  const [store, setStore] = useState<number>();
  const client = useQueryClient();
  const issue = useMutation({ mutationFn: () => api.post<Ticket>(path, { storeId: store }),
    onSuccess: ticket => client.setQueryData(queryKey, ticket) });
  const error = query.error ?? stores.error ?? issue.error;
  return <section><h3>到店提货</h3>
    {query.data ? <p>门店 #{query.data.storeId} · {query.data.code ? <>提货码 <code>{query.data.code}</code></> : '已核销'}</p> :
      <Space wrap><Select aria-label="提货门店" placeholder="选择提货门店" value={store} onChange={setStore}
        options={stores.data?.map(s => ({ label: s.name, value: s.id }))} />
        <Button disabled={!store || !query.isSuccess} loading={issue.isPending} onClick={() => issue.mutate()}>绑定门店并领码</Button></Space>}
    {error && <p role="alert">{errorMessage(error)}</p>}
  </section>;
}

function receiptText(r: Receipt) {
  return `订单 ${r.orderNo} · 门店 #${r.storeId} · 终端 #${r.terminalId} · ${r.redeemedAt.replace('T', ' ')}`;
}

export function TerminalPage() {
  const [code, setCode] = useState('');
  const [key, setKey] = useState(() => crypto.randomUUID());
  const scan = useMutation({ mutationFn: () => api.post<{ firstRedemption: boolean; receipt: Receipt }>('/api/pickup/scan', { code: code.trim(), requestKey: key }) });
  return <section className="fd-card fd-section"><h1>门店核销</h1>
    <form onSubmit={e => { e.preventDefault(); scan.mutate(); }}>
      <label htmlFor="pickup-code">提货码</label>
      <Input type="password" id="pickup-code" autoComplete="off" value={code} disabled={scan.isPending} onChange={e => {
        setCode(e.target.value); setKey(crypto.randomUUID()); scan.reset();
      }} />
      <Button type="primary" htmlType="submit" aria-label="核销" disabled={!code.trim()} loading={scan.isPending}>核销</Button>
    </form>
    {scan.error && <p role="alert">{errorMessage(scan.error)}</p>}
    {scan.data && <p role="status"><strong>{scan.data.firstRedemption ? '首次核销，可以交货' : '已核销，请勿再次交货'}</strong> · {receiptText(scan.data.receipt)}</p>}
  </section>;
}

export function PickupAdminPage() {
  const [terminal, setTerminal] = useState<number | null>(null);
  const [store, setStore] = useState<number>();
  const stores = useStores();
  const receipts = useQuery({ queryKey: ['admin','pickup'], queryFn: ({ signal }) => api.get<Receipt[]>('/api/admin/pickup/receipts', signal) });
  const change = useMutation({ mutationFn: (bind: boolean) => apiRequest('/api/admin/pickup/terminals/' + terminal,
    bind ? { method: 'PUT', body: { storeId: store } } : { method: 'DELETE' }) });
  const error = change.error ?? stores.error ?? receipts.error;
  return <section className="fd-card fd-section"><h1>核销管理</h1>
    <Link to="/pickup">打开门店终端</Link><h2>终端授权</h2>
    <Space wrap><InputNumber aria-label="终端账号 ID" placeholder="终端账号 ID" value={terminal} min={1} precision={0} onChange={setTerminal} />
      <Select aria-label="授权门店" placeholder="选择门店" value={store} onChange={setStore}
        options={stores.data?.map(s => ({ label: s.name, value: s.id }))} />
      <Button disabled={!terminal || !store || change.isPending} onClick={() => change.mutate(true)}>绑定门店</Button>
      <Button disabled={!terminal || change.isPending} onClick={() => change.mutate(false)}>撤销授权</Button></Space>
    {error && <p role="alert">{errorMessage(error)}</p>}{change.isSuccess && <p role="status">授权已更新</p>}
    <h2>最近 100 笔核销</h2><Button onClick={() => void receipts.refetch()}>刷新记录</Button>
    <ul>{receipts.data?.map(r => <li key={r.orderNo}>{receiptText(r)}</li>)}</ul>
  </section>;
}
