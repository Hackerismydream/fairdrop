import { expect, test } from '@playwright/test';

test.use({ actionTimeout: 10_000 });
test.setTimeout(45_000);

for (const terminal of ['PAID', 'CLOSED'] as const) {
  test('渠道 202 之后刷新、返回、换账号及手动查询到 ' + terminal, async ({ page }) => {
    const orderUrl = '/orders/OD1';
    const cashUrl = '/mock-cashier/PY1';
    const writes: string[] = [];
    let created = 0;
    let expired = false;
    let status = 'PENDING_PAYMENT';
    await page.addInitScript(() => {
      if (!sessionStorage.getItem('fairdrop.token')) sessionStorage.setItem('fairdrop.token', 'fixture-A');
    });
    await page.route(url => url.pathname.startsWith('/api/'), async route => {
      const req = route.request();
      const path = new URL(req.url()).pathname;
      const account = req.headers().authorization === 'Bearer fixture-A' ? 1 : 2;
      if (req.method() === 'POST') writes.push(account + ' ' + path);
      if (path === '/api/skin') return route.fulfill({ json: { skin: 'trendy-toy' } });
      if (path === '/api/users/me') return route.fulfill({ json: { id: account, nickname: '用户' + account, role: 'USER', realNameVerified: true } });
      const order = {
        orderNo: 'OD1', dropId: 1, dropTitle: '夏日发售', skuId: 2, skuName: '星光款', source: 'DRAW', amountCents: 1999,
        status, serverTime: new Date().toISOString(), expireAt: new Date(Date.now() + (expired ? -10000 : 3600000)).toISOString(),
      };
      if (path === '/api/orders/OD1' && account === 1) return route.fulfill({ json: order });
      if (path === '/api/orders/me') return route.fulfill({ json: { pending: [], page: {
        items: account === 1 ? [order] : [], total: account === 1 ? 1 : 0, page: 1, size: 10,
      } } });
      if (path === '/api/orders/OD1/payments' && account === 1) {
        const paymentNo = 'PY' + ++created;
        return route.fulfill({ status: 201, json: { paymentNo, cashierPath: '/mock-cashier/' + paymentNo } });
      }
      if (path === '/api/mock-channel/payments/PY1/succeed' && account === 1) return route.fulfill({ status: 202, json: { channelTxnId: 'TX1' } });
      return route.fulfill({ status: 404, json: { detail: '没有这张订单' } });
    });
    await page.goto(orderUrl);
    await page.getByRole('button', { name: '去付款' }).click();
    // 只打开收银台，没有向渠道提交，返回后仍可付款。
    await page.getByRole('link', { name: '返回订单' }).click();
    await expect(page.getByRole('button', { name: '去付款' })).toBeEnabled();
    if (terminal === 'CLOSED') {
      await page.getByRole('button', { name: '去付款' }).click();
      await expect(page).toHaveURL(/\/mock-cashier\/PY2$/);
    }
    // 用户在同一标签页重新输入第一个支付地址，此次导航没有 React Router 的订单 state。
    await page.goto(cashUrl);
    await page.getByRole('button', { name: '模拟支付成功' }).click();
    const checking = page.getByText('渠道已受理，正在核对订单状态');
    await expect(checking).toBeVisible();
    const expectedWrites = [...Array<string>(terminal === 'CLOSED' ? 2 : 1).fill('1 /api/orders/OD1/payments'),
      '1 /api/mock-channel/payments/PY1/succeed'];
    expect(writes).toEqual(expectedWrites);
    await page.getByRole('link', { name: '我的订单' }).click();
    const row = page.getByRole('article').filter({ hasText: 'OD1' });
    await expect(row.getByRole('link', { name: '去付款' })).toHaveCount(0);
    await row.getByRole('link', { name: '查看订单' }).click();
    await expect(checking).toBeVisible();
    await expect(page.getByRole('button', { name: '去付款' })).toHaveCount(0);
    await expect(page.getByRole('button', { name: '放弃这个名额' })).toHaveCount(0);
    if (terminal === 'CLOSED') {
      await page.goto('/mock-cashier/PY2');
      await expect(checking).toBeVisible();
      await expect(page.getByRole('button', { name: '模拟支付成功' })).toHaveCount(0);
    }
    await page.goto(cashUrl);
    expired = true;
    await page.reload();
    await expect(checking).toBeVisible();
    await expect(page.getByRole('button', { name: '模拟支付成功' })).toHaveCount(0);
    await page.getByRole('link', { name: '返回订单' }).click();
    await expect(checking).toBeVisible();
    await expect(page.getByRole('button', { name: '去付款' })).toHaveCount(0);
    await expect(page.getByRole('button', { name: '放弃这个名额' })).toHaveCount(0);
    await page.getByRole('link', { name: '模拟收银台' }).click();
    await expect(checking).toBeVisible();
    await page.evaluate(() => sessionStorage.setItem('fairdrop.token', 'fixture-B'));
    await page.goto(orderUrl);
    await expect(page.getByText('找不到这张订单')).toBeVisible();
    await expect(checking).toHaveCount(0);
    await page.goto(cashUrl);
    await expect(page.getByRole('link', { name: '我的订单' })).toBeVisible();
    await expect(checking).toHaveCount(0);
    await expect(page.getByText('夏日发售')).toHaveCount(0);
    await page.evaluate(() => sessionStorage.setItem('fairdrop.token', 'fixture-A'));
    await page.goto(cashUrl);
    await expect(checking).toBeVisible();
    status = terminal;
    await page.getByRole('button', { name: '查询订单状态' }).click();
    const label = terminal === 'PAID' ? '已付款' : '已关单';
    await expect(page.getByText(label, { exact: true })).toBeVisible();
    await page.reload();
    await expect(page.getByText(label, { exact: true })).toBeVisible();
    await expect(checking).toHaveCount(0);
    await page.getByRole('link', { name: '返回订单' }).click();
    await expect(page.getByText(label, { exact: true })).toBeVisible();
    expect(writes).toEqual(expectedWrites);
    console.log('收银台直达回执 ' + JSON.stringify({ terminal, writes, writesAfterAcceptance: writes.length - expectedWrites.length }));
  });
}

