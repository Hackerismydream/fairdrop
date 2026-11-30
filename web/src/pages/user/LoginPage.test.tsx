import { describe, expect, it, vi } from 'vitest';
import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { LoginPage } from './LoginPage';
import { renderPage } from '../../test/render';
import { busy, mockFetch, problem } from '../../test/fetchMock';
import { getToken } from '../../api/session';

const DEV_CODE = '482913';
const TOKEN = 'secret-token-value-for-test';

function spyConsole() {
  return (['log', 'info', 'warn', 'error', 'debug'] as const).map((m) => vi.spyOn(console, m));
}

describe('登录页', () => {
  it('dev 环境显示验证码并标明仅开发环境；60 秒冷却倒计时；登录后跳回；console 里没有验证码和 token', async () => {
    const spies = spyConsole();
    const { calls } = mockFetch({
      'GET /api/skin': { body: { skin: 'trendy-toy' } },
      'POST /api/auth/code': {
        body: { cooldownSeconds: 60, expiresInSeconds: 300, devCode: DEV_CODE, devNotice: '仅限 dev 环境：验证码直接放在响应里' },
      },
      'POST /api/auth/login': {
        body: {
          token: TOKEN,
          expiresInSeconds: 1800,
          user: { id: 2, nickname: '用户_abc', role: 'USER', phone: '170****0001', realNameVerified: false },
        },
      },
    });
    const user = userEvent.setup();
    renderPage(<LoginPage />, { path: '/login', url: '/login?redirect=%2Fdrops%2F1' });

    await user.type(screen.getByLabelText('手机号'), '17000000001');
    await user.click(screen.getByRole('button', { name: '获取验证码' }));

    expect(await screen.findByText('仅开发环境')).toBeInTheDocument();
    expect(screen.getByText(DEV_CODE)).toBeInTheDocument();
    const resend = screen.getByRole('button', { name: /秒后可重发/ });
    expect(resend).toBeDisabled();
    expect(resend).toHaveTextContent('60 秒后可重发');

    await user.click(screen.getByRole('button', { name: '填入验证码' }));
    expect(screen.getByLabelText('验证码')).toHaveValue(DEV_CODE);
    await user.click(screen.getByRole("button", { name: /^登\s?录$/ }));

    await waitFor(() => expect(screen.getByTestId('elsewhere')).toBeInTheDocument());
    expect(getToken()).toBe(TOKEN);
    expect(calls.find((c) => c.url === '/api/auth/login')?.body).toEqual({ phone: '17000000001', code: DEV_CODE });

    for (const spy of spies) {
      for (const args of spy.mock.calls) {
        const text = args.map((a) => String(a)).join(' ');
        expect(text).not.toContain(DEV_CODE);
        expect(text).not.toContain(TOKEN);
      }
    }
  });

  it('429：按 Retry-After 倒计时', async () => {
    mockFetch({
      'GET /api/skin': { body: { skin: 'trendy-toy' } },
      'POST /api/auth/code': {
        ...problem(429, 'CODE_SEND_TOO_FREQUENT', '验证码发送太频繁，请 37 秒后再试'),
        headers: { 'Retry-After': '37' },
      },
    });
    const user = userEvent.setup();
    renderPage(<LoginPage />, { path: '/login', url: '/login' });
    await user.type(screen.getByLabelText('手机号'), '17000000002');
    await user.click(screen.getByRole('button', { name: '获取验证码' }));
    expect(await screen.findByText('验证码发送太频繁，请 37 秒后再试')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /秒后可重发/ })).toHaveTextContent('37 秒后可重发');
  });

  it('登录回 503：提示稍后再点登录，不自动重发，登录按钮保持可点', async () => {
    const { calls } = mockFetch({
      'GET /api/skin': { body: { skin: 'trendy-toy' } },
      'POST /api/auth/login': busy('1'),
    });
    const user = userEvent.setup();
    renderPage(<LoginPage />, { path: '/login', url: '/login' });
    await user.type(screen.getByLabelText('手机号'), '17000000004');
    await user.type(screen.getByLabelText('验证码'), '123456');
    await user.click(screen.getByRole('button', { name: /^登\s?录$/ }));

    expect(
      await screen.findByText('服务繁忙，请稍后再点登录；提示验证码失效的话，再重新获取验证码'),
    ).toBeInTheDocument();
    // 等过 Retry-After 再看：没有自动重发
    await new Promise((r) => setTimeout(r, 1500));
    expect(calls.filter((c) => c.url === '/api/auth/login')).toHaveLength(1);
    expect(screen.getByRole('button', { name: /^登\s?录$/ })).toBeEnabled();
    expect(getToken()).toBeNull();
  });

  it('验证码错了提示在验证码下面', async () => {
    mockFetch({
      'GET /api/skin': { body: { skin: 'trendy-toy' } },
      'POST /api/auth/login': problem(400, 'CODE_MISMATCH', '验证码错误'),
    });
    const user = userEvent.setup();
    renderPage(<LoginPage />, { path: '/login', url: '/login' });
    await user.type(screen.getByLabelText('手机号'), '17000000003');
    await user.type(screen.getByLabelText('验证码'), '000000');
    await user.click(screen.getByRole("button", { name: /^登\s?录$/ }));
    expect(await screen.findByText('验证码错误')).toBeInTheDocument();
    expect(getToken()).toBeNull();
  });
});
