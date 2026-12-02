import { expect, it } from 'vitest';
import { fireEvent, screen } from '@testing-library/react';
import { mockFetch } from '../test/fetchMock';
import { renderPage } from '../test/render';
import { TerminalPage } from './PickupPages';

it('仅首次核销提示交货，重扫展示原凭据并提醒勿重复交货', async () => {
  const receipt = { orderNo: 'SMOKE-A', storeId: 3, terminalId: 4, redeemedAt: '2026-12-03T00:01:00' };
  mockFetch({ 'GET /api/skin': { body: { skin: 'trendy-toy' } }, 'POST /api/pickup/scan': [
    { body: { firstRedemption: true, receipt } }, { body: { firstRedemption: false, receipt } },
  ] });
  renderPage(<TerminalPage />);
  fireEvent.change(screen.getByLabelText('提货码'), { target: { value: 'smoke' } });
  fireEvent.click(screen.getByRole('button', { name: /核\s*销/ }));
  expect(await screen.findByText('首次核销，可以交货')).toBeVisible();
  fireEvent.click(screen.getByRole('button', { name: /核\s*销/ }));
  expect(await screen.findByText('已核销，请勿再次交货')).toBeVisible();
  expect(screen.getByRole('status')).toHaveTextContent(receipt.orderNo);
  expect(screen.queryByText('首次核销，可以交货')).toBeNull();
});