test('真实结果卡按快照版本、本人身份和订单状态选择入口', async ({ page }) => {
  let version = 1;
  let outcome = 'WON';
  let issued = false;
  const listReads: number[] = [];
  const myResultReads: number[] = [];
  const route = '/drops/7';
  const result = page.getByRole('region', { name: '我的结果' });
  await page.addInitScript(() => {
    if (!sessionStorage.getItem('fairdrop.token')) sessionStorage.setItem('fairdrop.token', 'fixture-A');
  });
  await page.route(url => url.pathname.startsWith('/api/'), async request => {
    const url = new URL(request.request().url());
    const path = url.pathname;
    if (request.request().method() !== 'GET') throw new Error(`未预期的请求 ${request.request().method()} ${path}`);
    const account = request.request().headers().authorization;
    const owner = account === 'Bearer fixture-A' ? 1 : account === 'Bearer fixture-B' ? 2 : 3;
    const entry = { orderNo: 'OD' + owner, dropId: 7, dropTitle: '星夜发售', skuId: 1, skuName: '星夜',
      source: owner === 1 ? 'DRAW' : 'BACKFILL', slotRound: owner === 1 ? 0 : 1, amountCents: 230,
      status: 'PENDING_PAYMENT', serverTime: new Date().toISOString(), expireAt: new Date(Date.now() + 3600_000).toISOString() };
    if (path === '/api/skin') return request.fulfill({ json: { skin: 'trendy-toy' } });
    if (path === '/api/users/me') return request.fulfill({ json: { id: owner, role: 'USER', nickname: '用户' + owner } });
    if (path === '/api/drops') return request.fulfill({ json: { serverTime: new Date().toISOString(), drops: [] } });
    if (path === '/api/cs/status') return request.fulfill({ json: { enabled: false } });
    if (path === '/api/drops/7') return request.fulfill({ json: {
      serverTime: '2026-11-30T12:00:00', drop: {
        id: 7, title: entry.dropTitle, skin: 'trendy-toy', status: 'PUBLISHED', phase: 'CLOSED',
        opensAt: '2026-11-29T08:00:00', closesAt: '2026-11-30T08:00:00', drawAt: '2026-11-30T09:00:00',
        paymentWindowMinutes: 60, skus: [
          { id: 1, name: '星夜', totalQuota: 1, priceCents: 230 },
          { id: 2, name: '晨光', totalQuota: 1, priceCents: 0 },
        ],
      },
    } });
    if (path === '/api/drops/7/eligibility') return request.fulfill({ json: { dropId: 7, skin: 'trendy-toy', eligible: true } });
    if (path === '/api/drops/7/registrations/me') return request.fulfill({ json: { dropId: 7, status: 'REGISTERED', skuId: 1, message: '已登记' } });
    if (path === '/api/drops/7/draw') return request.fulfill({ json: {
      status: 'PUBLISHED', winnersByBucket: { 'sku:1': 1, 'sku:2': 0 },
      configSnapshot: JSON.stringify({ dropId: 7, schemaVersion: version, skus: [
        { id: 1, name: '星夜', quota: 1, priceCents: version === 2 ? 230 : undefined },
        { id: 2, name: '晨光', quota: 1, priceCents: version === 2 ? 0 : undefined },
      ], beacon: { round: 10, chain: { genesis: 1700000000, period: 3, source: 'fixed' } } }),
    } });
    if (path === '/api/draws/log') return request.fulfill({ contentType: 'application/x-ndjson', body: '' });
    if (path === '/api/drops/7/draw/me') {
      myResultReads.push(owner);
      return request.fulfill({ json: {
        drawStatus: 'PUBLISHED', entry: 'ENTERED', skuId: 1, skuName: '星夜', quota: 1,
        entryRef: 'entry-' + owner, drawResult: { outcome, bucketRank: owner, waitlistPosition: 1 },
      } });
    }
    if (path === '/api/orders/me') {
      expect(url.searchParams.get('dropId')).toBe('7');
      listReads.push(owner);
      return request.fulfill({ json: { pending: [], page: { items: issued ? [entry] : [], total: issued ? 1 : 0, page: 1, size: 10 } } });
    }
    if (path === '/api/orders/OD' + owner) return request.fulfill({ json: entry });
    throw new Error(`未预期的请求 ${path}`);
  });
  await page.goto(route);
  await expect(result).toContainText('中签');
  await expect(result).not.toContainText(/¥|免费|订单生成中/);
  await expect(result.getByRole('link')).toHaveCount(0);
  expect(listReads).toEqual([]);
  version = 2;
  await page.reload();
  await expect(result).toContainText('¥2.30');
  await expect.poll(() => listReads.length).toBeGreaterThan(0);
  expect(listReads.every(owner => owner === 1)).toBe(true);
  await expect(result.getByRole('link')).toHaveCount(0);
  issued = true;
  const go = result.getByRole('link', { name: '去付款' });
  await expect(go).toHaveAttribute('href', '/orders/OD1');
  await go.click();
  await expect(page.getByRole('heading', { name: '订单详情' })).toBeVisible();
  await page.getByRole('link', { name: '查看抽签结果' }).click();
  await expect(result).toContainText('entry-1');
  await page.goto(route + '/draw');
  const summary = page.getByRole('region', { name: '抽签公示' });
  await expect(summary).toContainText('星夜 · 1 人 · ¥2.30');
  await expect(summary).toContainText('晨光 · 0 人 · 免费');
  await expect(result).toHaveCount(0);

  await page.evaluate(() => sessionStorage.setItem('fairdrop.token', 'fixture-B'));
  outcome = 'WAITLIST';
  await page.goto(route);
  await expect(result).toContainText('entry-2');
  await expect(result).not.toContainText('entry-1');
  await expect(result).toContainText('你从候补递补上来，第 1 轮');
  await expect(go).toHaveAttribute('href', '/orders/OD2');

  // 另一位未递补的候补者停在原卡，后端只有本人抽签结果会转为 LOST。
  await page.clock.install();
  await page.evaluate(() => sessionStorage.setItem('fairdrop.token', 'fixture-C'));
  issued = false;
  await page.goto(route);
  await expect(result).toContainText('entry-3');
  await expect(result).toContainText('候补第 1 位');
  await expect.poll(() => listReads.filter(id => id === 3).length).toBeGreaterThan(0);
  await page.waitForLoadState('networkidle');
  const initialResultReads = myResultReads.filter(id => id === 3).length;
  const initialOrderReads = listReads.filter(id => id === 3).length;
  await expect(result.getByRole('link')).toHaveCount(0);
  outcome = 'LOST';
  await expect(result).toContainText('候补没有轮到', { timeout: 24_000 });
  await expect(result).toContainText('名额已转先到先得');
  await expect(result.getByRole('link')).toHaveCount(0);
  expect(myResultReads.filter(id => id === 3)).toHaveLength(initialResultReads + 1);
  expect(listReads.filter(id => id === 3)).toHaveLength(initialOrderReads + 1);
  const readsAtLost = listReads.length;
  await page.clock.fastForward(31_000);
  await page.waitForLoadState('networkidle');
  await expect(result).toContainText('候补没有轮到');
  expect(listReads).toHaveLength(readsAtLost);
  console.log('常驻候补回执 ' + JSON.stringify({ userId: 3, myDrawReads: myResultReads.filter(id => id === 3).length,
    orderReads: listReads.filter(id => id === 3).length, orderReadsAfterLost: listReads.length - readsAtLost, observedMsAfterLost: 31_000 }));
});

