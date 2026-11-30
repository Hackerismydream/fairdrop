import { describe, expect, it } from 'vitest';
import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RequireAdmin } from './guards';
import { renderPage } from '../test/render';
import { busy, mockFetch, problem } from '../test/fetchMock';
import { getToken, setToken } from '../api/session';

const skin = { 'GET /api/skin': { body: { skin: 'trendy-toy' } } };
const user = { id: 2, nickname: 'u', role: 'USER', phone: '170****0001', realNameVerified: true };
const admin = { id: 1, nickname: 'a', role: 'ADMIN', phone: '138****0000', realNameVerified: false };

function renderAdmin() {
  setToken('t');
  return renderPage(
    <RequireAdmin>
      <div>管理端内容</div>
    </RequireAdmin>,
    { path: '/admin', url: '/admin' },
  );
}

describe('RequireAdmin', () => {
  it('/me 回 503：显示「服务繁忙，稍后再试」和重试，不显示「需要管理员权限」，不清 token；重试成功就进得去', async () => {
    const { calls } = mockFetch({
      ...skin,
      // 一次查询加两次自动重试都是 503，这次查询才算失败
      'GET /api/users/me': [busy('1'), busy('1'), busy('1'), { body: admin }],
    });
    const u = userEvent.setup();
    renderAdmin();

    expect(await screen.findByText('服务繁忙，稍后再试', {}, { timeout: 5000 })).toBeInTheDocument();
    expect(screen.getByText('服务繁忙，请稍后重试')).toBeInTheDocument();
    expect(screen.queryByText('需要管理员权限')).not.toBeInTheDocument();
    expect(screen.queryByText('管理端内容')).not.toBeInTheDocument();
    expect(getToken()).toBe('t');
    expect(calls.filter((c) => c.url === '/api/users/me')).toHaveLength(3);

    await u.click(screen.getByRole('button', { name: /重试/ }));
    expect(await screen.findByText('管理端内容')).toBeInTheDocument();
    expect(getToken()).toBe('t');
  });

  it('普通用户照旧是「需要管理员权限」', async () => {
    mockFetch({ ...skin, 'GET /api/users/me': { body: user } });
    renderAdmin();
    expect(await screen.findByText('需要管理员权限')).toBeInTheDocument();
    expect(screen.queryByText('服务繁忙，稍后再试')).not.toBeInTheDocument();
  });

  it('/me 回 401：清 token，去登录页', async () => {
    mockFetch({ ...skin, 'GET /api/users/me': problem(401, 'UNAUTHENTICATED', '请先登录') });
    renderAdmin();
    expect(await screen.findByTestId('elsewhere')).toBeInTheDocument();
    expect(getToken()).toBeNull();
  });
});
