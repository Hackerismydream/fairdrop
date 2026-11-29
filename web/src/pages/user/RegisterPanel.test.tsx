import { describe, expect, it } from 'vitest';
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RegisterPanel } from './RegisterPanel';
import { renderPage } from '../../test/render';
import { mockFetch, problem } from '../../test/fetchMock';
import { setToken } from '../../api/session';
import type { Drop } from '../../api/types';

const drop: Drop = {
  id: 1,
  title: '【示例】云朵熊「晴空」系列 首发登记',
  skin: 'trendy-toy',
  status: 'PUBLISHED',
  phase: 'OPEN',
  opensAt: '2026-11-29T08:00:00',
  closesAt: '2026-12-06T08:00:00',
  drawAt: '2026-12-06T09:00:00',
  paymentWindowMinutes: 30,
  skus: [
    { id: 1, name: '晴空·常规款', totalQuota: 300 },
    { id: 2, name: '晴空·限定金色款', totalQuota: 30 },
  ],
};

const base = {
  'GET /api/skin': { body: { skin: 'trendy-toy' } },
  'GET /api/users/me': { body: { id: 2, nickname: 'u', role: 'USER', phone: '170****0001', realNameVerified: true } },
  'GET /api/drops/1/eligibility': { body: { dropId: 1, skin: 'trendy-toy', eligible: true } },
};

const mine = (status: string, extra: Record<string, unknown> = {}) => ({
  body: { dropId: 1, status, message: 'x', verifying: false, ...extra },
});

function renderPanel() {
  setToken('t');
  return renderPage(<RegisterPanel drop={drop} phase="OPEN" />);
}

describe('登记面板', () => {
  it('请求期间按钮禁用、只发一次；202 后自动查「我的登记」直到已登记；之后还能再提交（去重交给后端）', async () => {
    const { calls } = mockFetch({
      ...base,
      'POST /api/drops/1/registrations': {
        status: 202,
        delayMs: 150,
        body: { status: 'PROCESSING', message: '处理中，请稍后查看', dropId: 1, skuId: 1, acceptedAt: '2026-11-29T09:00:00.123' },
      },
      'GET /api/drops/1/registrations/me': [
        mine('NOT_REGISTERED'),
        mine('PROCESSING', { skuId: 1, acceptedAt: '2026-11-29T09:00:00.123' }),
        mine('PROCESSING', { skuId: 1, acceptedAt: '2026-11-29T09:00:00.123' }),
        mine('REGISTERED', { skuId: 1, acceptedAt: '2026-11-29T09:00:00.123' }),
      ],
    });
    const user = userEvent.setup();
    renderPanel();

    const button = await screen.findByRole('button', { name: '提交登记' });
    await user.click(button);
    await waitFor(() => expect(button).toHaveClass('ant-btn-loading'));
    await user.click(button);

    expect(await screen.findByText('已受理，正在写入名单')).toBeInTheDocument();
    expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1);
    expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ skuId: 1 });

    expect(await screen.findByText('处理完成：已登记', {}, { timeout: 6000 })).toBeInTheDocument();
    const gets = calls.filter((c) => c.url === '/api/drops/1/registrations/me');
    expect(gets.length).toBeGreaterThanOrEqual(3);

    // 已登记之后按钮照样能点，回答由后端给。jsdom 里 antd 的加载图标退场动画不会结束，名字前面可能还带着 loading
    expect(screen.getByRole('button', { name: /提交登记$/ })).toBeEnabled();
  });

  it('409 REGISTRATION_SKU_LOCKED：以第一次的款式为准，款式名用响应里的 skuName', async () => {
    mockFetch({
      ...base,
      'POST /api/drops/1/registrations': problem(
        409,
        'REGISTRATION_SKU_LOCKED',
        '你在这场发售已经选了「晴空·常规款」，登记后不能更换；登记状态请查看「我的登记」',
        { skuId: 1, skuName: '晴空·常规款' },
      ),
      // 「我的登记」故意不给款式：显示的款式名只能来自 409
      'GET /api/drops/1/registrations/me': mine('NOT_REGISTERED'),
    });
    const user = userEvent.setup();
    renderPanel();
    await user.click(await screen.findByRole('radio', { name: /限定金色款/ }));
    await user.click(screen.getByRole('button', { name: '提交登记' }));

    const alert = await screen.findByRole('alert');
    expect(within(alert).getByText('登记后不能更换款式')).toBeInTheDocument();
    expect(within(alert).getByText('晴空·常规款', { selector: 'strong' })).toBeInTheDocument();
    expect(within(alert).getByText(/REGISTRATION_SKU_LOCKED/)).toBeInTheDocument();
  });

  it('核对模式下不点名款式的 409：款式看「我的登记」，名单里还没有就说以名单为准', async () => {
    mockFetch({
      ...base,
      'POST /api/drops/1/registrations': problem(
        409,
        'REGISTRATION_SKU_LOCKED',
        '你在这场发售已经提交过登记，登记后不能更换款式；最终款式以「我的登记」为准',
      ),
      'GET /api/drops/1/registrations/me': {
        body: { dropId: 1, status: 'PROCESSING', message: '已受理，正在核对', verifying: true },
      },
    });
    const user = userEvent.setup();
    renderPanel();
    await user.click(await screen.findByRole('radio', { name: /限定金色款/ }));
    await user.click(screen.getByRole('button', { name: '提交登记' }));

    const alert = await screen.findByRole('alert');
    await waitFor(() => expect(within(alert).getByText(/最终款式以「我的登记」为准。/)).toBeInTheDocument());
  });

  it('403 REAL_NAME_REQUIRED：引导去实名', async () => {
    mockFetch({
      ...base,
      'GET /api/drops/1/eligibility': {
        body: { dropId: 1, skin: 'trendy-toy', eligible: false, reasonCode: 'REAL_NAME_REQUIRED', message: '潮玩发售需要先完成实名认证' },
      },
      'POST /api/drops/1/registrations': problem(403, 'REAL_NAME_REQUIRED', '潮玩发售需要先完成实名认证'),
      'GET /api/drops/1/registrations/me': mine('NOT_REGISTERED'),
    });
    const user = userEvent.setup();
    renderPanel();
    await user.click(await screen.findByRole('button', { name: '提交登记' }));
    const alert = await screen.findByText('需要先完成实名');
    expect(alert).toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: /去实名/ }).length).toBeGreaterThan(0);
  });

  it('核对模式的「我的登记」：处理中不显示款式，标出系统核对中', async () => {
    mockFetch({
      ...base,
      'GET /api/drops/1/registrations/me': {
        body: { dropId: 1, status: 'PROCESSING', message: '已受理，正在核对', verifying: true },
      },
    });
    renderPanel();
    expect(await screen.findByText('处理中 · 核对中')).toBeInTheDocument();
    expect(screen.getByText('系统核对中')).toBeInTheDocument();
  });

  it('不在登记窗口：409 REGISTRATION_CLOSED', async () => {
    mockFetch({
      ...base,
      'POST /api/drops/1/registrations': problem(409, 'REGISTRATION_CLOSED', '登记已截止'),
      'GET /api/drops/1/registrations/me': mine('NOT_REGISTERED'),
    });
    const user = userEvent.setup();
    renderPanel();
    await user.click(await screen.findByRole('button', { name: '提交登记' }));
    expect(await screen.findByText(/不能补交/)).toBeInTheDocument();
  });
});
