import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { api } from '../../api/client';
import { getSessionVersion, getToken, setToken } from '../../api/session';
import { resetServerClock } from '../../lib/serverClock';
import { mockFetch, problem } from '../../test/fetchMock';
import { renderPage } from '../../test/render';
import type { OrderView, PendingOrder } from '../domain/order';
import { paymentKeys } from '../queries';
import { AdminBackfillPage, AdminOrdersPage } from './AdminPaymentPages';
import { DrawOrder } from './DrawOrder';
import { CashierPage, OrderPage, OrdersPage } from './OrderPages';
import { PaymentBoundary } from './PaymentBoundary';

const order: OrderView = {
  orderNo: 'OD1', dropId: 7, dropTitle: '星夜发售', skuId: 12, skuName: '月光款',
  source: 'DRAW', slotRound: 0, amountCents: 1999, status: 'PENDING_PAYMENT',
  serverTime: '2030-06-01T23:59:00.000+08:00', expireAt: '2030-06-02T00:00:00.000+08:00',
};
const pending: PendingOrder = {
  orderNo: 'OD2', dropId: 8, dropTitle: '晨光发售', skuId: 14, skuName: '晨光款',
  acceptedAt: order.serverTime, status: 'CREATING',
};
const list = (items: OrderView[], acknowledgements: PendingOrder[] = []) =>
  ({ pending: acknowledgements, page: { items, page: 1, size: 10, total: items.length } });
const detail = { path: '/orders/:orderNo', url: '/orders/OD1' };
afterEach(resetServerClock);

function responses(routes: Parameters<typeof mockFetch>[0]) {
  return mockFetch({ 'GET /api/skin': { body: { skin: 'trendy-toy' } }, ...routes });
}

it('受理项排最前且无付款链接，重复回执及已落库同号只展示一次，刷新后只留真实订单', async () => {
  const persisted = { ...order, orderNo: pending.orderNo, dropTitle: pending.dropTitle, source: 'FCFS' as const };
  responses({ 'GET /api/orders/me': [
    { body: list([order], [pending, pending, { ...pending, orderNo: order.orderNo }]) },
    { body: list([persisted, order]) },
  ] });
  renderPage(<OrdersPage />);
  const rows = await screen.findAllByRole('article');
  expect(rows).toHaveLength(2);
  expect(within(rows[0]!).getByText('订单生成中')).toBeVisible();
  expect(within(rows[0]!).queryByRole('link')).toBeNull();
  expect(within(rows[1]!).getByRole('link', { name: '去付款' })).toHaveAttribute('href', '/orders/OD1');
  await waitFor(() => expect(screen.queryByText('订单生成中')).toBeNull(), { timeout: 6000 });
  expect(screen.getAllByRole('article')).toHaveLength(2);
  expect(screen.getByRole('link', { name: pending.dropTitle })).toHaveAttribute('href', '/orders/OD2');
});

it('服务端已经到期，即使浏览器落后也禁止付款和放弃', async () => {
  vi.spyOn(Date, 'now').mockReturnValue(Date.parse('2025-01-01T00:00:00Z'));
  responses({ 'GET /api/orders/OD1': { body: { ...order, serverTime: '2030-06-01T16:00:01.000Z' } } });
  renderPage(<OrderPage />, detail);
  expect(await screen.findByText('付款已到期')).toBeVisible();
  expect(screen.getByRole('button', { name: '去付款' })).toBeDisabled();
  expect(screen.getByRole('button', { name: '放弃这个名额' })).toBeDisabled();
});

it('二次确认之前不关单，操作碰到已处理状态会重读并撤下按钮', async () => {
  const { calls } = responses({
    'GET /api/orders/OD1': [{ body: order }, { body: { ...order, status: 'PAID', paidAt: order.serverTime } }],
    'POST /api/orders/OD1/forfeit': problem(409, 'ORDER_ALREADY_PAID', '已付款订单不能放弃'),
  });
  renderPage(<OrderPage />, detail);
  const give = await screen.findByRole('button', { name: '放弃这个名额' });
  fireEvent.click(give);
  expect(screen.getByRole('dialog')).toHaveTextContent('放弃以后名额马上给下一位候补，不能撤回');
  fireEvent.click(screen.getByRole('button', { name: '保留订单' }));
  expect(calls.some(c => c.method === 'POST')).toBe(false);
  fireEvent.click(give);
  fireEvent.click(screen.getByRole('button', { name: '确认放弃' }));
  expect(await screen.findByText('已付款', { exact: true })).toBeVisible();
  expect(screen.queryByRole('button', { name: '去付款' })).toBeNull();
  expect(calls.filter(c => c.method === 'POST')).toHaveLength(1);
});

