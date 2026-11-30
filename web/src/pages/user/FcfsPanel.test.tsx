import { expect, it } from 'vitest';
import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { mockFetch, busy } from '../../test/fetchMock';
import { setToken } from '../../api/session';
import { renderPage } from '../../test/render';
import { FcfsPanel } from './FcfsPanel';

const empty = { body: { page: { items: [] }, pending: [] } };
const base = {
  'GET /api/skin': { body: { skin: 'trendy-toy' } },
  'GET /api/users/me': { body: { id: 2, role: 'USER' } },
  'GET /api/drops/1/fcfs': {
    body: {
      serverTime: '2026-11-01T12:00:00Z',
      sale: {
        saleId: 1,
        phase: 'OPEN',
        opensAt: '2026-11-01T12:00:00Z',
        skus: [{ skuId: 2, skuName: '白熊', quantity: 2, priceCents: 59900, soldOut: false }],
      },
    },
  },
  'GET /api/drops/1/fcfs/me': { body: { compensated: [], rejected: [] } },
  'GET /api/orders/me': empty,
};
function show() {
  setToken('demo-token');
  renderPage(<FcfsPanel id={1} />);
}
async function clickPurchase() {
  const button = await waitFor(() => {
    const current = screen.getByRole('button', { name: '立即购买' });
    expect(current).toBeEnabled();
    return current;
  });
  await userEvent.click(button);
  return button;
}
it('收到 503 后只自动重试一次，同一款式随后可以手动再抢', async () => {
  const { calls } = mockFetch({ ...base, 'POST /api/drops/1/fcfs/purchases': busy('1') });
  show();
  const buy = await clickPurchase();
  expect(await screen.findByText(/人太多，正在重试/)).toBeVisible();
  await waitFor(() => expect(buy).toBeEnabled(), { timeout: 3000 });
  expect(calls.filter((c) => c.method === 'POST').map((c) => c.body)).toEqual([{ skuId: 2 }, { skuId: 2 }]);
});
it('落库前链接到我的订单，落库后链到本人的付款详情', async () => {
  let stage = 0;
  mockFetch({
    ...base,
    'POST /api/drops/1/fcfs/purchases': () => {
      stage = 1;
      return { status: 202, body: { orderNo: 'F1', skuId: 2, result: 'PROCESSING' } };
    },
    'GET /api/orders/me': () =>
      stage === 0
        ? empty
        : stage === 1
          ? { body: { pending: [{ orderNo: 'F1' }], page: { items: [] } } }
          : { body: { pending: [], page: { items: [{ orderNo: 'F1', status: 'PENDING_PAYMENT' }] } } },
  });
  show();
  await clickPurchase();
  expect(await screen.findByRole('link', { name: '我的订单' })).toHaveAttribute('href', '/me/orders');
  stage = 2;
  expect(await screen.findByRole('link', { name: '查看订单并去付款' }, { timeout: 5000 })).toHaveAttribute(
    'href',
    '/orders/F1',
  );
});
it('新预留存在时隐藏旧补偿，售罄的款式禁用购买', async () => {
  mockFetch({
    ...base,
    'GET /api/orders/me': { body: { pending: [{ orderNo: 'NEW' }], page: { items: [] } } },
    'GET /api/drops/1/fcfs/me': { body: { rejected: [], compensated: [{ orderNo: 'OLD', skuName: '白熊' }] } },
    'GET /api/drops/1/fcfs': {
      body: {
        serverTime: new Date().toISOString(),
        sale: {
          phase: 'OPEN',
          skus: [{ skuId: 2, skuName: '白熊', priceCents: 59900, quantity: 1, soldOut: true }],
        },
      },
    },
  });
  show();
  expect(await screen.findByRole('link', { name: '我的订单' })).toBeVisible();
  expect(screen.queryByText(/OLD/)).toBeNull();
  expect(screen.getByRole('button', { name: '已售罄' })).toBeDisabled();
});

it('零元订单直接已付款时可查看订单', async () => {
  mockFetch({
    ...base,
    'GET /api/orders/me': { body: { pending: [], page: { items: [{ orderNo: 'PAID1', status: 'PAID' }] } } },
  });
  show();
  expect(await screen.findByRole('link', { name: '查看订单' })).toHaveAttribute('href', '/orders/PAID1');
  expect(screen.queryByRole('link', { name: '查看订单并去付款' })).toBeNull();
});

it('预留补偿后可以再买，新预留会替换旧单号的提示', async () => {
  let purchases = 0;
  mockFetch({
    ...base,
    'POST /api/drops/1/fcfs/purchases': () => {
      purchases++;
      return { status: 202, body: { orderNo: purchases === 1 ? 'OLD' : 'NEW', skuId: 2, result: 'PROCESSING' } };
    },
    'GET /api/drops/1/fcfs/me': () => ({
      body: { rejected: [], compensated: purchases ? [{ orderNo: 'OLD', skuName: '白熊' }] : [] },
    }),
    'GET /api/orders/me': () =>
      purchases < 2 ? empty : { body: { page: { items: [] }, pending: [{ orderNo: 'NEW', status: 'CREATING' }] } },
  });
  show();
  await clickPurchase();
  expect(await screen.findByText(/OLD.*名额已经退回.*可以再抢一次/)).toBeVisible();
  await clickPurchase();
  expect(await screen.findByText(/订单生成中/)).toBeVisible();
  expect(screen.queryByText(/OLD/)).toBeNull();
});
