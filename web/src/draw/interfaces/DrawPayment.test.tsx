import { act, screen, waitFor, within } from '@testing-library/react';
import { expect, it } from 'vitest';
import { setToken } from '../../api/session';
import { DropDetailPage } from '../../pages/user/DropDetailPage';
import { mockFetch } from '../../test/fetchMock';
import { renderPage } from '../../test/render';

it('停在同一发售切换用户，旧中签订单迟到不会进入新用户的 LOST 结果卡', async () => {
  let finish!: () => void;
  const delayed = new Promise<void>(resolve => { finish = resolve; });
  const owner = (init?: RequestInit) => new Headers(init?.headers).get('Authorization') === 'Bearer first' ? 1 : 2;
  const { calls } = mockFetch({
    'GET /api/skin': { body: { skin: 'trendy-toy' } },
    'GET /api/users/me': init => ({ body: { id: owner(init), role: 'USER' } }),
    'GET /api/drops': { body: { serverTime: new Date().toISOString(), drops: [] } },
    'GET /api/drops/7/draw': { body: {
      status: 'PUBLISHED', winnersByBucket: { 'sku:3': 1 }, configSnapshot: JSON.stringify({
        schemaVersion: 2, dropId: 7, skus: [{ id: 3, name: '月光', quota: 1, priceCents: 1999 }],
        beacon: { round: 5, chain: { source: 'fixed', period: 3, genesis: 1 } },
      }),
    } },
    'GET /api/drops/7/draw/me': init => ({ body: { drawStatus: 'PUBLISHED', entry: 'ENTERED', skuId: 3, skuName: '月光',
      entryRef: 'entry-' + owner(init), drawResult: { outcome: owner(init) === 1 ? 'WON' : 'LOST', bucketRank: owner(init) } } }),
    'GET /api/orders/me': async () => {
      await delayed;
      return { body: { pending: [], page: { page: 1, size: 10, total: 1, items: [{
        orderNo: 'A1', dropId: 7, source: 'DRAW', status: 'PAID', serverTime: new Date().toISOString(),
      }] } } };
    },
  });
  setToken('first');
  renderPage(<DropDetailPage />, { path: '/drops/:dropId', url: '/drops/7' });
  const orderRequests = () => calls.filter(c => c.url.startsWith('/api/orders/'));
  await waitFor(() => expect(orderRequests()).toHaveLength(1));
  act(() => setToken('second'));
  await screen.findByText('entry-2');
  await act(async () => { finish(); await delayed; });
  const card = within(screen.getByRole('region', { name: '我的结果' }));
  expect(card.getByText('名额已转先到先得')).toBeVisible();
  expect(card.queryByText('entry-1')).toBeNull();
  expect(card.queryByRole('link')).toBeNull();
  expect(orderRequests().map(c => c.headers.Authorization)).toEqual(['Bearer first']);
});
