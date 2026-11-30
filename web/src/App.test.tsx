import { afterEach, describe, expect, it } from 'vitest';
import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { App } from './App';
import { createQueryClient } from './queryClient';
import { queryKeys } from './api/endpoints';
import { getToken, setToken } from './api/session';
import { busy, mockFetch, problem } from './test/fetchMock';

afterEach(() => window.history.replaceState(null, '', '/'));

describe('应用入口', () => {
  it.each([500, 503])('主题查询回 %i、没有 Retry-After 时只读一次，使用默认主题', async (status) => {
    const { calls } = mockFetch({ 'GET /api/skin': problem(status, 'UNAVAILABLE', '暂不可用') });
    const client = createQueryClient();
    window.history.replaceState(null, '', '/login');
    render(<App queryClient={client} />);
    await waitFor(() => expect(client.getQueryState(queryKeys.skin)?.status).toBe('error'), { timeout: 4000 });
    expect(calls.filter((c) => c.url === '/api/skin')).toHaveLength(1);
    expect(screen.getByText(/外壳 trendy-toy/)).toBeInTheDocument();
  });

  it('会话过期后用另一账号登录，旧页和迟到的翻页响应都不能进入新列表', async () => {
    const first = { id: 1, nickname: '账号甲', role: 'USER', realNameVerified: true };
    const second = { ...first, id: 2, nickname: '账号乙' };
    const firstItem = {
      dropId: 7, dropTitle: '甲的登记', dropStatus: 'DRAWN', phase: 'CLOSED', skuId: 12,
      entryRef: 'aaaaaaaaaaaaaaaa', drawResult: { outcome: 'WAITLIST', waitlistPosition: 1 },
    };
    const firstPage = { items: [firstItem], page: 1, size: 20, hasMore: true };
    let finishOldPage!: () => void;
    let finishNewPage!: () => void;
    const oldPage = new Promise<void>(resolve => { finishOldPage = resolve; });
    const newPage = new Promise<void>(resolve => { finishNewPage = resolve; });
    const { calls } = mockFetch({
      'GET /api/skin': { body: { skin: 'trendy-toy' } },
      'GET /api/drops': { body: { serverTime: '2026-12-01T08:00:00', drops: [] } },
      'GET /api/users/me': [{ body: first }, problem(401, 'UNAUTHENTICATED', '请先登录')],
      'POST /api/auth/login': { body: { token: 'second', user: second } },
      'GET /api/users/me/registrations': async (init, url) => {
        if (new Headers(init?.headers).get('Authorization') === 'Bearer second') {
          await newPage;
          return { body: { ...firstPage, hasMore: false, items: [{ ...firstItem, entryRef: 'bbbbbbbbbbbbbbbb',
            dropTitle: '乙的登记', drawResult: { outcome: 'WON' } }] } };
        }
        if (url.includes('page=2')) {
          await oldPage;
          return { body: { ...firstPage, page: 2, hasMore: false } };
        }
        return { body: firstPage };
      },
    });
    setToken('first');
    const client = createQueryClient();
    window.history.replaceState(null, '', '/me');
    render(<App queryClient={client} />);
    expect(await screen.findByText(firstItem.entryRef)).toBeVisible();
    expect(screen.getByText('候补第 1 位')).toBeVisible();
    const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: '加载更多' }));
    await waitFor(() => expect(calls.some(c => c.url.includes('page=2'))).toBe(true));
    await act(() => client.invalidateQueries({ queryKey: queryKeys.me }));
    await screen.findByRole('heading', { name: '登录' });
    expect(window.location.search).toContain('expired=1');
    expect(await screen.findByText('登录已失效，请重新登录')).toBeVisible();
    await user.type(screen.getByLabelText('手机号'), '17000000002');
    await user.type(screen.getByLabelText('验证码'), '123456');
    await user.click(screen.getByRole('button', { name: /^登\s*录$/ }));
    expect(await screen.findByRole('heading', { name: second.nickname })).toBeVisible();
    await waitFor(() => expect(calls.some(c => c.url.includes('/registrations?') && c.headers.Authorization === 'Bearer second')).toBe(true));
    expect(screen.queryByText(firstItem.entryRef)).toBeNull();
    expect(screen.queryByText('候补第 1 位')).toBeNull();
    await act(async () => { finishOldPage(); await oldPage; });
    expect(screen.queryByText(firstItem.entryRef)).toBeNull();
    await act(async () => { finishNewPage(); await newPage; });
    expect(await screen.findByText('bbbbbbbbbbbbbbbb')).toBeVisible();
    expect(screen.getByText('中签')).toBeVisible();
    expect(screen.queryByText(firstItem.entryRef)).toBeNull();
  });

  it.each(['/me/real-name', '/admin'])('%s 刷新已有账号资料失败时，实名和权限判断都等待重试', async (url) => {
    const account = { id: 2, nickname: 'u', role: 'USER', phone: '170****0001', realNameVerified: false };
    const { calls } = mockFetch({
      'GET /api/skin': { body: { skin: 'trendy-toy' } },
      'GET /api/users/me': [busy('1'), busy('1'), busy('1'), { body: account }],
    });
    setToken('t');
    const client = createQueryClient();
    client.setQueryData(queryKeys.currentMe(), account, { updatedAt: Date.now() - 61_000 });
    window.history.replaceState(null, '', url);
    render(<App queryClient={client} />);
    await screen.findAllByText('服务繁忙，稍后再试', {}, { timeout: 5000 });
    expect(calls.filter((c) => c.url === '/api/users/me')).toHaveLength(3);
    expect(getToken()).toBe('t');
    expect(screen.queryByRole('button', { name: '提交实名' })).not.toBeInTheDocument();
    expect(screen.queryByText('需要管理员权限')).not.toBeInTheDocument();
    const user = userEvent.setup();
    if (url === '/me/real-name') {
      const menu = screen.getByRole('button', { name: '账号菜单' });
      expect(menu).toHaveTextContent(account.phone);
      await user.click(menu);
      expect(within(await screen.findByRole('menu')).queryByText('去实名')).not.toBeInTheDocument();
    }
    await user.click(screen.getAllByRole('button', { name: /重试/ })[0]!);
    expect(await screen.findByText(url === '/admin' ? '需要管理员权限' : '提交实名')).toBeInTheDocument();
  });
});
