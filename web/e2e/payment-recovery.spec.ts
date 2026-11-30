import { expect, test } from '@playwright/test';

test.use({ actionTimeout: 10_000 });
test.setTimeout(45_000);

for (const terminal of ['PAID', 'CLOSED'] as const) {
  test('渠道 202 之后刷新、返回、换账号及手动查询到 ' + terminal, async ({ page }) => {
    const orderUrl = '/orders/OD1';
    const cashUrl = '/mock-cashier/PY1';
    const writes: string[] = [];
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
      if (path === '/api/orders/OD1' && account === 1) return route.fulfill({ json: {
        orderNo: 'OD1', dropId: 1, dropTitle: '夏日发售', skuId: 2, skuName: '星光款', source: 'DRAW', amountCents: 1999,
        status, serverTime: new Date().toISOString(), expireAt: new Date(Date.now() + (expired ? -10000 : 3600000)).toISOString(),
      } });
      if (path === '/api/orders/OD1/payments' && account === 1) return route.fulfill({ status: 201, json: { paymentNo: 'PY1', cashierPath: cashUrl } });
      if (path === '/api/mock-channel/payments/PY1/succeed' && account === 1) return route.fulfill({ status: 202, json: { channelTxnId: 'TX1' } });
      return route.fulfill({ status: 404, json: { detail: '没有这张订单' } });
    });
    await page.goto(orderUrl);
    await page.getByRole('button', { name: '去付款' }).click();
    // 只打开收银台，没有向渠道提交，返回后仍可付款。
    await page.getByRole('link', { name: '返回订单' }).click();
    await page.getByRole('button', { name: '去付款' }).click();
    await page.getByRole('button', { name: '模拟支付成功' }).click();
    const checking = page.getByText('渠道已受理，正在核对订单状态');
    await expect(checking).toBeVisible();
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
    expect(writes).toEqual(['1 /api/orders/OD1/payments', '1 /api/orders/OD1/payments', '1 /api/mock-channel/payments/PY1/succeed']);
  });
}

test('真实结果卡按快照版本、本人身份和订单状态选择入口', async ({ page }) => {
  let version = 1;
  let outcome = 'WON';
  let issued = false;
  const listReads: number[] = [];
  const route = '/drops/7';
  const result = page.getByRole('region', { name: '我的结果' });
  await page.addInitScript(() => {
    if (!sessionStorage.getItem('fairdrop.token')) sessionStorage.setItem('fairdrop.token', 'fixture-A');
  });
  await page.route(url => url.pathname.startsWith('/api/'), async request => {
    const url = new URL(request.request().url());
    const path = url.pathname;
    const owner = request.request().headers().authorization === 'Bearer fixture-A' ? 1 : 2;
    const entry = { orderNo: 'OD' + owner, dropId: 7, dropTitle: '星夜发售', skuId: 1, skuName: '星夜',
      source: owner === 1 ? 'DRAW' : 'BACKFILL', slotRound: owner === 1 ? 0 : 1, amountCents: 230,
      status: 'PENDING_PAYMENT', serverTime: new Date().toISOString(), expireAt: new Date(Date.now() + 3600_000).toISOString() };
    if (path === '/api/skin') return request.fulfill({ json: { skin: 'trendy-toy' } });
    if (path === '/api/users/me') return request.fulfill({ json: { id: owner, role: 'USER', nickname: '用户' + owner } });
    if (path === '/api/drops') return request.fulfill({ json: { serverTime: new Date().toISOString(), drops: [] } });
    if (path === '/api/drops/7/draw') return request.fulfill({ json: {
      status: 'PUBLISHED', winnersByBucket: { 'sku:1': 1, 'sku:2': 0 },
      configSnapshot: JSON.stringify({ dropId: 7, schemaVersion: version, skus: [
        { id: 1, name: '星夜', quota: 1, priceCents: version === 2 ? 230 : undefined },
        { id: 2, name: '晨光', quota: 1, priceCents: version === 2 ? 0 : undefined },
      ], beacon: { round: 10, chain: { genesis: 1700000000, period: 3, source: 'fixed' } } }),
    } });
    if (path === '/api/draws/log') return request.fulfill({ contentType: 'application/x-ndjson', body: '' });
    if (path === '/api/drops/7/draw/me') return request.fulfill({ json: {
      drawStatus: 'PUBLISHED', entry: 'ENTERED', skuId: 1, skuName: '星夜', quota: 1,
      entryRef: 'entry-' + owner, drawResult: { outcome, bucketRank: owner, waitlistPosition: 1 },
    } });
    if (path === '/api/orders/me') {
      expect(url.searchParams.get('dropId')).toBe('7');
      listReads.push(owner);
      return request.fulfill({ json: { pending: [], page: { items: issued ? [entry] : [], total: issued ? 1 : 0, page: 1, size: 10 } } });
    }
    if (path === '/api/orders/OD' + owner) return request.fulfill({ json: entry });
    return request.fulfill({ status: 404, json: { detail: '没有这张订单' } });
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

  const readsBeforeLost = listReads.length;
  outcome = 'LOST';
  await page.reload();
  await expect(result).toContainText('候补没有轮到');
  await expect(result).toContainText('名额已转先到先得');
  await expect(result.getByRole('link')).toHaveCount(0);
  expect(listReads).toHaveLength(readsBeforeLost);
});