it('模拟渠道的 202 不代表已入账，到账以重新读取的订单为准', async () => {
  let paid = false;
  const { calls } = responses({
    'GET /api/orders/OD1': () => ({ body: paid ? { ...order, status: 'PAID', paidAt: order.serverTime } : order }),
    'POST /api/mock-channel/payments/PY1/succeed': { status: 202, body: { channelTxnId: 'TX1' } },
  });
  const { queryClient } = renderPage(<CashierPage />, {
    path: '/mock-cashier/:paymentNo', url: '/mock-cashier/PY1', state: { orderNo: 'OD1' },
  });
  fireEvent.click(await screen.findByRole('button', { name: '模拟支付成功' }));
  expect(await screen.findByText('渠道已受理，正在核对订单状态')).toBeVisible();
  expect(screen.queryByText('已付款')).toBeNull();
  expect(screen.queryByRole('button', { name: '模拟支付成功' })).toBeNull();
  expect(calls.filter(c => c.method === 'POST')).toHaveLength(1);
  paid = true;
  await act(() => queryClient.invalidateQueries({ queryKey: paymentKeys(getSessionVersion()) }));
  expect(await screen.findByText('已付款')).toBeVisible();
});

it.each([
  { status: 409, code: 'MOCK_EXPIRED', message: '支付已过期' },
  { status: 404, code: 'PAYMENT_NOT_FOUND', message: '支付不存在' },
])('收银台深链回 $code 时停止支付并提供本人订单入口', async ({ status, code, message }) => {
  responses({ 'POST /api/mock-channel/payments/PY1/succeed': problem(status, code, message) });
  renderPage(<CashierPage />, { path: '/mock-cashier/:paymentNo', url: '/mock-cashier/PY1' });
  fireEvent.click(screen.getByRole('button', { name: '模拟支付成功' }));
  expect(await screen.findByText(message)).toBeVisible();
  expect(screen.queryByRole('button', { name: '模拟支付成功' })).toBeNull();
  expect(screen.queryByText('已付款')).toBeNull();
  expect(screen.getByRole('link', { name: '我的订单' })).toHaveAttribute('href', '/me/orders');
});

it('同一个详情地址换账号后立即丢弃原订单和确认框，新账号只能看到自己的查询结果', async () => {
  setToken('first-session');
  const { calls } = responses({ 'GET /api/orders/OD1': [
    { body: order }, problem(404, 'ORDER_NOT_FOUND', '没有这张订单'),
  ] });
  renderPage(<PaymentBoundary><OrderPage /></PaymentBoundary>, detail);
  fireEvent.click(await screen.findByRole('button', { name: '放弃这个名额' }));
  act(() => setToken('second-session'));
  expect(screen.queryByText(order.dropTitle)).toBeNull();
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(await screen.findByText('找不到这张订单')).toBeVisible();
  expect(calls.filter(c => c.url === '/api/orders/OD1').map(c => c.headers.Authorization)).toEqual(['Bearer first-session', 'Bearer second-session']);
});

it('换账号后旧的列表请求晚返回也不会覆盖新账号订单', async () => {
  setToken('first-session');
  let finish!: (value: {body: ReturnType<typeof list>}) => void;
  const oldList = new Promise<{body: ReturnType<typeof list>}>(resolve => { finish = resolve; });
  const { calls } = responses({ 'GET /api/orders/me': [
    () => oldList, { body: list([{ ...order, orderNo: 'OD9', dropTitle: '新账号的发售' }]) },
  ] });
  renderPage(<PaymentBoundary><OrdersPage /></PaymentBoundary>);
  await waitFor(() => expect(calls.some(c => c.url.startsWith('/api/orders/me'))).toBe(true));
  act(() => setToken('second-session'));
  expect(await screen.findByRole('link', { name: '新账号的发售' })).toHaveAttribute('href', '/orders/OD9');
  await act(async () => { finish({ body: list([order], [pending]) }); await oldList; });
  expect(screen.queryByText(order.dropTitle)).toBeNull();
  expect(screen.queryByText('订单生成中')).toBeNull();
  expect(screen.getByRole('link', { name: '新账号的发售' })).toBeVisible();
});

it('旧账号的迟到 401 不注销新账号', async () => {
  let finish!: (value: {status: number}) => void;
  const delayed = new Promise<{status: number}>(resolve => { finish = resolve; });
  setToken('first-session');
  responses({ 'GET /api/orders/OD1': () => delayed });
  const result = api.get('/api/orders/OD1').catch((error: unknown) => error);
  setToken('second-session');
  finish({ status: 401 });
  expect(await result).toMatchObject({ status: 401 });
  expect(getToken()).toBe('second-session');
});

it('v1 中签没有订单时卡片保持原样，没有待付款或生成中的占位', async () => {
  responses({ 'GET /api/orders/me': { body: list([]) } });
  const { queryClient } = renderPage(<DrawOrder dropId={7} outcome="WON" schemaVersion={1} />);
  const key = [...paymentKeys(getSessionVersion()), 'list', 7, 1];
  await waitFor(() => expect(queryClient.getQueryState(key)?.status).toBe('success'));
  expect(screen.queryByRole('link')).toBeNull();
  expect(screen.queryByText('订单生成中')).toBeNull();
});

