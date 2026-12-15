import { describe, expect, it, vi } from 'vitest';
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RegisterPanel } from './RegisterPanel';
import { renderPage } from '../../test/render';
import { busy, mockFetch, problem, type MockResponse } from '../../test/fetchMock';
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
    { id: 1, name: '晴空·常规款', totalQuota: 300, priceCents: 0 },
    { id: 2, name: '晴空·限定金色款', totalQuota: 30, priceCents: 0 },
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

const registered = (skuId: number) => ({
  body: { status: 'REGISTERED', message: 'ok', dropId: 1, skuId, acceptedAt: '2026-11-29T09:00:00.123' },
});

const processing = (skuId: number) => ({
  status: 202,
  body: { status: 'PROCESSING', message: '处理中，请稍后查看', dropId: 1, skuId, acceptedAt: '2026-11-29T09:00:00.123' },
});

const wait = (ms: number) => new Promise((r) => setTimeout(r, ms));

function pendingResponse() {
  let respond!: (value: MockResponse) => void;
  const promise = new Promise<MockResponse>((resolve) => {
    respond = resolve;
  });
  return { read: () => promise, respond };
}

describe('登记面板', () => {
  it('请求期间按钮禁用、只发一次；202 后自动查「我的登记」直到已登记；之后还能再提交（去重交给后端）', async () => {
    const first = pendingResponse();
    const { calls } = mockFetch({
      ...base,
      'POST /api/drops/1/registrations': first.read,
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

    expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1);
    expect(calls.find((c) => c.method === 'POST')?.body).toEqual({ skuId: 1 });

    first.respond(processing(1));
    expect(await screen.findByText('已受理，正在写入名单')).toBeInTheDocument();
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

  it('球鞋外壳：选码、被拒和结果都说「鞋码」', async () => {
    mockFetch({
      ...base,
      'GET /api/skin': { body: { skin: 'sneaker' } },
      'POST /api/drops/1/registrations': problem(
        409,
        'REGISTRATION_SKU_LOCKED',
        '你在这场发售已经选了「42 码」，登记后不能更换；登记状态请查看「我的登记」',
        { skuId: 1, skuName: '42 码' },
      ),
      'GET /api/drops/1/registrations/me': mine('REGISTERED', { skuId: 1, acceptedAt: '2026-11-29T09:00:00.123' }),
    });
    const user = userEvent.setup();
    setToken('t');
    const sneakers: Drop = {
      ...drop,
      skin: 'sneaker',
      title: '【示例】限量球鞋 首发登记',
      skus: [
        { id: 1, name: '42 码', totalQuota: 2, priceCents: 69900 },
        { id: 2, name: '43 码', totalQuota: 3, priceCents: 69900 },
      ],
    };
    const { container } = renderPage(<RegisterPanel drop={sneakers} phase="OPEN" />);
    expect(await screen.findByRole('heading', { name: '选择鞋码' })).toBeInTheDocument();
    await user.click(screen.getByRole('radio', { name: /43 码/ }));
    await user.click(screen.getByRole('button', { name: '提交登记' }));

    expect(await screen.findByText('登记后不能更换鞋码')).toBeInTheDocument();
    expect(screen.getByText('42 码', { selector: 'strong' })).toBeInTheDocument();
    expect(container).not.toHaveTextContent('款式');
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

describe('登记面板：503 加 Retry-After（服务繁忙）', () => {
  const posts = (calls: { method: string; body: unknown }[]) => calls.filter((c) => c.method === 'POST');

  it('按钮倒计时、锁住款式和按钮，到点用第一次提交的款式自动再交一次', async () => {
    const first = pendingResponse();
    const retry = pendingResponse();
    const { calls } = mockFetch({
      ...base,
      'POST /api/drops/1/registrations': [first.read, retry.read],
      'GET /api/drops/1/registrations/me': mine('NOT_REGISTERED'),
    });
    const user = userEvent.setup();
    renderPanel();
    await user.click(await screen.findByRole('radio', { name: /限定金色款/ }));
    await user.click(screen.getByRole('button', { name: '提交登记' }));

    const other = screen.getByRole('radio', { name: /常规款/ });
    const selected = screen.getByRole('radio', { name: /限定金色款/ });
    expect(other).toBeDisabled();
    await user.click(screen.getByText('晴空·常规款', { selector: '.fd-sku-name' }));
    expect(selected).toBeChecked();
    first.respond(busy('1'));
    const counting = await screen.findByRole('button', { name: /人太多，正在重试（1 秒）$/ });
    expect(counting).toBeDisabled();
    expect(screen.getByRole('radio', { name: /常规款/ })).toBeDisabled();
    expect(screen.getByRole('radio', { name: /限定金色款/ })).toBeDisabled();
    expect(screen.getByRole('alert')).toHaveTextContent('人太多，正在重试');
    expect(screen.getByRole('alert')).toHaveTextContent('HTTP 503 · SERVICE_BUSY');

    expect(selected).toBeChecked();
    await waitFor(() => expect(posts(calls)).toHaveLength(2), { timeout: 3000 });
    expect(other).toBeDisabled();
    expect(selected).toBeChecked();
    retry.respond(registered(2));
    await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent('登记成功'));
    expect(posts(calls).map((c) => c.body)).toEqual([{ skuId: 2 }, { skuId: 2 }]);
    // 重试完了锁解开
    expect(screen.getByRole('radio', { name: /常规款/ })).toBeEnabled();
  });

  it('每次点击只自动重试一次：再 503 就让用户自己点，用户再点又有一次自动重试', async () => {
    const { calls } = mockFetch({
      ...base,
      'POST /api/drops/1/registrations': [busy('1'), busy('1'), busy('1'), registered(1)],
      'GET /api/drops/1/registrations/me': mine('NOT_REGISTERED'),
    });
    const user = userEvent.setup();
    renderPanel();
    await user.click(await screen.findByRole('button', { name: '提交登记' }));

    await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent('服务繁忙，稍后再试'), { timeout: 4000 });
    await wait(1500);
    expect(posts(calls)).toHaveLength(2);
    const button = screen.getByRole('button', { name: /提交登记$/ });
    expect(button).toBeEnabled();
    expect(screen.getByRole('radio', { name: /常规款/ })).toBeEnabled();

    await user.click(button);
    expect(await screen.findByRole('button', { name: /人太多，正在重试（1 秒）$/ })).toBeDisabled();
    await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent('登记成功'), { timeout: 4000 });
    expect(posts(calls)).toHaveLength(4);
  });

  it('不带 Retry-After 的 503 不重试，当一般错误显示', async () => {
    const { calls } = mockFetch({
      ...base,
      'POST /api/drops/1/registrations': problem(503, 'SERVICE_UNAVAILABLE', '服务暂时不可用'),
      'GET /api/drops/1/registrations/me': mine('NOT_REGISTERED'),
    });
    const user = userEvent.setup();
    renderPanel();
    await user.click(await screen.findByRole('button', { name: '提交登记' }));
    expect(await screen.findByText('这次没有拿到结果')).toBeInTheDocument();
    await wait(1500);
    expect(posts(calls)).toHaveLength(1);
    expect(screen.queryByText(/人太多/)).not.toBeInTheDocument();
  });

  it('Retry-After 为 30 时按 10 秒截止；休眠过期后的第一次回调就重试', async () => {
    const { calls } = mockFetch({
      ...base,
      'POST /api/drops/1/registrations': [busy('30'), registered(1)],
      'GET /api/drops/1/registrations/me': mine('NOT_REGISTERED'),
    });
    const user = userEvent.setup();
    renderPanel();
    await user.click(await screen.findByRole('button', { name: '提交登记' }));
    expect(await screen.findByRole('button', { name: /人太多，正在重试（10 秒）$/ })).toBeDisabled();
    const now = Date.now.bind(Date);
    vi.spyOn(Date, 'now').mockImplementation(() => now() + 10_001);
    expect(await screen.findByText('登记成功', {}, { timeout: 2500 })).toBeInTheDocument();
    expect(posts(calls)).toHaveLength(2);
  });

  it('首次 POST 在途时离场，中止客户端请求', async () => {
    const first = pendingResponse();
    let signal: AbortSignal | null | undefined;
    mockFetch({
      ...base,
      'GET /api/drops/1/registrations/me': mine('NOT_REGISTERED'),
      'POST /api/drops/1/registrations': (init) => {
        signal = init?.signal;
        return first.read();
      },
    });
    const user = userEvent.setup();
    const { unmount } = renderPanel();
    await user.click(await screen.findByRole('button', { name: '提交登记' }));
    expect(signal?.aborted).toBe(false);
    unmount();
    expect(signal?.aborted).toBe(true);
    first.respond(busy('1'));
  });

  it('离开页面就取消，不再自动重交', async () => {
    const { calls } = mockFetch({
      ...base,
      'POST /api/drops/1/registrations': [busy('1'), registered(1)],
      'GET /api/drops/1/registrations/me': mine('NOT_REGISTERED'),
    });
    const user = userEvent.setup();
    const { unmount } = renderPanel();
    await user.click(await screen.findByRole('button', { name: '提交登记' }));
    await screen.findByRole('button', { name: /人太多，正在重试（1 秒）$/ });
    unmount();
    await wait(1800);
    expect(posts(calls)).toHaveLength(1);
  });

  it('自动重试拿到 202：照常轮询，过了冷却（3 秒）还是处理中就提示按原来的款式再交一次', async () => {
    mockFetch({
      ...base,
      'POST /api/drops/1/registrations': [busy('1'), processing(1)],
      'GET /api/drops/1/registrations/me': [
        mine('NOT_REGISTERED'),
        mine('PROCESSING', { skuId: 1, acceptedAt: '2026-11-29T09:00:00.123' }),
      ],
    });
    const user = userEvent.setup();
    renderPanel();
    await user.click(await screen.findByRole('button', { name: '提交登记' }));

    expect(await screen.findByText('已受理，正在写入名单', {}, { timeout: 4000 })).toBeInTheDocument();
    expect(screen.getByText(/正在查询「我的登记」/)).toBeInTheDocument();
    expect(screen.queryByText(/已经等了一会儿还是处理中/)).not.toBeInTheDocument();
    // 平时要等 20 秒，这里 3 秒
    expect(await screen.findByText(/已经等了一会儿还是处理中/, {}, { timeout: 5000 })).toHaveTextContent('按原来的款式再提交一次');
  });

  it.each(['旧 GET 晚到', '缓存未登记，提交后连续 503'])('%s：202 后继续查询，3 秒给提示，最终显示已登记', async (scenario) => {
    const old = pendingResponse();
    let recovered = false;
    const afterSubmit = () => {
      if (recovered) return mine('REGISTERED', { skuId: 1 });
      return scenario === '旧 GET 晚到' ? mine('PROCESSING') : busy('1');
    };
    const { calls } = mockFetch({
      ...base,
      'POST /api/drops/1/registrations': [busy('1'), processing(1)],
      'GET /api/drops/1/registrations/me': [scenario === '旧 GET 晚到' ? old.read : mine('NOT_REGISTERED'), afterSubmit],
    });
    const user = userEvent.setup();
    renderPanel();
    await user.click(await screen.findByRole('button', { name: '提交登记' }));
    await screen.findByText('已受理，正在写入名单', {}, { timeout: 3000 });
    old.respond(mine('NOT_REGISTERED'));
    await screen.findByText(/按原来的款式再提交一次/, {}, { timeout: 5000 });
    expect(calls.filter((c) => c.url.endsWith('/registrations/me')).length).toBeGreaterThanOrEqual(4);
    expect(screen.getByText(/正在查询「我的登记」/)).toBeInTheDocument();
    expect(screen.queryByText(/你还没有登记这场发售/)).not.toBeInTheDocument();
    expect(screen.queryByText(/没查到/)).not.toBeInTheDocument();
    const card = within(screen.getByRole('region', { name: /我的登记/ }));
    expect(card.getByText(scenario === '旧 GET 晚到' ? '处理中' : '正在查询登记状态…')).toBeInTheDocument();
    recovered = true;
    expect(await screen.findByText('处理完成：已登记', {}, { timeout: 4000 })).toBeInTheDocument();
    expect(screen.queryByText(/正在查询「我的登记」/)).not.toBeInTheDocument();
    expect(posts(calls)).toHaveLength(2);
  });

  it.each(['REGISTERED', 'NOT_REGISTERED'])('202 后名单暂时没有记录，保持轮询直到核对结束并返回 %s', async (terminal) => {
    let verifying = true;
    const { calls } = mockFetch({
      ...base,
      'POST /api/drops/1/registrations': [busy('1'), processing(1)],
      'GET /api/drops/1/registrations/me': [
        mine('NOT_REGISTERED'),
        () => verifying ? mine('NOT_REGISTERED', { verifying: true }) : mine(terminal),
      ],
    });
    const user = userEvent.setup();
    renderPanel();
    await user.click(await screen.findByRole('button', { name: '提交登记' }));
    const card = within(screen.getByRole('region', { name: /我的登记/ }));
    await card.findByText('系统核对中', {}, { timeout: 3000 });
    expect(screen.getByText(/正在查询「我的登记」/)).toBeVisible();
    await screen.findByText(/已经等了一会儿还是处理中/, {}, { timeout: 5000 });
    const reads = () => calls.filter((c) => c.url.endsWith('/registrations/me')).length;
    expect(reads()).toBeGreaterThan(2);

    verifying = false;
    const outcome = within(screen.getByRole('alert'));
    const message = terminal === 'REGISTERED' ? '处理完成：已登记' : '你还没有登记这场发售。';
    expect(await outcome.findByText(message, {}, { timeout: 3000 })).toBeVisible();
    expect(screen.queryByText(/正在查询「我的登记」/)).not.toBeInTheDocument();
    expect(screen.queryByText(/按原来的款式再提交一次/)).not.toBeInTheDocument();
    const readsAtConfirmation = reads();
    await wait(1500); // 此时轮询间隔为 1 秒
    expect(reads()).toBe(readsAtConfirmation);
    expect(posts(calls)).toHaveLength(2);
  });

  it('自动重试拿到 409 REGISTRATION_CLOSED：写「刚才那次没有确认成功，登记已截止」，不用普通的已截止', async () => {
    mockFetch({
      ...base,
      'POST /api/drops/1/registrations': [busy('1'), problem(409, 'REGISTRATION_CLOSED', '登记已截止')],
      'GET /api/drops/1/registrations/me': mine('NOT_REGISTERED'),
    });
    const user = userEvent.setup();
    renderPanel();
    await user.click(await screen.findByRole('button', { name: '提交登记' }));
    expect(await screen.findByText('刚才那次没有确认成功，登记已截止', {}, { timeout: 4000 })).toBeInTheDocument();
    expect(screen.queryByText(/不能补交/)).not.toBeInTheDocument();
  });

  it('202 后已有处理中数据，普通查询错误仍显示服务端原因', async () => {
    mockFetch({
      ...base,
      'POST /api/drops/1/registrations': processing(1),
      'GET /api/drops/1/registrations/me': [
        mine('NOT_REGISTERED'), mine('PROCESSING'), problem(500, 'INTERNAL_ERROR', '服务器内部错误'),
      ],
    });
    const user = userEvent.setup();
    renderPanel();
    await user.click(await screen.findByRole('button', { name: '提交登记' }));
    const card = within(screen.getByRole('region', { name: /我的登记/ }));
    await card.findByText('处理中');
    expect(await card.findByText('没查到：服务器内部错误', {}, { timeout: 3000 })).toBeInTheDocument();
  });

  it('202 之后轮询「我的登记」遇到 503：接着轮询，不把错误盖在「处理中」上', async () => {
    const { calls } = mockFetch({
      ...base,
      'POST /api/drops/1/registrations': processing(1),
      'GET /api/drops/1/registrations/me': [
        mine('NOT_REGISTERED'),
        mine('PROCESSING', { skuId: 1, acceptedAt: '2026-11-29T09:00:00.123' }),
        // 前三次是一次查询加两次自动重试，都 503 以后这次查询算失败；第四次是轮询接着查的
        busy('1'),
        busy('1'),
        busy('1'),
        busy('1'),
        mine('REGISTERED', { skuId: 1, acceptedAt: '2026-11-29T09:00:00.123' }),
      ],
    });
    const user = userEvent.setup();
    renderPanel();
    await user.click(await screen.findByRole('button', { name: '提交登记' }));
    expect(await screen.findByText('已受理，正在写入名单')).toBeInTheDocument();

    const mineGets = () => calls.filter((c) => c.url === '/api/drops/1/registrations/me');
    await waitFor(() => expect(mineGets().length).toBeGreaterThanOrEqual(6), { timeout: 8000 });
    const section = screen.getByRole('region', { name: /我的登记/ });
    expect(within(section).getByText('处理中')).toBeInTheDocument();
    expect(within(section).queryByText(/没查到/)).not.toBeInTheDocument();

    expect(await screen.findByText('处理完成：已登记', {}, { timeout: 8000 })).toBeInTheDocument();
  });
});