for (const production of [false, true]) {
  test(`${production ? '生产构建' : '开发模式'}中正价抢购订单的付款入口`, async ({ page, baseURL }) => {
    const origin = production ? process.env.FAIRDROP_PAYMENT_PREVIEW : baseURL;
    test.skip(!origin, '需要对应的前端地址');
    const now = new Date().toISOString();
    const order = {
      orderNo: 'F1', source: 'FCFS', dropId: 1, dropTitle: '星光发售', skuId: 2, skuName: '星光款',
      status: 'PENDING_PAYMENT', amountCents: 230, serverTime: now, expireAt: new Date(Date.now() + 3600000).toISOString(),
    };
    const fixtures: Record<string, unknown> = {
      '/api/skin': { skin: 'trendy-toy' },
      '/api/users/me': { id: 1, role: 'USER', nickname: '用户', realNameVerified: true },
      '/api/drops/1': { serverTime: now, drop: { id: 1, title: order.dropTitle, skin: 'trendy-toy', status: 'DRAWN',
        phase: 'CLOSED', opensAt: now, closesAt: now, drawAt: now, paymentWindowMinutes: 60, skus: [] } },
      '/api/drops/1/fcfs': { serverTime: now, sale: { saleId: 1, phase: 'OPEN', opensAt: now, skus: [] } },
      '/api/drops/1/fcfs/me': { rejected: [], compensated: [] },
      '/api/orders/me': { pending: [], page: { items: [order], total: 1, page: 1, size: 10 } },
      '/api/orders/F1': order,
    };
    await page.addInitScript(() => sessionStorage.setItem('fairdrop.token', 'fixture'));
    await page.route(url => url.pathname.startsWith('/api/'), route => {
      const response = fixtures[new URL(route.request().url()).pathname];
      return response ? route.fulfill({ json: response }) : route.fulfill({ status: 404, json: {} });
    });

    await page.goto(origin + '/drops/1');
    const result = page.getByRole('link', { name: production ? '查看订单' : '查看订单并去付款', exact: true });
    await expect(result).toHaveAttribute('href', '/orders/F1');
    await page.goto(origin + '/me/orders');
    const list = page.getByRole('link', { name: production ? '查看订单' : '去付款', exact: true });
    await expect(list).toHaveAttribute('href', '/orders/F1');
    await list.click();
    await expect(page).toHaveURL(/\/orders\/F1$/);
    const pay = page.getByRole('button', { name: '去付款' });
    if (production) {
      await expect(page.getByText('当前环境未开放收银台')).toBeVisible();
      await expect(pay).toHaveCount(0);
    } else {
      await expect(pay).toBeEnabled();
    }
  });
}