it('候补者的先到先得订单不会显示为递补', async () => {
  responses({ 'GET /api/orders/me': { body: list([{ ...order, source: 'FCFS' }]) } });
  const { queryClient } = renderPage(<DrawOrder dropId={7} outcome="WAITLIST" schemaVersion={2} />);
  const key = [...paymentKeys(getSessionVersion()), 'list', 7, 1];
  await waitFor(() => expect(queryClient.getQueryState(key)?.status).toBe('success'));
  expect(screen.queryByRole('link')).toBeNull();
});

it('候补轮到本人时，结果卡展示本场实际订单的轮次和付款入口', async () => {
  const { calls } = responses({ 'GET /api/orders/me': [
    { body: list([]) },
    { body: list([{ ...order, source: 'BACKFILL', slotRound: 2 }]) },
  ] });
  const { queryClient } = renderPage(<DrawOrder dropId={7} outcome="WAITLIST" schemaVersion={2} />);
  const key = [...paymentKeys(getSessionVersion()), 'list', 7, 1];
  await waitFor(() => expect(queryClient.getQueryState(key)?.status).toBe('success'));
  expect(calls.find(c => c.url.startsWith('/api/orders/me'))?.url).toContain('dropId=7');
  expect(screen.queryByRole('link')).toBeNull();
  await act(() => queryClient.refetchQueries({ queryKey: key }));
  expect(await screen.findByText('你从候补递补上来，第 2 轮')).toBeVisible();
  expect(screen.getByRole('link', { name: '去付款' })).toHaveAttribute('href', '/orders/OD1');
});

it('v2 刚公布时空页不显示受理占位，发单扫描完成后自动出现付款入口', async () => {
  responses({ 'GET /api/orders/me': [{ body: list([]) }, { body: list([order]) }] });
  renderPage(<DrawOrder dropId={7} outcome="WON" schemaVersion={2} />);
  expect(screen.queryByText('订单生成中')).toBeNull();
  expect(await screen.findByRole('link', { name: '去付款' }, { timeout: 6000 })).toHaveAttribute('href', '/orders/OD1');
});

it('LOST 沿用抽签卡已有结果，不查询订单、不显示支付入口', () => {
  const { calls } = responses({});
  renderPage(<DrawOrder dropId={7} outcome="LOST" schemaVersion={2} />);
  expect(screen.queryByRole('link')).toBeNull();
  expect(calls.filter(c => c.url.startsWith('/api/orders'))).toHaveLength(0);
});

it('免费已付款的中签单只可查看详情', async () => {
  responses({ 'GET /api/orders/me': { body: list([{ ...order, amountCents: 0, status: 'PAID' }]) } });
  renderPage(<OrdersPage />);
  expect(await screen.findByText('免费')).toBeVisible();
  expect(screen.getByRole('link', { name: '查看订单' })).toHaveAttribute('href', '/orders/OD1');
  expect(screen.queryByText('去付款')).toBeNull();
});

it('管理端按实际区间显示最后一号及真实释放数', async () => {
  responses({ 'GET /api/admin/drops/7/backfill': { body: {
    issuedAt: order.serverTime, backfillDeadline: order.expireAt, deadLetters: 1,
    buckets: [{ bucketKey: 'sku:12', skuName: '月光款', quota: 2147483647, lastRank: 1, nextRank: 2147483648,
      exhaustedReason: 'WAITLIST_EXHAUSTED', released: 2147483646, slots: [
        { slotNo: 1, slotCount: 1, round: 2, status: 'PAID' },
        { slotNo: 2, slotCount: 2147483646, round: 0, status: 'RELEASED' },
      ] }],
  } } });
  renderPage(<AdminBackfillPage />, { path: '/:dropId', url: '/7' });
  const rows = await screen.findAllByRole('row');
  expect(rows).toHaveLength(3);
  expect(rows[1]).toHaveTextContent('已付款');
  expect(rows[2]).toHaveTextContent('2–2147483647');
  expect(rows[2]).toHaveTextContent('已释放');
  expect(screen.getByText(/名额总数/)).toHaveTextContent('已释放 2147483646');
});

it('管理端把卡住数量和单笔退款重试、原因、渠道流水对应到订单', async () => {
  responses({ 'GET /api/admin/drops/7/orders': { body: {
    counts: { PENDING_PAYMENT: 0, PAID: 1, CLOSED: 0 }, refunds: { pending: 1, succeeded: 0, stuck: 1 },
    page: { size: 10, total: 1, page: 1, items: [{ ...order, userId: 3, status: 'PAID',
      payments: [{ paymentNo: 'PY2', status: 'SUCCEEDED' }],
      refunds: [{ refundNo: 'RF2', reason: 'DUPLICATE_PAYMENT', status: 'PENDING', attempts: 11 }] }] },
  } } });
  renderPage(<AdminOrdersPage />, { path: '/:dropId', url: '/7' });
  expect(await screen.findByText(/退款尝试超过 10 次/)).toHaveTextContent('退款尝试超过 10 次 1');
  fireEvent.click(screen.getByText(/支付流水 \(1\)/));
  expect(screen.getByText(/RF2/)).toHaveTextContent('重复付款 · 重试次数 11');
  expect(screen.getByText(/PY2/)).toHaveTextContent('已到账');
});
