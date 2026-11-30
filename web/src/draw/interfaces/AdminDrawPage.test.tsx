import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, it } from 'vitest';
import { mockFetch, problem } from '../../test/fetchMock';
import { renderPage } from '../../test/render';
import { AdminDrawPage } from './AdminDrawPage';

const base = {
  'GET /api/skin': { body: { skin: 'trendy-toy' } },
  'GET /api/drops': { body: { serverTime: '2026-12-01T08:00:00', drops: [] } },
};

it('管理员在过期的就绪快照上冻结，看到服务端重新检查的每条原因', async () => {
  const { calls } = mockFetch({
    ...base,
    'GET /api/admin/drops/7/draw': { body: {
      status: 'PENDING', configSnapshot: JSON.stringify({ dropId: 7, skus: [], beacon: { round: 5, chain: { source: 'fixed', period: 3, genesis: 1 } } }),
      freezeAt: '2026-12-01T08:00:00.000+08:00', waitingForRandomness: false,
    } },
    'GET /api/admin/drops/7/draw-readiness': { body: { ready: true, reasons: [] } },
    'GET /api/admin/drops/7/draw/exclusions': { body: [] },
    'POST /api/admin/drops/7/draw': problem(409, 'DRAW_NOT_READY', '开抽前检查未通过', { reasons: ['主队列尚有消息', 'Stream 尚有积压'] }),
  });
  const user = userEvent.setup();
  renderPage(<AdminDrawPage />, { path: '/admin/drops/:dropId/draw', url: '/admin/drops/7/draw' });
  await user.click(await screen.findByRole('button', { name: '立即冻结' }));
  await user.click(await screen.findByRole('button', { name: '确认冻结' }));
  expect(await screen.findByText('主队列尚有消息')).toBeVisible();
  expect(screen.getByText('Stream 尚有积压')).toBeVisible();
  expect(calls.filter(c => c.method === 'POST')).toHaveLength(1);
});

it('不可见发售直接打开控制台只显示 404 空状态，不能编辑剔除', async () => {
  const { calls } = mockFetch({ ...base, 'GET /api/admin/drops/7/draw': problem(404, 'DROP_NOT_FOUND', '发售不存在') });
  renderPage(<AdminDrawPage />, { path: '/admin/drops/:dropId/draw', url: '/admin/drops/7/draw' });
  expect(await screen.findByText('发售不存在或已取消')).toBeVisible();
  expect(within(document.body).queryByRole('button', { name: '添加剔除' })).toBeNull();
  expect(calls.some(c => c.url.endsWith('/exclusions'))).toBe(false);
});
