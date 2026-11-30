import { describe, expect, it } from 'vitest';
import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RealNamePage } from './RealNamePage';
import { renderPage } from '../../test/render';
import { busy, mockFetch } from '../../test/fetchMock';
import { getToken, setToken } from '../../api/session';

const unverified = { id: 2, nickname: 'u', role: 'USER', phone: '170****0001', realNameVerified: false };

describe('实名页', () => {
  it('/me 回 503：显示「服务繁忙，稍后再试」和重试，不当成没实名（不显示绑定表单），不清 token', async () => {
    mockFetch({
      'GET /api/skin': { body: { skin: 'trendy-toy' } },
      'GET /api/users/me': [busy('1'), busy('1'), busy('1'), { body: unverified }],
    });
    const u = userEvent.setup();
    setToken('t');
    renderPage(<RealNamePage />, { path: '/me/real-name', url: '/me/real-name' });

    expect(await screen.findByText('服务繁忙，稍后再试', {}, { timeout: 5000 })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '提交实名' })).not.toBeInTheDocument();
    expect(screen.queryByLabelText('居民身份证号')).not.toBeInTheDocument();
    expect(getToken()).toBe('t');

    await u.click(screen.getByRole('button', { name: /重试/ }));
    expect(await screen.findByRole('button', { name: '提交实名' })).toBeInTheDocument();
  });
});
