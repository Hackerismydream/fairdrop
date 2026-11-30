import { fireEvent, screen, waitFor } from '@testing-library/react';
import { expect, it } from 'vitest';
import { mockFetch } from '../../test/fetchMock';
import { renderPage } from '../../test/render';
import { DropDetailPage } from '../user/DropDetailPage';
import { DropEditPage } from './DropEditPage';

it('款式缺价时不显示免费，编辑只改标题不能把缺价写成零', async () => {
  const skus = [undefined, 0, 230, 1999].map((priceCents, i) => ({
    id: i + 1, name: '款式' + i, totalQuota: 2, priceCents,
  }));
  const drop = { id: 7, title: '新春发售', status: 'DRAFT', skin: 'trendy-toy', skus,
    opensAt: '2030-01-01T00:00:00', closesAt: '2030-01-02T00:00:00', drawAt: '2030-01-03T00:00:00', paymentWindowMinutes: 30 };
  const { calls } = mockFetch({
    'GET /api/skin': { body: { skin: 'trendy-toy' } },
    'GET /api/drops': { body: { serverTime: '2030-01-01T01:00:00', drops: [{ ...drop, status: 'PUBLISHED' }] } },
    'GET /api/admin/drops/7': { body: drop },
    'PUT /api/admin/drops/7': { body: drop },
  });
  const detail = renderPage(<DropDetailPage />, { path: '/drops/:dropId', url: '/drops/7' });
  const options = await screen.findAllByRole('radio');
  expect(options[0]).not.toHaveAccessibleName(/免费|¥/);
  expect(options[1]).toHaveAccessibleName(/免费/);
  expect(options[2]).toHaveAccessibleName(/¥2\.30/);
  expect(options[3]).toHaveAccessibleName(/¥19\.99/);
  detail.unmount();

  renderPage(<DropEditPage />, { path: '/admin/drops/:dropId/edit', url: '/admin/drops/7/edit' });
  const fields = await screen.findAllByRole('spinbutton', { name: '价格（元）' });
  expect(fields[0]).toHaveValue('');
  fireEvent.change(screen.getByRole('textbox', { name: '标题' }), { target: { value: '改名' } });
  fireEvent.click(screen.getByRole('button', { name: /保存草稿/ }));
  await screen.findByText('请填写价格，免费填写 0');
  expect(calls.some(c => c.method === 'PUT')).toBe(false);
  fireEvent.change(fields[0]!, { target: { value: '0' } });
  fireEvent.click(screen.getByRole('button', { name: /保存草稿/ }));
  await waitFor(() => expect(calls.find(c => c.method === 'PUT')?.body).toMatchObject({ title: '改名',
    skus: [0, 0, 230, 1999].map(priceCents => ({ priceCents })) }));
});
