import { act, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, it, vi } from 'vitest';
import { busy, mockFetch, problem } from '../../test/fetchMock';
import { renderPage } from '../../test/render';
import { AdminDrawPage } from './AdminDrawPage';
import { fetchReadiness, queryKeys } from '../../api/endpoints';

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

const snapshot = JSON.stringify({ dropId: 7, skus: [], beacon: { round: 5, chain: { source: 'fixed', period: 3, genesis: 1 } } });
const route = { path: '/admin/drops/:dropId/draw', url: '/admin/drops/7/draw' };

it.each([
  ['FROZEN', '名单已冻结'], ['COMMITTED', '名单已承诺'], ['SEEDED', '已取得随机数'],
  ['DRAWN', '排名已生成'], ['PUBLISHED', '结果已公布'], ['CANCELLED', '已取消'],
])('%s 直接进入控制台只读取进度和名单', async (status, title) => {
  const { calls } = mockFetch({
    ...base,
    'GET /api/admin/drops/7/draw': { body: { status, configSnapshot: snapshot } },
    'GET /api/admin/drops/7/draw/exclusions': { body: [] },
  });
  renderPage(<AdminDrawPage />, route);
  expect(await screen.findByRole('heading', { name: title })).toBeVisible();
  expect(screen.getByRole('link', { name: status === 'CANCELLED' ? '查看取消记录' : '查看抽签公示' })).toHaveAttribute('href', '/drops/7/draw');
  expect(screen.queryByText('开抽前检查')).toBeNull();
  expect(calls.some(c => c.url.endsWith('/draw-readiness'))).toBe(false);
});

it('控制台已进入承诺阶段时，到达的旧就绪结论不会再展示', async () => {
  let release!: () => void;
  const waiting = new Promise<void>(resolve => { release = resolve; });
  const { calls } = mockFetch({
    ...base,
    'GET /api/admin/drops/7/draw': ['PENDING', 'COMMITTED'].map(status => ({
      body: { status, configSnapshot: snapshot, freezeAt: '2026-12-01T08:00:00Z', waitingForRandomness: status === 'COMMITTED' },
    })),
    'GET /api/admin/drops/7/draw-readiness': [
      { body: { ready: false, reasons: ['队列还有消息'] } },
      async () => { await waiting; return { body: { ready: true, reasons: [] } }; },
    ],
    'GET /api/admin/drops/7/draw/exclusions': { body: [] },
  });
  const { queryClient } = renderPage(<AdminDrawPage />, route);
  expect(await screen.findByText('队列还有消息')).toBeVisible();
  expect(screen.getByRole('button', { name: '立即冻结' })).toBeDisabled();
  const reading = queryClient.invalidateQueries({ queryKey: queryKeys.readiness(7) });
  await waitFor(() => expect(calls.filter(c => c.url.endsWith('/draw-readiness'))).toHaveLength(2));
  await act(() => queryClient.invalidateQueries({ queryKey: ['admin', 'draw', 7] }));
  expect(await screen.findByText(/等第 5 轮随机数/)).toBeVisible();
  await act(async () => { release(); await reading; });
  expect(screen.queryByText('可以开抽')).toBeNull();
  expect(screen.queryByText('查看检查明细')).toBeNull();
  expect(screen.getByRole('link', { name: '查看抽签公示' })).toBeVisible();
});

it.each(['PENDING', 'CANCELLED'] as const)('带 Retry-After 的就绪查询只在仍为 PENDING 时重试：%s', async status => {
  let firstSignal: AbortSignal | null | undefined;
  let release!: () => void;
  const waiting = new Promise<void>(resolve => { release = resolve; });
  const { calls } = mockFetch({
    ...base,
    'GET /api/admin/drops/7/draw': ['PENDING', status].map(stage => ({
      body: { status: stage, configSnapshot: snapshot },
    })),
    'GET /api/admin/drops/7/draw-readiness': [
      async init => {
        firstSignal = init?.signal;
        await waiting;
        return busy('1');
      },
      busy('1'),
      { body: { ready: true, reasons: [] } },
    ],
    'GET /api/admin/drops/8/draw-readiness': async () => {
      await waiting;
      return { body: { ready: false, reasons: ['另一场队列还有消息'] } };
    },
    'GET /api/admin/drops/7/draw/exclusions': { body: [] },
  });
  const reads = () => calls.filter(call => call.url.endsWith('/7/draw-readiness')).length;
  const { queryClient } = renderPage(<AdminDrawPage />, route);
  await waitFor(() => expect(reads()).toBe(1));
  const otherDrop = queryClient.query({
    queryKey: queryKeys.readiness(8), queryFn: ({ signal }) => fetchReadiness(8, signal),
  });
  if (status === 'CANCELLED') {
    await act(() => queryClient.invalidateQueries({ queryKey: ['admin', 'draw', 7] }));
    expect(await screen.findByRole('heading', { name: '已取消' })).toBeVisible();
  }

  vi.useFakeTimers();
  try {
    await act(async () => {
      release();
      await vi.advanceTimersByTimeAsync(2100);
    });
    if (status === 'CANCELLED') {
      expect(reads()).toBe(1);
      expect(screen.queryByRole('button', { name: '立即冻结' })).toBeNull();
    } else {
      expect(reads()).toBe(3);
      expect(screen.getByText('可以开抽')).toBeVisible();
      expect(screen.getByRole('button', { name: '立即冻结' })).toBeEnabled();
    }
    expect(firstSignal?.aborted).toBe(status === 'CANCELLED');
    await expect(otherDrop).resolves.toMatchObject({ reasons: ['另一场队列还有消息'] });
  } finally {
    vi.useRealTimers();
  }
});
