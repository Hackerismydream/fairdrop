import { expect, it } from 'vitest';
import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { renderPage } from '../../test/render';
import { mockFetch } from '../../test/fetchMock';
import { FcfsSalesPage } from './FcfsSalesPage';

it('历史流水都已结算时仍能打开人工项定位订单，队列读失败显示未知', async () => {
  const time = '2026-12-01T01:00:00Z';
  mockFetch({
    'GET /api/skin': { body: { skin: 'trendy-toy' } },
    'GET /api/admin/drops/4/fcfs': { body: {
      backfillFinished: true, sellable: [], sales: [{
        saleId: 19, phase: 'CLOSED', status: 'SETTLED', opensAt: time, closesAt: time, skus: [],
        deadLetters: null, transfers: { done: 0, started: 0 },
        manualItems: [{ reason: 'REDIS_LOSS', skuId: 7, orderNos: ['FDprior'], losses: { FDprior: 'CLAIM_LOST' },
          expected: 1, actual: 0 }],
        reconcileRuns: Array.from({ length: 20 }, () => ({ skuId: 7, createdAt: time, action: 'NONE', diff: 0 })),
      }],
    } },
  });
  renderPage(<FcfsSalesPage />, { path: '/admin/drops/:dropId/fcfs', url: '/admin/drops/4/fcfs' });
  expect(await screen.findByText(/死信 暂不可读/)).toBeVisible();
  expect(screen.getAllByText(/NONE/)).toHaveLength(20);
  await userEvent.click(screen.getByText('人工核对（1 项）'));
  expect(screen.getByText(/款式 7 · REDIS_LOSS/)).toBeVisible();
  expect(screen.getByText('FDprior CLAIM_LOST')).toBeVisible();
});
