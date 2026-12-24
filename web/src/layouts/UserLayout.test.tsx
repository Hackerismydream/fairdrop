import { describe, expect, it } from 'vitest';
import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { UserLayout } from './UserLayout';
import { renderPage } from '../test/render';
import { busy, mockFetch } from '../test/fetchMock';
import { queryKeys } from '../api/endpoints';
import { getToken, setToken } from '../api/session';

const skin = { 'GET /api/skin': { body: { skin: 'trendy-toy' } } };
const unverified = { id: 2, nickname: 'u', role: 'USER', phone: '170****0001', realNameVerified: false };

function renderLayout() {
  setToken('t');
  return renderPage(<UserLayout />);
}

describe('用户端外框', () => {
  it('/me 回 503：显示「服务繁忙，稍后再试」和重试，账号菜单里不显示「去实名」，不清 token', async () => {
    mockFetch({ ...skin, 'GET /api/users/me': [busy('1'), busy('1'), busy('1'), { body: unverified }] });
    const u = userEvent.setup();
    renderLayout();

    const banner = await screen.findByRole('alert', {}, { timeout: 5000 });
    expect(banner).toHaveTextContent('服务繁忙，稍后再试');
    expect(getToken()).toBe('t');

    await u.click(screen.getByRole('button', { name: '账号菜单' }));
    expect(await screen.findByRole('menuitem', { name: /退出登录/ })).toBeInTheDocument();
    expect(screen.queryByRole('menuitem', { name: /去实名/ })).not.toBeInTheDocument();

    // 重试成功：横幅消失，菜单里照实显示「去实名」
    await u.click(screen.getByRole('button', { name: /重\s?试/ }));
    await waitFor(() => expect(screen.queryByText('服务繁忙，稍后再试')).not.toBeInTheDocument());
    // 点重试时菜单收起来了，再打开
    await u.click(screen.getByRole('button', { name: '账号菜单' }));
    expect(await screen.findByRole('menuitem', { name: /去实名/ })).toBeInTheDocument();
  });

  it('登出回 503：照样清掉本地的 token', async () => {
    const { calls } = mockFetch({
      ...skin,
      'GET /api/users/me': { body: unverified },
      'POST /api/auth/logout': busy('1'),
    });
    const u = userEvent.setup();
    const { queryClient } = renderLayout();
    const privateKey = [...queryKeys.myRegistrationList, unverified.id];
    queryClient.setQueryData(privateKey, { pages: [] });
    await u.click(await screen.findByRole('button', { name: '账号菜单' }));
    await u.click(await screen.findByRole('menuitem', { name: /退出登录/ }));
    await waitFor(() => expect(getToken()).toBeNull());
    expect(queryClient.getQueryData(privateKey)).toBeUndefined();
    expect(queryClient.getQueryData(queryKeys.skin)).toEqual(skin['GET /api/skin'].body);
    expect(calls.filter((c) => c.url === '/api/auth/logout')).toHaveLength(1);
  });
});
